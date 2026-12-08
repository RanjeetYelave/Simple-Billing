package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.controllers.AuthController;
import com.billing.simple.billsoft.controllers.FeatureLockController;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/**
 * Executes operator-authorized remote credential resets automatically and
 * atomically in RupeeCRM without requiring customer approval or code entry.
 */
@Service
public class RemoteRecoveryExecutionService {

    private static final Logger log = LoggerFactory.getLogger(RemoteRecoveryExecutionService.class);
    public static final String KEY_APP_PASSWORD_RESET_REQUIRED = "app_password_reset_required";

    private final AppConfigRepository appConfigRepo;
    private final RemoteRecoveryVerifierService verifierService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired(required = false)
    private ObjectProvider<AuthController> authControllerProvider;

    @Autowired(required = false)
    private ObjectProvider<FeatureLockController> featureLockControllerProvider;

    private volatile Path consumedMarkerPathOverride;

    public void setConsumedMarkerPathForTest(Path path) {
        this.consumedMarkerPathOverride = path;
    }

    public RemoteRecoveryExecutionService(AppConfigRepository appConfigRepo,
                                          RemoteRecoveryVerifierService verifierService) {
        this.appConfigRepo = appConfigRepo;
        this.verifierService = verifierService;
    }

    public static String computeSignatureAckProof(String signature) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest((signature != null ? signature : "").getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public boolean executeAutomaticReset(Map<String, Object> env,
                                         String localLicenseId,
                                         String localMachineId,
                                         RemoteRecoverySyncService syncService) {
        if (env == null) return false;
        String requestId = Objects.toString(env.get("requestId"), "").trim();
        String licenseId = Objects.toString(env.get("licenseId"), "").trim();
        String machineId = Objects.toString(env.get("machineId"), "").trim();
        String scope = Objects.toString(env.get("scope"), "").trim();
        String issuedAt = Objects.toString(env.get("issuedAt"), "").trim();
        String expiresAt = Objects.toString(env.get("expiresAt"), "").trim();
        String codeVerifier = Objects.toString(env.get("codeVerifier"), "").trim();
        String keyId = Objects.toString(env.get("keyId"), RemoteRecoveryVerifierService.DEFAULT_KEY_ID).trim();
        String signature = Objects.toString(env.get("signature"), "").trim();

        Instant now = Instant.now();
        if (!verifierService.verifySignatureAndState(
                requestId, licenseId, machineId, scope, issuedAt, expiresAt, codeVerifier, keyId, signature,
                localLicenseId, localMachineId, now)) {
            return false;
        }
        if (!List.of("APP_PASSWORD", "FEATURE_PIN", "BOTH").contains(scope)) {
            return false;
        }

        String ackProof = computeSignatureAckProof(signature);
        if (syncService != null) {
            syncService.sendReceiptAcknowledgementAsync(requestId, licenseId, machineId, ackProof);
        }

        // 1. Reset Application Password if authorized by scope
        if ("APP_PASSWORD".equals(scope) || "BOTH".equals(scope)) {
            appConfigRepo.deleteById("global_password");
            appConfigRepo.save(new AppConfig(KEY_APP_PASSWORD_RESET_REQUIRED, "true"));
            appConfigRepo.save(new AppConfig("auth_enabled", "true"));
            AuthController authController = authControllerProvider != null ? authControllerProvider.getIfAvailable() : null;
            if (authController != null) {
                authController.invalidateAllSessions();
            } else {
                appConfigRepo.findAll().stream()
                        .filter(c -> c.getConfigKey() != null && c.getConfigKey().startsWith("session_"))
                        .forEach(appConfigRepo::delete);
            }
        }

        // 2. Reset shared Feature PIN if authorized by scope (preserving features, HR, employee permissions)
        if ("FEATURE_PIN".equals(scope) || "BOTH".equals(scope)) {
            appConfigRepo.deleteById(FeatureLockController.KEY_PIN_HASH);
            appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "FEATURE_PIN_REQUIRED"));
            FeatureLockController featureLockController = featureLockControllerProvider != null ? featureLockControllerProvider.getIfAvailable() : null;
            if (featureLockController != null) {
                featureLockController.invalidateAllFeatureSessions();
            } else {
                appConfigRepo.findAll().stream()
                        .filter(c -> c.getConfigKey() != null && c.getConfigKey().startsWith(FeatureLockController.SESSION_PREFIX))
                        .forEach(appConfigRepo::delete);
            }
        }

