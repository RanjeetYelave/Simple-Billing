package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verifies cryptographically signed Ed25519 remote recovery authorizations
 * issued by SMT.
 * Contains ONLY trusted public verification keys (never private signing
 * material).
 * Persists consumed requestIds and revoked keyIds in AppConfigRepository when
 * available.
 */
@Service
public class RemoteRecoveryVerifierService {

    public static final String DEFAULT_KEY_ID = "recovery-ed25519-v2";
    private static final String DEFAULT_PUBLIC_KEY_X509_B64 = "MCowBQYDK2VwAyEAwxRCA2kD96WueP1iNvS3v+fzH2YFGgCA45fdUtfPo6E=";
    private static final String LEGACY_KEY_ID_V1 = "recovery-ed25519-v1";
    private static final String LEGACY_PUBLIC_KEY_V1_X509_B64 = "MCowBQYDK2VwAyEAGHVqWIMJehImh6lNtzKuzPHL1iqxjMiahnuy98n04XU=";
    private static final String CONSUMED_PREFIX = "remote_recovery_consumed_";
    private static final String REVOKED_KID_PREFIX = "remote_recovery_revoked_kid_";
    private static final String REVOKED_REQ_PREFIX = "remote_recovery_revoked_req_";

    private final Map<String, String> trustedKeys = new ConcurrentHashMap<>(Map.of(
            DEFAULT_KEY_ID, DEFAULT_PUBLIC_KEY_X509_B64,
            LEGACY_KEY_ID_V1, LEGACY_PUBLIC_KEY_V1_X509_B64));
    private final Set<String> revokedKeyIdsFallback = ConcurrentHashMap.newKeySet();
    private final Set<String> revokedRequestIdsFallback = ConcurrentHashMap.newKeySet();
    private final Set<String> consumedRequestIdsFallback = ConcurrentHashMap.newKeySet();

    @Autowired(required = false)
    private AppConfigRepository appConfigRepository;

    @jakarta.annotation.PostConstruct
    @SuppressWarnings("unchecked")
    public void reconcileConsumedMarkers() {
        if (appConfigRepository == null) return;
        try {
            java.nio.file.Path marker = java.nio.file.Paths.get(System.getProperty("user.home"), ".rupeecrm", "consumed-recovery.json");
            if (!java.nio.file.Files.exists(marker)) return;
            com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
            Map<String, Object> root = om.readValue(marker.toFile(), Map.class);
            if (root != null && root.get("consumed") instanceof Map<?, ?> consumed) {
                for (Object key : consumed.keySet()) {
                    if (key != null && !key.toString().isBlank()) {
                        markConsumed(key.toString().trim(), Instant.now());
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public RemoteRecoveryVerifierService() {
    }

    public RemoteRecoveryVerifierService(AppConfigRepository appConfigRepository) {
        this.appConfigRepository = appConfigRepository;
    }

    public void registerTrustedKeyForTest(String keyId, String publicKeyX509Base64) {
        trustedKeys.put(keyId, publicKeyX509Base64);
    }

    @Transactional
    public void revokeKeyId(String keyId) {
        if (keyId == null || keyId.isBlank())
            return;
        if (appConfigRepository != null) {
            appConfigRepository.save(new AppConfig(REVOKED_KID_PREFIX + keyId, Instant.now().toString()));
        } else {
            revokedKeyIdsFallback.add(keyId);
        }
    }

    @Transactional
    public void revokeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank())
            return;
        if (appConfigRepository != null) {
            appConfigRepository.save(new AppConfig(REVOKED_REQ_PREFIX + requestId, Instant.now().toString()));
        } else {
            revokedRequestIdsFallback.add(requestId);
        }
    }

    public boolean isKeyRevoked(String keyId) {
        if (keyId == null)
            return true;
        if (appConfigRepository != null) {
            return appConfigRepository.existsById(REVOKED_KID_PREFIX + keyId);
        }
        return revokedKeyIdsFallback.contains(keyId);
    }

    public boolean isRequestRevoked(String requestId) {
        if (requestId == null || requestId.isBlank())
            return true;
        if (appConfigRepository != null) {
            return appConfigRepository.existsById(REVOKED_REQ_PREFIX + requestId);
        }
        return revokedRequestIdsFallback.contains(requestId);
    }

    private boolean isRequestConsumed(String requestId) {
        if (appConfigRepository != null) {
            return appConfigRepository.existsById(CONSUMED_PREFIX + requestId);
        }
        return consumedRequestIdsFallback.contains(requestId);
    }

    public boolean verifySignatureAndState(
            String requestId,
            String licenseId,
            String machineId,
            String scope,
            String issuedAt,
            String expiresAt,
            String codeVerifier,
            String keyId,
            String signatureBase64,
            String localLicenseId,
            String localMachineId,
            Instant now) {
        if (requestId == null || requestId.isBlank()
                || !isEquivalentLicenseId(licenseId, localLicenseId)
                || machineId == null || !machineId.equals(localMachineId)
                || scope == null || !Set.of("APP_PASSWORD", "FEATURE_PIN", "BOTH").contains(scope)
                || keyId == null || isKeyRevoked(keyId)
                || !trustedKeys.containsKey(keyId)
                || signatureBase64 == null || signatureBase64.isBlank()
                || isRequestRevoked(requestId)
                || isRequestConsumed(requestId)) {
            return false;
        }
        try {
            Instant exp = Instant.parse(expiresAt);
            if (exp.isBefore(now)) {
                return false;
            }
            String canonical = String.join("\n", requestId, licenseId, machineId, scope, issuedAt, expiresAt,
                    codeVerifier, keyId);
            byte[] pubBytes = Base64.getDecoder().decode(trustedKeys.get(keyId));
            PublicKey pubKey = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(pubBytes));
            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(pubKey);
            sig.update(canonical.getBytes(StandardCharsets.UTF_8));
            return sig.verify(Base64.getDecoder().decode(signatureBase64.trim()));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isEquivalentLicenseId(String envelopeLicenseId, String localLicenseId) {
        if (envelopeLicenseId == null || localLicenseId == null) {
            return false;
        }
        String a = envelopeLicenseId.trim().toUpperCase(java.util.Locale.ROOT);
        String b = localLicenseId.trim().toUpperCase(java.util.Locale.ROOT);
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        String sa = a.startsWith("LIC-") ? a.substring(4) : a;
        String sb = b.startsWith("LIC-") ? b.substring(4) : b;
        return !sa.isEmpty() && sa.equals(sb);
    }

    @Transactional
    public synchronized boolean markConsumed(String requestId, Instant now) {
        if (requestId == null || requestId.isBlank() || isRequestConsumed(requestId)) {
            return false;
        }
        if (appConfigRepository != null) {
            appConfigRepository.saveAndFlush(new AppConfig(CONSUMED_PREFIX + requestId, now.toString()));
            return true;
        }
        return consumedRequestIdsFallback.add(requestId);
    }

    @Transactional
    public synchronized boolean verifyAndConsume(
            String requestId,
            String licenseId,
            String machineId,
            String scope,
            String issuedAt,
            String expiresAt,
            String codeVerifier,
            String keyId,
            String signatureBase64,
            String localLicenseId,
            String localMachineId,
            Instant now) {
        if (!verifySignatureAndState(requestId, licenseId, machineId, scope, issuedAt, expiresAt,
                codeVerifier, keyId, signatureBase64, localLicenseId, localMachineId, now)) {
            return false;
        }
        return markConsumed(requestId, now);
    }
}
