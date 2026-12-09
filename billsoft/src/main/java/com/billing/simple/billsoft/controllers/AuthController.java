package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.util.PasswordUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/auth")
@CrossOrigin
public class AuthController {

    private final AppConfigRepository appConfigRepo;
    private final FirmDetailsRepository firmDetailsRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.recovery.RemoteRecoveryVerifierService remoteRecoveryVerifierService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.licensing.LicenseCoordinator licenseCoordinator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FeatureLockController featureLockController;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.recovery.RemoteRecoverySyncService remoteRecoverySyncService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.service.scheduler.GitCheckSchedulerService gitCheckSchedulerService;

    private static final Map<String, LocalDateTime> ACTIVE_SESSIONS = new ConcurrentHashMap<>();

    public AuthController(AppConfigRepository appConfigRepo, FirmDetailsRepository firmDetailsRepo) {
        this.appConfigRepo = appConfigRepo;
        this.firmDetailsRepo = firmDetailsRepo;
    }

    public void invalidateToken(String token) {
        if (token == null) return;
        ACTIVE_SESSIONS.remove(token);
        try { appConfigRepo.deleteById("session_" + token); } catch (Exception ignored) {}
    }

    public boolean isValidSessionToken(String token) {
        if (token == null || token.isBlank()) return false;
        LocalDateTime expiry = ACTIVE_SESSIONS.get(token);
        if (expiry != null) {
            if (expiry.isBefore(LocalDateTime.now())) {
                ACTIVE_SESSIONS.remove(token);
                try { appConfigRepo.deleteById("session_" + token); } catch (Exception ignored) {}
                return false;
            }
            return true;
        }
        // Check database persistence (survives system/application restarts)
        try {
            return appConfigRepo.findById("session_" + token)
                    .map(AppConfig::getConfigValue)
                    .map(expStr -> {
                        try {
                            LocalDateTime exp = LocalDateTime.parse(expStr);
                            if (exp.isBefore(LocalDateTime.now())) {
                                appConfigRepo.deleteById("session_" + token);
                                return false;
                            }
                            ACTIVE_SESSIONS.put(token, exp);
                            return true;
                        } catch (Exception e) {
                            return false;
                        }
                    })
                    .orElse(false);
        } catch (Exception e) {
            return false;
        }
    }

    private String createSessionToken() {
        String token = UUID.randomUUID().toString();
        LocalDateTime expiry = LocalDateTime.now().plusDays(30);
        ACTIVE_SESSIONS.put(token, expiry);
        try {
            AppConfig sessionConfig = appConfigRepo.findById("session_" + token).orElse(new AppConfig());
            sessionConfig.setConfigKey("session_" + token);
            sessionConfig.setConfigValue(expiry.toString());
            appConfigRepo.save(sessionConfig);
        } catch (Exception ignored) {}
        return token;
    }

