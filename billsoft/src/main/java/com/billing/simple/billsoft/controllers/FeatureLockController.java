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

    @PostMapping("/verify")
    public ResponseEntity<Map<String, Object>> verifyPin(@RequestBody Map<String, String> payload) {
        String pin = payload != null ? payload.get("pin") : null;
        String storedHash = getConfig(KEY_PIN_HASH, "");
        if (storedHash == null || storedHash.isBlank()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "Feature Lock PIN is not configured."));
        }
        if (pin == null || !PasswordUtil.verifyPinPbkdf2(pin.trim(), storedHash)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Incorrect Feature Lock PIN."));
        }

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

    @PostMapping("/update")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> updateConfig(@RequestBody Map<String, Object> payload) {
        if (payload == null) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Payload required."));
        }
        boolean enabled = payload.get("enabled") == null || Boolean.parseBoolean(payload.get("enabled").toString());
        String newPin = payload.get("pin") != null ? payload.get("pin").toString().trim() : null;
        Collection<String> rawFeatures = payload.get("features") instanceof Collection
                ? (Collection<String>) payload.get("features") : List.of("hr");
        Set<String> normalized = normalizeFeatures(rawFeatures);

        if (newPin != null && !newPin.isEmpty()) {
            if (!newPin.matches("^\\d{4,6}$") || "0000".equals(newPin)) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "error", "PIN must be 4-6 digits and not 0000."));
            }
            setConfig(KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(newPin));
            invalidateAllFeatureSessions();
        }

        setConfig(KEY_ENABLED, String.valueOf(enabled));
        setConfig(KEY_FEATURES, String.join(",", normalized));
        if (payload.get("timeoutMinutes") != null) {
            setConfig(KEY_TIMEOUT, payload.get("timeoutMinutes").toString());
        }
        setConfig(KEY_SETUP_STATE, "COMPLETE");
        setConfig(KEY_MIGRATED, "true");

        return ResponseEntity.ok(Map.of("success", true, "setupState", "COMPLETE"));
    }

    @PostMapping("/migrate-local")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> migrateLocal(@RequestBody(required = false) Map<String, Object> payload) {
        if ("COMPLETE".equals(getConfig(KEY_SETUP_STATE, ""))) {
            return ResponseEntity.ok(Map.of("success", true, "setupState", "COMPLETE", "alreadyMigrated", true));
        }

        String localPin = payload != null && payload.get("pin") != null ? payload.get("pin").toString().trim() : "";
        boolean hasValidLocalPin = localPin.matches("^\\d{4,6}$") && !"0000".equals(localPin);
        Collection<String> rawFeatures = payload != null && payload.get("features") instanceof Collection
                ? (Collection<String>) payload.get("features") : List.of("hr");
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
        String appPassword = payload != null ? payload.get("appPassword") : null;
        String newPin = payload != null ? payload.get("newPin") : null;

        String globalPassword = getConfig("global_password", "");
        if (globalPassword == null || globalPassword.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "System App Password is not configured."));
        }
        if (appPassword == null || !PasswordUtil.checkPassword(appPassword, globalPassword)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "Incorrect System App Password."));
        }
        if (newPin == null || !newPin.trim().matches("^\\d{4,6}$") || "0000".equals(newPin.trim())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "error", "New PIN must be 4-6 digits and not 0000."));
        }

        setConfig(KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2(newPin.trim()));
        setConfig(KEY_ENABLED, "true");
        setConfig(KEY_SETUP_STATE, "COMPLETE");
        invalidateAllFeatureSessions();

        return ResponseEntity.ok(Map.of("success", true));
    }
}
