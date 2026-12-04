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

    public boolean isAuthEnabled() {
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
        return ResponseEntity.ok(response);
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, String> request) {
        String password = request != null ? request.get("password") : null;
        Map<String, Object> response = new HashMap<>();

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

    @PostMapping("/remote-recovery/verify")
    public ResponseEntity<Map<String, Object>> verifyRemoteRecovery(
            @RequestBody Map<String, Object> payload,
            jakarta.servlet.http.HttpServletRequest request) {
        String remoteAddr = request != null ? request.getRemoteAddr() : "";
        if (!"127.0.0.1".equals(remoteAddr) && !"0:0:0:0:0:0:0:1".equals(remoteAddr) && !"::1".equals(remoteAddr)) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "Loopback access required."));
        }

        String lockoutStr = appConfigRepository.findById("recovery_lockout_until").map(AppConfig::getConfigValue).orElse(null);
        if (lockoutStr != null && !lockoutStr.isBlank()) {
            try {
                if (java.time.Instant.parse(lockoutStr).isAfter(java.time.Instant.now())) {
                    return ResponseEntity.status(429)
                            .body(Map.of("success", false, "error", "Too many failed attempts. Try again later."));
                }
            } catch (Exception ignored) {}
        }

        String tempCode = payload != null && payload.get("recoveryCode") != null ? payload.get("recoveryCode").toString().trim() : "";
        String requestId = payload != null && payload.get("requestId") != null ? payload.get("requestId").toString().trim() : "";
        String licenseId = payload != null && payload.get("licenseId") != null ? payload.get("licenseId").toString().trim() : "";
        String machineId = payload != null && payload.get("machineId") != null ? payload.get("machineId").toString().trim() : "";
        String scope = payload != null && payload.get("scope") != null ? payload.get("scope").toString().trim() : "";
        String issuedAt = payload != null && payload.get("issuedAt") != null ? payload.get("issuedAt").toString().trim() : "";
        String expiresAt = payload != null && payload.get("expiresAt") != null ? payload.get("expiresAt").toString().trim() : "";
        String codeVerifier = payload != null && payload.get("codeVerifier") != null ? payload.get("codeVerifier").toString().trim() : "";
        String signature = payload != null && payload.get("signature") != null ? payload.get("signature").toString().trim() : "";

        if (!List.of("APP_PASSWORD", "FEATURE_PIN", "BOTH").contains(scope)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Unsupported recovery scope."));
        }
        if (expiresAt.isEmpty() || java.time.Instant.parse(expiresAt).isBefore(java.time.Instant.now())) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.GONE)
                    .body(Map.of("success", false, "error", "Recovery authorization expired."));
        }
        // Verify Ed25519 signature against trusted LicensingConfig public key
        try {
            String canonical = String.join("\n", requestId, licenseId, machineId, scope, issuedAt, expiresAt, codeVerifier);
            byte[] pubBytes = java.util.Base64.getDecoder().decode(
                    com.billing.simple.billsoft.licensing.LicensingConfig.MASTER_PUBLIC_KEY_X509_BASE64);
            java.security.PublicKey pubKey = java.security.KeyFactory.getInstance("Ed25519")
                    .generatePublic(new java.security.spec.X509EncodedKeySpec(pubBytes));
            java.security.Signature sig = java.security.Signature.getInstance("Ed25519");
            sig.initVerify(pubKey);
            sig.update(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (signature.isEmpty() || !sig.verify(java.util.Base64.getDecoder().decode(signature))) {
                return ResponseEntity.status(org.springframework.http.HttpStatus.UNAUTHORIZED)
                        .body(Map.of("success", false, "error", "Invalid recovery authorization signature."));
            }
        } catch (Exception e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Signature verification failed."));
        }

        if (!PasswordUtil.verifyPinPbkdf2(tempCode, codeVerifier)) {
            int attempts = 1;
            try {
                attempts = Integer.parseInt(appConfigRepository.findById("recovery_failed_attempts")
                        .map(AppConfig::getConfigValue).orElse("0")) + 1;
            } catch (Exception ignored) {}
            appConfigRepository.save(new AppConfig("recovery_failed_attempts", String.valueOf(attempts)));
            if (attempts >= 5) {
                appConfigRepository.save(new AppConfig("recovery_lockout_until",
                        java.time.Instant.now().plusSeconds(900).toString()));
            }
            return ResponseEntity.status(org.springframework.http.HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Invalid recovery code."));
        }

        appConfigRepository.deleteById("recovery_failed_attempts");
        appConfigRepository.deleteById("recovery_lockout_until");

        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(tempCode.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            String ackProof = java.util.Base64.getEncoder().encodeToString(
                    mac.doFinal((requestId + ":" + licenseId + ":" + machineId).getBytes(java.nio.charset.StandardCharsets.UTF_8)));

            appConfigRepository.save(new AppConfig("recovery_pending_scope", scope));
            appConfigRepository.save(new AppConfig("recovery_pending_context",
                    new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                            "requestId", requestId,
                            "licenseId", licenseId,
                            "machineId", machineId,
                            "scope", scope,
                            "ackProof", ackProof,
                            "stage", "RECOVERY_PENDING"))));
            return ResponseEntity.ok(Map.of("success", true, "scope", scope, "stage", "RECOVERY_PENDING"));
        } catch (Exception e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("success", false, "error", "Failed to persist pending recovery context."));
        }
    }

    @PostMapping("/remote-recovery/complete")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> completeRemoteRecovery(@RequestBody Map<String, String> payload) {
        String ctxRaw = appConfigRepository.findById("recovery_pending_context").map(AppConfig::getConfigValue).orElse(null);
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
                appConfigRepository.save(new AppConfig("global_password", PasswordUtil.hashPassword(newPassword.trim())));
                appConfigRepository.save(new AppConfig("auth_enabled", "true"));
                invalidateAllSessions();
            }
            if ("FEATURE_PIN".equals(scope) || "BOTH".equals(scope)) {
                appConfigRepository.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(newPin.trim())));
                appConfigRepository.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
                appConfigRepository.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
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

            appConfigRepository.save(new AppConfig("consumed_recovery_ids", om.writeValueAsString(consumed.keySet())));
            appConfigRepository.save(new AppConfig("pending_recovery_acks", om.writeValueAsString(List.of(Map.of(
                    "requestId", reqId,
                    "licenseId", ctx.get("licenseId"),
                    "machineId", ctx.get("machineId"),
                    "ackProof", ctx.get("ackProof"),
                    "completionStatus", "CREDENTIAL_REPLACED",
                    "completedAt", completedAt)))));
            appConfigRepository.deleteById("recovery_pending_scope");
            appConfigRepository.deleteById("recovery_pending_context");

            return ResponseEntity.ok(Map.of("success", true, "stage", "LOCAL_COMPLETION_COMMITTED"));
        } catch (Exception e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("success", false, "error", "Failed to complete remote recovery: " + e.getMessage()));
        }
    }
}
