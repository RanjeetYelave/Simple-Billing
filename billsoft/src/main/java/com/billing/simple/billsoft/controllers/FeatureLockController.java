package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.util.PasswordUtil;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/security/feature-lock")
public class FeatureLockController {

    public static final String KEY_SETUP_STATE = "security_setup_state";
    public static final String KEY_ENABLED = "feature_lock_enabled";
    public static final String KEY_PIN_HASH = "feature_lock_pin_hash";
    public static final String KEY_FEATURES = "feature_lock_features";
    public static final String KEY_TIMEOUT = "feature_lock_timeout_minutes";
    public static final String KEY_MIGRATED = "feature_lock_migrated";
    public static final String SESSION_PREFIX = "feature_session_";
    public static final String KEY_VERIFY_FAILS = "feature_lock_verify_fails";
    public static final String KEY_VERIFY_LOCKOUT = "feature_lock_verify_lockout_until";
    private static final int MAX_PIN_ATTEMPTS = 5;
    private static final int PIN_LOCKOUT_MINUTES = 15;

    private final AppConfigRepository appConfigRepo;
    private final FirmDetailsRepository firmDetailsRepo;

    public FeatureLockController(AppConfigRepository appConfigRepo, FirmDetailsRepository firmDetailsRepo) {
        this.appConfigRepo = appConfigRepo;
        this.firmDetailsRepo = firmDetailsRepo;
    }

    private String getConfig(String key, String def) {
        return appConfigRepo.findById(key).map(AppConfig::getConfigValue).orElse(def);
    }

    private void setConfig(String key, String value) {
        appConfigRepo.save(new AppConfig(key, value));
    }