        // 3. Persist durable consumed marker file + H2 consumed state BEFORE queueing completion confirmation
        try {
            Path marker = consumedMarkerPathOverride != null
                    ? consumedMarkerPathOverride
                    : Paths.get(System.getProperty("user.home"), ".rupeecrm", "consumed-recovery.json");
            Path dir = marker.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path bak = marker.resolveSibling(marker.getFileName().toString() + ".bak");
            if (Files.exists(marker)) {
                Files.copy(marker, bak, StandardCopyOption.REPLACE_EXISTING);
            }
            Map<String, Object> root = Files.exists(marker)
                    ? objectMapper.readValue(marker.toFile(), Map.class)
                    : new LinkedHashMap<>();
            Map<String, Object> consumed = root.get("consumed") instanceof Map
                    ? (Map<String, Object>) root.get("consumed")
                    : new LinkedHashMap<>();
            String completedAt = Instant.now().toString();
            consumed.put(requestId, Map.of(
                    "requestId", requestId,
                    "licenseId", licenseId,
                    "machineId", machineId,
                    "scope", scope,
                    "completionStatus", "CREDENTIAL_REPLACED",
                    "completedAt", completedAt,
                    "ackProof", ackProof));
            root.put("consumed", consumed);

            Path tmp = dir.resolve("consumed-recovery.json.tmp." + System.currentTimeMillis());
            Files.writeString(tmp, objectMapper.writeValueAsString(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception e) {
                Files.move(tmp, marker, StandardCopyOption.REPLACE_EXISTING);
            }
            appConfigRepo.save(new AppConfig("consumed_recovery_ids", objectMapper.writeValueAsString(consumed.keySet())));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to durably persist recovery consumption marker", e);
        }

        verifierService.markConsumed(requestId, Instant.now());

        // 4. Queue completion confirmation to SMT
        try {
            List<Map<String, Object>> ackQueue = new ArrayList<>();
            String existingAcksRaw = appConfigRepo.findById(RemoteRecoverySyncService.KEY_PENDING_ACKS)
                    .map(AppConfig::getConfigValue).orElse(null);
            if (existingAcksRaw != null && !existingAcksRaw.isBlank()) {
                try {
                    ackQueue.addAll(objectMapper.readValue(existingAcksRaw, List.class));
                } catch (Exception ignored) {}
            }
            boolean alreadyQueued = ackQueue.stream().anyMatch(a -> requestId.equals(String.valueOf(a.get("requestId"))));
            if (!alreadyQueued) {
                ackQueue.add(Map.of(
                        "requestId", requestId,
                        "licenseId", licenseId,
                        "machineId", machineId,
                        "ackProof", ackProof,
                        "completionStatus", "CREDENTIAL_REPLACED",
                        "completedAt", Instant.now().toString()));
            }
            appConfigRepo.save(new AppConfig(RemoteRecoverySyncService.KEY_PENDING_ACKS, objectMapper.writeValueAsString(ackQueue)));
            appConfigRepo.deleteById("recovery_pending_scope");
            appConfigRepo.deleteById("recovery_pending_context");
            appConfigRepo.deleteById(RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE);
        } catch (Exception e) {
            log.warn("Failed to queue completion ack for {}: {}", requestId, e.getMessage());
        }

        log.info("Automatically executed remote credential reset scope={} requestId={}", scope, requestId);
        return true;
    }
}