    public void invalidateAllSessions() {
        ACTIVE_SESSIONS.clear();
        try {
            appConfigRepo.findAll().stream()
                    .filter(c -> c.getConfigKey() != null && c.getConfigKey().startsWith("session_"))
                    .forEach(appConfigRepo::delete);
        } catch (Exception ignored) {}
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 3 * * ?")
    public void purgeExpiredSessions() {
        LocalDateTime now = LocalDateTime.now();
        ACTIVE_SESSIONS.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
        try {
            appConfigRepo.findAll().stream()
                    .filter(c -> c.getConfigKey() != null && c.getConfigKey().startsWith("session_"))
                    .forEach(c -> {
                        try {
                            LocalDateTime exp = LocalDateTime.parse(c.getConfigValue());
                            if (exp.isBefore(now)) {
                                appConfigRepo.delete(c);
                            }
                        } catch (Exception e) {
                            appConfigRepo.delete(c);
                        }
                    });
        } catch (Exception ignored) {}
    }

    public String createSessionTokenForBootstrap() {
        return createSessionToken();
    }

    public boolean isAppPasswordResetRequired() {
        return appConfigRepo.findById(com.billing.simple.billsoft.recovery.RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED)
                .map(AppConfig::getConfigValue)
                .map("true"::equalsIgnoreCase)
                .orElse(false);
    }

    public boolean isAuthEnabled() {
        if (isAppPasswordResetRequired()) {
            return true;
        }
        boolean enabled = appConfigRepo.findById("auth_enabled")
                .map(AppConfig::getConfigValue)
                .map(Boolean::parseBoolean)
                .orElse(false);
        if (!enabled) {
            return false;
        }
        String pw = getGlobalPassword();
        return pw != null && !pw.isBlank();
    }

    private String getGlobalPassword() {
        return appConfigRepo.findById("global_password")
                .map(AppConfig::getConfigValue)
                .orElse("");
    }

    private boolean checkPassword(String inputPassword, String storedPassword) {
        boolean valid = PasswordUtil.checkPassword(inputPassword, storedPassword);
        if (valid && storedPassword != null && !storedPassword.contains(":") && !storedPassword.isEmpty()) {
            // Auto-upgrade stored legacy plain text password to hashed
            try {
                AppConfig pwConfig = appConfigRepo.findById("global_password").orElse(new AppConfig());
                pwConfig.setConfigKey("global_password");
                pwConfig.setConfigValue(PasswordUtil.hashPassword(inputPassword));
                appConfigRepo.save(pwConfig);
            } catch (Exception ignored) {}
        }
        return valid;
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status() {
        Map<String, Object> response = new HashMap<>();
        response.put("authEnabled", isAuthEnabled());
        response.put("appPasswordSetupRequired", isAppPasswordResetRequired());
        return ResponseEntity.ok(response);
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, String> request) {
        String password = request != null ? request.get("password") : null;
        Map<String, Object> response = new HashMap<>();

        if (isAppPasswordResetRequired()) {
            response.put("success", false);
            response.put("appPasswordSetupRequired", true);
            response.put("message", "Your application password needs to be set up again. Please create a new application password.");
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN).body(response);
        }

        if (isAuthEnabled()) {
            String globalPassword = getGlobalPassword();
            if (!checkPassword(password, globalPassword)) {
                response.put("success", false);
                response.put("message", "Invalid password");
                return ResponseEntity.badRequest().body(response);
            }
        }

        String token = createSessionToken();

        response.put("success", true);
        response.put("token", token);
        response.put("message", "Login successful");
        return ResponseEntity.ok(response);
    }

    @PostMapping("/complete-password-setup")
    public ResponseEntity<Map<String, Object>> completePasswordSetup(@RequestBody Map<String, String> request) {
        if (!isAppPasswordResetRequired()) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "message", "Application password setup is not pending."));
        }
        String newPassword = request != null ? request.get("newPassword") : null;
        if (newPassword == null || newPassword.trim().length() < 4) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", "Please enter a new application password (at least 4 characters)."));
        }
        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword(newPassword.trim())));
        appConfigRepo.save(new AppConfig("auth_enabled", "true"));
        appConfigRepo.deleteById(com.billing.simple.billsoft.recovery.RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED);
        invalidateAllSessions();
        String token = createSessionToken();
        return ResponseEntity.ok(Map.of("success", true, "token", token));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(jakarta.servlet.http.HttpServletRequest request) {
        String token = request != null ? request.getHeader("X-Auth-Token") : null;
        if ((token == null || token.isBlank()) && request != null) {
            String bearer = request.getHeader("Authorization");
            if (bearer != null && bearer.startsWith("Bearer ")) {
                token = bearer.substring(7).trim();
            }
        }
        invalidateToken(token);
        if (featureLockController != null) {
            featureLockController.invalidateAllFeatureSessions();
        }
        return ResponseEntity.ok(Map.of("success", true));
    }

    @PostMapping("/enable")
    public ResponseEntity<Map<String, Object>> enableAuth(@RequestBody Map<String, String> request) {
        String newPassword = request != null ? request.get("password") : null;
        Map<String, Object> response = new HashMap<>();

        if (newPassword == null || newPassword.isBlank()) {
            response.put("success", false);
            response.put("message", "Password cannot be empty");
            return ResponseEntity.badRequest().body(response);
        }

        AppConfig pwConfig = appConfigRepo.findById("global_password").orElse(new AppConfig());
        pwConfig.setConfigKey("global_password");
        pwConfig.setConfigValue(PasswordUtil.hashPassword(newPassword));
        appConfigRepo.save(pwConfig);

        AppConfig authConfig = appConfigRepo.findById("auth_enabled").orElse(new AppConfig());
        authConfig.setConfigKey("auth_enabled");
        authConfig.setConfigValue("true");
        appConfigRepo.save(authConfig);

        String token = createSessionToken();

        response.put("success", true);
        response.put("token", token);
        response.put("message", "Authentication enabled successfully");
        return ResponseEntity.ok(response);
    }

    @PostMapping("/disable")
    public ResponseEntity<Map<String, Object>> disableAuth(@RequestBody Map<String, String> request) {
        String password = request != null ? request.get("password") : null;
        Map<String, Object> response = new HashMap<>();

        String globalPassword = getGlobalPassword();
        if (!checkPassword(password, globalPassword)) {
            response.put("success", false);
            response.put("message", "Incorrect password");
            return ResponseEntity.badRequest().body(response);
        }

        AppConfig authConfig = appConfigRepo.findById("auth_enabled").orElse(new AppConfig());
        authConfig.setConfigKey("auth_enabled");
        authConfig.setConfigValue("false");
        appConfigRepo.save(authConfig);

        invalidateAllSessions();

        response.put("success", true);
        response.put("message", "Authentication disabled successfully");
        return ResponseEntity.ok(response);
    }

    @PostMapping("/change-password")
    public ResponseEntity<Map<String, Object>> changePassword(@RequestBody Map<String, String> request) {
        String oldPassword = request != null ? request.get("oldPassword") : null;
        String newPassword = request != null ? request.get("newPassword") : null;

        String globalPassword = getGlobalPassword();
        Map<String, Object> response = new HashMap<>();

        if (!checkPassword(oldPassword, globalPassword)) {
            response.put("success", false);
            response.put("message", "Incorrect old password");
            return ResponseEntity.badRequest().body(response);
        }

        if (newPassword == null || newPassword.isBlank()) {
            response.put("success", false);
            response.put("message", "New password cannot be empty");
            return ResponseEntity.badRequest().body(response);
        }

        AppConfig config = appConfigRepo.findById("global_password").orElse(new AppConfig());
        config.setConfigKey("global_password");
        config.setConfigValue(PasswordUtil.hashPassword(newPassword));
        appConfigRepo.save(config);

        invalidateAllSessions();

        String token = createSessionToken();

        response.put("success", true);
        response.put("token", token);
        response.put("message", "Password changed successfully");
        return ResponseEntity.ok(response);
    }

    // SHA-256 hash of master recovery key
    private static final String MASTER_KEY_HASH = "3680e811ded1a1831a688d594243e727a23d8bc801a9e2fa31279dba46b635ce";

    @PostMapping("/reset-password-master")
    public ResponseEntity<Map<String, Object>> resetPasswordMaster(@RequestBody Map<String, String> request) {
        String masterPassword = request.get("masterPassword");
        String newPassword = request.get("newPassword");
        Map<String, Object> response = new HashMap<>();

        if (!verifyMasterPassword(masterPassword)) {
            response.put("success", false);
            response.put("message", "Invalid master password");
            return ResponseEntity.badRequest().body(response);
        }

        if (newPassword == null || newPassword.isBlank()) {
            response.put("success", false);
            response.put("message", "New password cannot be empty");
            return ResponseEntity.badRequest().body(response);
        }

        AppConfig pwConfig = appConfigRepo.findById("global_password").orElse(new AppConfig());
        pwConfig.setConfigKey("global_password");
        pwConfig.setConfigValue(PasswordUtil.hashPassword(newPassword));
        appConfigRepo.save(pwConfig);

        AppConfig authConfig = appConfigRepo.findById("auth_enabled").orElse(new AppConfig());
        authConfig.setConfigKey("auth_enabled");
        authConfig.setConfigValue("true");
        appConfigRepo.save(authConfig);

        invalidateAllSessions();

        String token = createSessionToken();

        response.put("success", true);
        response.put("token", token);
        response.put("message", "Global password reset successfully");
        return ResponseEntity.ok(response);
    }

    public boolean verifyMasterPassword(String input) {
        if (input == null || input.trim().isEmpty()) {
            return false;
        }
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return MASTER_KEY_HASH.equalsIgnoreCase(hex.toString());
        } catch (Exception e) {
            return false;
        }
    }

    @GetMapping("/remote-recovery/status")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> getRemoteRecoveryStatus(jakarta.servlet.http.HttpServletRequest request) {
        String remoteAddr = request != null ? request.getRemoteAddr() : "";
        if (!"127.0.0.1".equals(remoteAddr) && !"0:0:0:0:0:0:0:1".equals(remoteAddr) && !"::1".equals(remoteAddr)) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "Loopback access required."));
        }
        Map<String, Object> res = new HashMap<>();
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
        String pendingRaw = appConfigRepo.findById("recovery_pending_context").map(AppConfig::getConfigValue).orElse(null);
        if (pendingRaw != null && !pendingRaw.isBlank()) {
            try {
                Map<String, Object> ctx = om.readValue(pendingRaw, Map.class);
                res.put("hasPendingReset", true);
                res.put("pendingScope", ctx.get("scope"));
                res.put("pendingRequestId", ctx.get("requestId"));
            } catch (Exception ignored) {}
        }
        String activeRaw = appConfigRepo.findById(com.billing.simple.billsoft.recovery.RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE)
                .map(AppConfig::getConfigValue).orElse(null);
        if (activeRaw != null && !activeRaw.isBlank()) {
            try {
                Map<String, Object> env = om.readValue(activeRaw, Map.class);
                env.remove("codeVerifier");
                res.put("hasActiveEnvelope", true);
                res.put("activeEnvelope", env);
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(res);
    }

    @PostMapping("/remote-recovery/verify")
    public ResponseEntity<Map<String, Object>> verifyRemoteRecovery(
            @RequestBody Map<String, Object> payload,
            jakarta.servlet.http.HttpServletRequest request) {
        String remoteAddr = request != null ? request.getRemoteAddr() : "";
        if (!"127.0.0.1".equals(remoteAddr) && !"0:0:0:0:0:0:0:1".equals(remoteAddr) && !"::1".equals(remoteAddr)) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "Loopback access required."));
        }

        String lockoutStr = appConfigRepo.findById("recovery_lockout_until").map(AppConfig::getConfigValue).orElse(null);
        if (lockoutStr != null && !lockoutStr.isBlank()) {
            try {
                if (java.time.Instant.parse(lockoutStr).isAfter(java.time.Instant.now())) {
                    return ResponseEntity.status(429)
                            .body(Map.of("success", false, "error", "Too many failed attempts. Try again later."));
                } else {
                    appConfigRepo.deleteById("recovery_lockout_until");
                    appConfigRepo.deleteById("recovery_failed_attempts");
                }
            } catch (Exception ignored) {
                appConfigRepo.deleteById("recovery_lockout_until");
                appConfigRepo.deleteById("recovery_failed_attempts");
            }
        }

        Map<String, Object> effectivePayload = new HashMap<>(payload != null ? payload : Map.of());
        if ((effectivePayload.get("requestId") == null || effectivePayload.get("requestId").toString().isBlank())) {
            String activeRaw = appConfigRepo.findById(com.billing.simple.billsoft.recovery.RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE)
                    .map(AppConfig::getConfigValue).orElse(null);
            if (activeRaw != null && !activeRaw.isBlank()) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> stored = new com.fasterxml.jackson.databind.ObjectMapper().readValue(activeRaw, Map.class);
                    stored.forEach(effectivePayload::putIfAbsent);
                } catch (Exception ignored) {}
            }
        }

        String tempCode = effectivePayload.get("recoveryCode") != null ? effectivePayload.get("recoveryCode").toString().trim() : "";
        String requestId = effectivePayload.get("requestId") != null ? effectivePayload.get("requestId").toString().trim() : "";
        String licenseId = effectivePayload.get("licenseId") != null ? effectivePayload.get("licenseId").toString().trim() : "";
        String machineId = effectivePayload.get("machineId") != null ? effectivePayload.get("machineId").toString().trim() : "";
        String scope = effectivePayload.get("scope") != null ? effectivePayload.get("scope").toString().trim() : "";
        String issuedAt = effectivePayload.get("issuedAt") != null ? effectivePayload.get("issuedAt").toString().trim() : "";
        String expiresAt = effectivePayload.get("expiresAt") != null ? effectivePayload.get("expiresAt").toString().trim() : "";
        String codeVerifier = effectivePayload.get("codeVerifier") != null ? effectivePayload.get("codeVerifier").toString().trim() : "";
        String keyId = effectivePayload.get("keyId") != null ? effectivePayload.get("keyId").toString().trim() : com.billing.simple.billsoft.recovery.RemoteRecoveryVerifierService.DEFAULT_KEY_ID;
        String signature = effectivePayload.get("signature") != null ? effectivePayload.get("signature").toString().trim() : "";

        String localLicenseId = licenseCoordinator != null ? licenseCoordinator.getLicenseId() : "";
        String localMachineId = licenseCoordinator != null ? licenseCoordinator.getMachineId() : "";
        if (localLicenseId == null || localLicenseId.isBlank() || localMachineId == null || localMachineId.isBlank()) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Local installation identity unavailable."));
        }

        if (!java.util.List.of("APP_PASSWORD", "FEATURE_PIN", "BOTH").contains(scope)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Unsupported recovery scope."));
        }
        try {
            if (expiresAt.isEmpty() || java.time.Instant.parse(expiresAt).isBefore(java.time.Instant.now())) {
                return ResponseEntity.status(org.springframework.http.HttpStatus.GONE)
                        .body(Map.of("success", false, "error", "Recovery authorization expired."));
            }
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Malformed expiry timestamp."));
        }
        com.billing.simple.billsoft.recovery.RemoteRecoveryVerifierService verifier =
                remoteRecoveryVerifierService != null
                        ? remoteRecoveryVerifierService
                        : new com.billing.simple.billsoft.recovery.RemoteRecoveryVerifierService(appConfigRepo);
        if (!verifier.verifySignatureAndState(
                requestId, licenseId, machineId, scope, issuedAt, expiresAt, codeVerifier, keyId, signature,
                localLicenseId, localMachineId, java.time.Instant.now())) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Invalid, expired, replayed, revoked, or mismatched recovery authorization."));
        }

        if (!PasswordUtil.verifyPinPbkdf2(tempCode, codeVerifier)) {
            int attempts = 1;
            try {
                attempts = Integer.parseInt(appConfigRepo.findById("recovery_failed_attempts")
                        .map(AppConfig::getConfigValue).orElse("0")) + 1;
            } catch (Exception ignored) {}
            appConfigRepo.save(new AppConfig("recovery_failed_attempts", String.valueOf(attempts)));
            if (attempts >= 5) {
                appConfigRepo.save(new AppConfig("recovery_lockout_until",
                        java.time.Instant.now().plusSeconds(900).toString()));
            }
            return ResponseEntity.status(org.springframework.http.HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Invalid recovery code."));
        }

        appConfigRepo.deleteById("recovery_failed_attempts");
        appConfigRepo.deleteById("recovery_lockout_until");

        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(tempCode.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            String ackProof = java.util.Base64.getEncoder().encodeToString(
                    mac.doFinal((requestId + ":" + licenseId + ":" + machineId).getBytes(java.nio.charset.StandardCharsets.UTF_8)));

            appConfigRepo.save(new AppConfig("recovery_pending_scope", scope));
            appConfigRepo.save(new AppConfig("recovery_pending_context",
                    new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                            "requestId", requestId,
                            "licenseId", licenseId,
                            "machineId", machineId,
                            "scope", scope,
                            "ackProof", ackProof,
                            "stage", "RECOVERY_PENDING"))));
            if (remoteRecoverySyncService != null) {
                remoteRecoverySyncService.sendReceiptAcknowledgementAsync(requestId, licenseId, machineId, ackProof);
            }
            return ResponseEntity.ok(Map.of("success", true, "scope", scope, "stage", "RECOVERY_PENDING"));
        } catch (Exception e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("success", false, "error", "Failed to persist pending recovery context."));
        }
    }

    @PostMapping("/remote-recovery/complete")
    @org.springframework.transaction.annotation.Transactional
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> completeRemoteRecovery(
            @RequestBody Map<String, String> payload,
            jakarta.servlet.http.HttpServletRequest request) {
        String remoteAddr = request != null ? request.getRemoteAddr() : "";
        if (!"127.0.0.1".equals(remoteAddr) && !"0:0:0:0:0:0:0:1".equals(remoteAddr) && !"::1".equals(remoteAddr)) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "Loopback access required."));
        }
        String ctxRaw = appConfigRepo.findById("recovery_pending_context").map(AppConfig::getConfigValue).orElse(null);
        if (ctxRaw == null || ctxRaw.isBlank()) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "No pending recovery context."));
        }
        try {
            com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
            Map<String, String> ctx = om.readValue(ctxRaw, Map.class);
            String scope = ctx.get("scope");
            String newPassword = payload.get("newPassword");
            String newPin = payload.get("newPin");

            if ("APP_PASSWORD".equals(scope) || "BOTH".equals(scope)) {
                if (newPassword == null || newPassword.trim().isEmpty()) {
                    return ResponseEntity.badRequest().body(Map.of("success", false, "error", "New App Password required."));
                }
            }
            if ("FEATURE_PIN".equals(scope) || "BOTH".equals(scope)) {
                if (newPin == null || !newPin.trim().matches("^\\d{4,6}$") || "0000".equals(newPin.trim())) {
                    return ResponseEntity.badRequest().body(Map.of("success", false, "error", "New Feature Lock PIN must be 4-6 digits and not 0000."));
                }
            }
            if ("APP_PASSWORD".equals(scope) || "BOTH".equals(scope)) {
                appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword(newPassword.trim())));
                appConfigRepo.save(new AppConfig("auth_enabled", "true"));
                invalidateAllSessions();
            }
            if ("FEATURE_PIN".equals(scope) || "BOTH".equals(scope)) {
                appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(newPin.trim())));
                appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
                appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
                if (featureLockController != null) {
                    featureLockController.invalidateAllFeatureSessions();
                }
            }

            java.nio.file.Path dir = java.nio.file.Paths.get(System.getProperty("user.home"), ".rupeecrm");
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path marker = dir.resolve("consumed-recovery.json");
            java.nio.file.Path bak = dir.resolve("consumed-recovery.json.bak");
            if (java.nio.file.Files.exists(marker)) {
                java.nio.file.Files.copy(marker, bak, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            Map<String, Object> root = java.nio.file.Files.exists(marker)
                    ? om.readValue(marker.toFile(), Map.class)
                    : new java.util.LinkedHashMap<>();
            Map<String, Object> consumed = root.get("consumed") instanceof Map
                    ? (Map<String, Object>) root.get("consumed")
                    : new java.util.LinkedHashMap<>();
            String reqId = ctx.get("requestId");
            String completedAt = java.time.Instant.now().toString();
            consumed.put(reqId, Map.of(
                    "requestId", reqId,
                    "licenseId", ctx.get("licenseId"),
                    "machineId", ctx.get("machineId"),
                    "scope", scope,
                    "completionStatus", "CREDENTIAL_REPLACED",
                    "completedAt", completedAt,
                    "ackProof", ctx.get("ackProof")));
            root.put("consumed", consumed);

            java.nio.file.Path tmp = dir.resolve("consumed-recovery.json.tmp." + System.currentTimeMillis());
            java.nio.file.Files.writeString(tmp, om.writeValueAsString(root), java.nio.charset.StandardCharsets.UTF_8);
            try {
                java.nio.file.Files.move(tmp, marker, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception e) {
                java.nio.file.Files.move(tmp, marker, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            appConfigRepo.save(new AppConfig("consumed_recovery_ids", om.writeValueAsString(consumed.keySet())));
            com.billing.simple.billsoft.recovery.RemoteRecoveryVerifierService verifier =
                    remoteRecoveryVerifierService != null
                            ? remoteRecoveryVerifierService
                            : new com.billing.simple.billsoft.recovery.RemoteRecoveryVerifierService(appConfigRepo);
            verifier.markConsumed(reqId, java.time.Instant.now());
            java.util.List<Map<String, Object>> ackQueue = new java.util.ArrayList<>();
            String existingAcksRaw = appConfigRepo.findById("pending_recovery_acks").map(AppConfig::getConfigValue).orElse(null);
            if (existingAcksRaw != null && !existingAcksRaw.isBlank()) {
                try {
                    ackQueue.addAll(om.readValue(existingAcksRaw, java.util.List.class));
                } catch (Exception ignored) {}
            }
            boolean alreadyQueued = ackQueue.stream().anyMatch(a -> reqId.equals(String.valueOf(a.get("requestId"))));
            if (!alreadyQueued) {
                ackQueue.add(Map.of(
                        "requestId", reqId,
                        "licenseId", ctx.get("licenseId"),
                        "machineId", ctx.get("machineId"),
                        "ackProof", ctx.get("ackProof"),
                        "completionStatus", "CREDENTIAL_REPLACED",
                        "completedAt", completedAt));
            }
            appConfigRepo.save(new AppConfig("pending_recovery_acks", om.writeValueAsString(ackQueue)));
            appConfigRepo.deleteById("recovery_pending_scope");
            appConfigRepo.deleteById("recovery_pending_context");
            appConfigRepo.deleteById(com.billing.simple.billsoft.recovery.RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE);
            if (remoteRecoverySyncService != null) {
                java.util.concurrent.CompletableFuture.runAsync(remoteRecoverySyncService::retryPendingAcknowledgements);
            }

            return ResponseEntity.ok(Map.of("success", true, "stage", "LOCAL_COMPLETION_COMMITTED"));
        } catch (Exception e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("success", false, "error", "Failed to complete remote recovery: " + e.getMessage()));
        }
    }

    @GetMapping("/sync-status")
    public ResponseEntity<Map<String, Object>> getLockScreenSyncStatus() {
        Map<String, Object> resp = new java.util.LinkedHashMap<>();
        if (gitCheckSchedulerService != null) {
            resp.putAll(gitCheckSchedulerService.getSyncStatus());
        } else {
            resp.put("inFlight", false);
            resp.put("outcome", "IDLE");
            resp.put("lastSuccessAt", null);
        }
        resp.put("authEnabled", "true".equalsIgnoreCase(
                appConfigRepo.findById("auth_enabled").map(AppConfig::getConfigValue).orElse("false")));
        resp.put("recoveryPendingScope",
                appConfigRepo.findById("recovery_pending_scope").map(AppConfig::getConfigValue).orElse(null));
        return ResponseEntity.ok(resp);
    }

    @PostMapping("/sync-refresh")
    public ResponseEntity<Map<String, Object>> triggerLockScreenSyncRefresh() {
        Map<String, Object> resp = new java.util.LinkedHashMap<>();
        if (gitCheckSchedulerService != null) {
            resp.putAll(gitCheckSchedulerService.syncAll(true));
        } else {
            boolean ok = true;
            if (remoteRecoverySyncService != null) {
                try {
                    ok = remoteRecoverySyncService.pollRecoveryEnvelope();
                } catch (Exception e) {
                    ok = false;
                }
            }
            if (licenseCoordinator != null) {
                try {
                    licenseCoordinator.syncWithRegistry(true);
                } catch (Exception e) {
                    ok = false;
                }
            }
            resp.put("success", ok);
            resp.put("outcome", ok ? "SUCCESS" : "OFFLINE_OR_ERROR");
            if (!ok) {
                resp.put("error", "Unable to reach remote server. Retained last known state.");
            }
        }
        boolean authEnabled = "true".equalsIgnoreCase(
                appConfigRepo.findById("auth_enabled").map(AppConfig::getConfigValue).orElse("false"));
        resp.put("authEnabled", authEnabled);
        resp.put("recoveryPendingScope",
                appConfigRepo.findById("recovery_pending_scope").map(AppConfig::getConfigValue).orElse(null));
        return ResponseEntity.ok(resp);
    }
}