    private Set<String> normalizeFeatures(Collection<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        out.add("hr"); // HR is always mandatory
        if (raw != null) {
            for (String f : raw) {
                if (f != null && !f.isBlank()) {
                    out.add(f.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    @jakarta.annotation.PostConstruct
    public void clearSessionsOnStartup() {
        invalidateAllFeatureSessions();
    }

    public void invalidateAllFeatureSessions() {
        List<AppConfig> all = appConfigRepo.findAll();
        for (AppConfig cfg : all) {
            if (cfg.getConfigKey() != null && cfg.getConfigKey().startsWith(SESSION_PREFIX)) {
                appConfigRepo.deleteById(cfg.getConfigKey());
            }
        }
    }

    public void pruneExpiredFeatureSessions() {
        LocalDateTime now = LocalDateTime.now();
        for (AppConfig cfg : appConfigRepo.findAll()) {
            if (cfg.getConfigKey() != null && cfg.getConfigKey().startsWith(SESSION_PREFIX)) {
                try {
                    if (LocalDateTime.parse(cfg.getConfigValue()).isBefore(now)) {
                        appConfigRepo.deleteById(cfg.getConfigKey());
                    }
                } catch (Exception e) {
                    appConfigRepo.deleteById(cfg.getConfigKey());
                }
            }
        }
    }

    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getConfigStatus() {
        String setupState = getConfig(KEY_SETUP_STATE,
                firmDetailsRepo.count() > 0 ? "EXISTING_NEEDS_MIGRATION" : "FRESH_INSTALL");
        boolean enabled = Boolean.parseBoolean(getConfig(KEY_ENABLED, "true"));
        String pinHash = getConfig(KEY_PIN_HASH, "");
        boolean hasPin = pinHash != null && !pinHash.isBlank();
        String featuresRaw = getConfig(KEY_FEATURES, "hr");
        List<String> features = Arrays.stream(featuresRaw.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
        if (!features.contains("hr")) {
            features.add(0, "hr");
        }
        int timeoutMinutes = 5;
        try {
            timeoutMinutes = Integer.parseInt(getConfig(KEY_TIMEOUT, "5"));
        } catch (NumberFormatException ignored) {}

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("setupState", setupState);
        res.put("enabled", enabled);
        res.put("hasPin", hasPin);
        res.put("features", features);
        res.put("timeoutMinutes", timeoutMinutes);
        return ResponseEntity.ok(res);
    }

    private ResponseEntity<Map<String, Object>> checkPinLockout() {
        String lockoutUntilStr = getConfig(KEY_VERIFY_LOCKOUT, null);
        if (lockoutUntilStr != null && !lockoutUntilStr.isBlank()) {
            try {
                LocalDateTime until = LocalDateTime.parse(lockoutUntilStr);
                if (LocalDateTime.now().isBefore(until)) {
                    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                            .body(Map.of("success", false, "lockedOut", true,
                                    "error", "Too many failed attempts. Please try again later."));
                }
                setConfig(KEY_VERIFY_LOCKOUT, "");
                setConfig(KEY_VERIFY_FAILS, "0");
            } catch (Exception ignored) {}
        }
        return null;
    }

    private void recordFailedPinAttempt() {
        int fails = 0;
        try {
            fails = Integer.parseInt(getConfig(KEY_VERIFY_FAILS, "0"));
        } catch (NumberFormatException ignored) {}
        fails++;
        setConfig(KEY_VERIFY_FAILS, String.valueOf(fails));
        if (fails >= MAX_PIN_ATTEMPTS) {
            setConfig(KEY_VERIFY_LOCKOUT, LocalDateTime.now().plusMinutes(PIN_LOCKOUT_MINUTES).toString());
        }
    }

    private void clearFailedPinAttempts() {
        setConfig(KEY_VERIFY_FAILS, "0");
        setConfig(KEY_VERIFY_LOCKOUT, "");
    }

    @PostMapping("/verify")
    public ResponseEntity<Map<String, Object>> verifyPin(@RequestBody Map<String, String> payload) {
        ResponseEntity<Map<String, Object>> lockout = checkPinLockout();
        if (lockout != null) {
            return lockout;
        }
        String pin = payload != null ? payload.get("pin") : null;
        String storedHash = getConfig(KEY_PIN_HASH, "");
        if (storedHash == null || storedHash.isBlank()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "Feature Lock PIN is not configured."));
        }
        if (pin == null || !PasswordUtil.verifyPinPbkdf2(pin.trim(), storedHash)) {
            recordFailedPinAttempt();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Incorrect Feature Lock PIN."));
        }
        clearFailedPinAttempts();

        pruneExpiredFeatureSessions();
        int timeoutMinutes = 5;
        try {
            timeoutMinutes = Math.max(1, Integer.parseInt(getConfig(KEY_TIMEOUT, "5")));
        } catch (NumberFormatException ignored) {}

        String token = UUID.randomUUID().toString();
        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(timeoutMinutes);
        setConfig(SESSION_PREFIX + token, expiresAt.toString());

        return ResponseEntity.ok(Map.of(
                "success", true,
                "featureToken", token,
                "expiresAt", expiresAt.toString()));
    }

    private boolean isValidFeatureToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String sessionKey = SESSION_PREFIX + token.trim();
        String expiryStr = appConfigRepo.findById(sessionKey).map(AppConfig::getConfigValue).orElse(null);
        if (expiryStr == null || expiryStr.isBlank()) {
            return false;
        }
        try {
            LocalDateTime expiry = LocalDateTime.parse(expiryStr);
            if (!LocalDateTime.now().isBefore(expiry)) {
                appConfigRepo.deleteById(sessionKey);
                return false;
            }
            return true;
        } catch (Exception e) {
            appConfigRepo.deleteById(sessionKey);
            return false;
        }
    }

    @PostMapping("/update")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> updateConfig(
            @RequestBody Map<String, Object> payload,
            jakarta.servlet.http.HttpServletRequest request) {
        if (payload == null) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Payload required."));
        }

        String existingPinHash = getConfig(KEY_PIN_HASH, "");
        boolean hasExistingPin = existingPinHash != null && !existingPinHash.isBlank();

        if (hasExistingPin) {
            String featureToken = request != null ? request.getHeader("X-Feature-Lock-Token") : null;
            boolean tokenAuthorized = isValidFeatureToken(featureToken);
            if (!tokenAuthorized) {
                Object currentPinObj = payload.get("currentPin");
                if (currentPinObj != null && !currentPinObj.toString().isBlank()) {
                    if (!PasswordUtil.verifyPinPbkdf2(currentPinObj.toString().trim(), existingPinHash)) {
                        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                                .body(Map.of("success", false, "error", "INVALID_FEATURE_PIN", "message", "Incorrect current Feature Lock PIN."));
                    }
                } else {
                    String errCode = (featureToken != null && !featureToken.isBlank()) ? "FEATURE_LOCK_EXPIRED" : "FEATURE_LOCK_REQUIRED";
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body(Map.of("success", false, "error", errCode, "message", "Feature Lock authorization is required to modify settings."));
                }
            }
        }

        boolean enabled = payload.get("enabled") == null || Boolean.parseBoolean(payload.get("enabled").toString());
        String newPin = payload.get("pin") != null ? payload.get("pin").toString().trim() : null;

        if (!hasExistingPin && (newPin == null || newPin.isEmpty())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "error", "Initial Feature Lock PIN is required."));
        }
        if (newPin != null && !newPin.isEmpty()) {
            if (!newPin.matches("^\\d{4,6}$") || "0000".equals(newPin)) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "error", "PIN must be 4-6 digits and not 0000."));
            }
        }

        Integer parsedTimeout = null;
        if (payload.get("timeoutMinutes") != null) {
            try {
                parsedTimeout = Integer.parseInt(payload.get("timeoutMinutes").toString().trim());
                if (parsedTimeout < 0) {
                    return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Timeout must be 0 or greater."));
                }
            } catch (NumberFormatException e) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Invalid timeoutMinutes value."));
            }
        }

        Collection<String> rawFeatures;
        if (payload.get("features") instanceof Collection<?> provided) {
            rawFeatures = (Collection<String>) provided;
        } else {
            String existingFeatures = getConfig(KEY_FEATURES, "hr");
            rawFeatures = Arrays.stream(existingFeatures.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
        }
        Set<String> normalized = normalizeFeatures(rawFeatures);

        boolean pinChanged = newPin != null && !newPin.isEmpty();
        if (pinChanged) {
            setConfig(KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(newPin));
        }

        setConfig(KEY_ENABLED, String.valueOf(enabled));
        setConfig(KEY_FEATURES, String.join(",", normalized));
        if (parsedTimeout != null) {
            setConfig(KEY_TIMEOUT, String.valueOf(parsedTimeout));
        }
        setConfig(KEY_SETUP_STATE, "COMPLETE");
        setConfig(KEY_MIGRATED, "true");

        if (pinChanged || !enabled) {
            invalidateAllFeatureSessions();
        }

        return ResponseEntity.ok(Map.of("success", true, "setupState", "COMPLETE"));
    }

    @PostMapping("/migrate-local")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> migrateLocal(@RequestBody(required = false) Map<String, Object> payload) {
        String currentSetupState = getConfig(KEY_SETUP_STATE, "");
        String existingPinHash = getConfig(KEY_PIN_HASH, "");
        boolean hasExistingPin = existingPinHash != null && !existingPinHash.isBlank();

        if ("COMPLETE".equals(currentSetupState)) {
            return ResponseEntity.ok(Map.of("success", true, "setupState", "COMPLETE", "alreadyMigrated", true));
        }

        if (hasExistingPin) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of(
                            "success", false,
                            "error", "FEATURE_PIN_ALREADY_CONFIGURED",
                            "setupState", currentSetupState.isBlank() ? "INCONSISTENT" : currentSetupState));
        }

        String localPin = payload != null && payload.get("pin") != null ? payload.get("pin").toString().trim() : "";
        boolean hasValidLocalPin = localPin.matches("^\\d{4,6}$") && !"0000".equals(localPin);

        if ("FEATURE_PIN_REQUIRED".equals(currentSetupState) && !hasValidLocalPin) {
            return ResponseEntity.ok(Map.of("success", true, "setupState", "FEATURE_PIN_REQUIRED", "alreadyMigrated", true));
        }

        Collection<String> rawFeatures;
        if (payload != null && payload.get("features") instanceof Collection<?> provided && !provided.isEmpty()) {
            rawFeatures = (Collection<String>) provided;
        } else {
            String existingFeatures = getConfig(KEY_FEATURES, "hr");
            rawFeatures = Arrays.stream(existingFeatures.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
        }
        Set<String> normalized = normalizeFeatures(rawFeatures);

        setConfig(KEY_ENABLED, "true");
        setConfig(KEY_FEATURES, String.join(",", normalized));
        setConfig(KEY_MIGRATED, "true");

        if (hasValidLocalPin) {
            setConfig(KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(localPin));
            setConfig(KEY_SETUP_STATE, "COMPLETE");
            return ResponseEntity.ok(Map.of("success", true, "setupState", "COMPLETE"));
        } else {
            setConfig(KEY_SETUP_STATE, "FEATURE_PIN_REQUIRED");
            return ResponseEntity.ok(Map.of("success", true, "setupState", "FEATURE_PIN_REQUIRED"));
        }
    }

    @PostMapping("/reset-with-app-password")
    public ResponseEntity<Map<String, Object>> resetWithAppPassword(@RequestBody Map<String, String> payload) {
        ResponseEntity<Map<String, Object>> lockout = checkPinLockout();
        if (lockout != null) {
            return lockout;
        }
        String appPassword = payload != null ? payload.get("appPassword") : null;
        String newPin = payload != null ? payload.get("newPin") : null;

        String globalPassword = getConfig("global_password", "");
        if (globalPassword == null || globalPassword.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "System App Password is not configured."));
        }
        if (appPassword == null || !PasswordUtil.checkPassword(appPassword, globalPassword)) {
            recordFailedPinAttempt();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Incorrect System App Password."));
        }
        if (newPin == null || !newPin.trim().matches("^\\d{4,6}$") || "0000".equals(newPin.trim())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "error", "New PIN must be 4-6 digits and not 0000."));
        }

        clearFailedPinAttempts();
        setConfig(KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(newPin.trim()));
        setConfig(KEY_ENABLED, "true");
        setConfig(KEY_SETUP_STATE, "COMPLETE");
        invalidateAllFeatureSessions();

        return ResponseEntity.ok(Map.of("success", true));
    }
}
