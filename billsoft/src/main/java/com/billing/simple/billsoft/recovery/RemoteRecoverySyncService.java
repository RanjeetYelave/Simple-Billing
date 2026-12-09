package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.licensing.model.ClassifiedFetchResult;
import com.billing.simple.billsoft.licensing.model.FetchClassification;
import com.billing.simple.billsoft.licensing.LicenseCoordinator;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Coordinates RupeeCRM polling of recovery/{machineId}.json from license-registry
 * and reliable retry of pending_recovery_acks to SMT /api/security/remote-recovery/ack.
 */
@Service
public class RemoteRecoverySyncService {

    private static final Logger log = LoggerFactory.getLogger(RemoteRecoverySyncService.class);
    public static final String KEY_ACTIVE_ENVELOPE = "recovery_active_envelope";
    public static final String KEY_PENDING_ACKS = "pending_recovery_acks";

    private final AppConfigRepository appConfigRepo;
    private final RemoteRecoveryVerifierService verifierService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Autowired(required = false)
    private LicenseCoordinator licenseCoordinator;

    @Autowired(required = false)
    private RemoteRecoveryExecutionService executionService;

    @Value("${smt.server.base-url:http://127.0.0.1:28090}")
    private String smtBaseUrl;

    public RemoteRecoverySyncService(AppConfigRepository appConfigRepo,
                                     RemoteRecoveryVerifierService verifierService) {
        this.appConfigRepo = appConfigRepo;
        this.verifierService = verifierService;
    }

    public void setSmtBaseUrlForTest(String url) {
        this.smtBaseUrl = url;
    }

    public void setLicenseCoordinatorForTest(LicenseCoordinator lc) {
        this.licenseCoordinator = lc;
    }

    /**
     * Polls recovery/{machineId}.json and validates/persists active recovery envelope
     * or applies REVOKED/SUPERSEDED status without consuming the authorization.
     */
    @SuppressWarnings("unchecked")
    public boolean pollRecoveryEnvelope() {
        if (licenseCoordinator == null) {
            return false;
        }
        String machineId = licenseCoordinator.getMachineId();
        String localLicenseId = licenseCoordinator.getLicenseId();
        if (machineId == null || machineId.isBlank() || localLicenseId == null || localLicenseId.isBlank()) {
            return false;
        }
        ClassifiedFetchResult res = licenseCoordinator.fetchRecoveryEnvelope(machineId);
        if (res == null || res.isTerminalNetworkFailure()) {
            return false;
        }
        if (res.getHttpStatusCode() == 404 || res.getClassification() == FetchClassification.RESOURCE_NOT_FOUND) {
            return true;
        }
        if (!res.isSuccess() || res.getBody() == null || res.getBody().isBlank()) {
            return false;
        }

        try {
            Map<String, Object> env = objectMapper.readValue(res.getBody(), Map.class);
            String requestId = Objects.toString(env.get("requestId"), "").trim();
            String status = Objects.toString(env.get("status"), "").trim();
            if ("REVOKED".equalsIgnoreCase(status)) {
                if (!requestId.isEmpty()) {
                    verifierService.revokeRequestId(requestId);
                }
                clearActiveEnvelopeIfMatches(requestId);
                return true;
            }
            if ("SUPERSEDED".equalsIgnoreCase(status)) {
                clearActiveEnvelopeIfMatches(requestId);
                return true;
            }

            boolean valid = verifierService.verifySignatureAndState(
                    requestId,
                    Objects.toString(env.get("licenseId"), ""),
                    Objects.toString(env.get("machineId"), ""),
                    Objects.toString(env.get("scope"), ""),
                    Objects.toString(env.get("issuedAt"), ""),
                    Objects.toString(env.get("expiresAt"), ""),
                    Objects.toString(env.get("codeVerifier"), ""),
                    Objects.toString(env.get("keyId"), RemoteRecoveryVerifierService.DEFAULT_KEY_ID),
                    Objects.toString(env.get("signature"), ""),
                    localLicenseId,
                    machineId,
                    Instant.now());
            if (valid) {
                if (executionService != null && Boolean.TRUE.equals(env.get("autoReset"))) {
                    boolean executed = executionService.executeAutomaticReset(env, localLicenseId, machineId, this);
                    if (executed) {
                        retryPendingAcknowledgements();
                    }
                } else {
                    appConfigRepo.save(new AppConfig(KEY_ACTIVE_ENVELOPE, res.getBody()));
                }
            } else {
                log.warn("Rejected recovery envelope {} for {} (envLicenseId={}, localLicenseId={})",
                        requestId, machineId, env.get("licenseId"), localLicenseId);
            }
            return true;
        } catch (Exception e) {
            log.warn("Failed to parse recovery envelope for {}: {}", machineId, e.getMessage());
            return false;
        }
    }

    /**
     * Retries queued acknowledgements in pending_recovery_acks against SMT /api/security/remote-recovery/ack.
     */
    @SuppressWarnings("unchecked")
    public int retryPendingAcknowledgements() {
        String raw = appConfigRepo.findById(KEY_PENDING_ACKS).map(AppConfig::getConfigValue).orElse(null);
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            List<Map<String, Object>> queue = objectMapper.readValue(raw, List.class);
            if (queue == null || queue.isEmpty()) {
                return 0;
            }
            String base = appConfigRepo.findById("smt_server_base_url")
                    .map(AppConfig::getConfigValue)
                    .filter(s -> s != null && !s.isBlank())
                    .orElse(smtBaseUrl);
            if (!isSafeAckEndpoint(base)) {
                log.warn("Refusing to send recovery acknowledgement over non-HTTPS non-loopback URL: {}", base);
                return 0;
            }

            List<Map<String, Object>> remaining = new ArrayList<>();
            int delivered = 0;
            for (Map<String, Object> item : queue) {
                if (sendAck(base, item)) {
                    delivered++;
                } else {
                    remaining.add(item);
                }
            }
            if (remaining.isEmpty()) {
                appConfigRepo.deleteById(KEY_PENDING_ACKS);
            } else {
                appConfigRepo.save(new AppConfig(KEY_PENDING_ACKS, objectMapper.writeValueAsString(remaining)));
            }
            return delivered;
        } catch (Exception e) {
            log.warn("Failed to process pending_recovery_acks: {}", e.getMessage());
            return 0;
        }
    }

    public void sendReceiptAcknowledgementAsync(String requestId, String licenseId, String machineId, String ackProof) {
        if (requestId == null || ackProof == null) return;
        String base = appConfigRepo.findById("smt_server_base_url")
                .map(AppConfig::getConfigValue)
                .filter(s -> s != null && !s.isBlank())
                .orElse(smtBaseUrl);
        if (!isSafeAckEndpoint(base)) return;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            sendAck(base, Map.of(
                    "requestId", requestId,
                    "licenseId", licenseId,
                    "machineId", machineId,
                    "ackProof", ackProof,
                    "completionStatus", "ACKNOWLEDGED",
                    "completedAt", Instant.now().toString()));
        });
    }

    private boolean sendAck(String baseUrl, Map<String, Object> item) {
        try {
            String url = baseUrl.replaceAll("/+$", "") + "/api/security/remote-recovery/ack";
            String body = objectMapper.writeValueAsString(item);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            int code = resp.statusCode();
            return code == 200 || code == 404 || code == 410;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isSafeAckEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return false;
        try {
            URI uri = URI.create(baseUrl.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if ("https".equalsIgnoreCase(scheme)) return true;
            return "http".equalsIgnoreCase(scheme)
                    && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host));
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private void clearActiveEnvelopeIfMatches(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            appConfigRepo.deleteById(KEY_ACTIVE_ENVELOPE);
            return;
        }
        appConfigRepo.findById(KEY_ACTIVE_ENVELOPE).ifPresent(cfg -> {
            try {
                Map<String, Object> existing = objectMapper.readValue(cfg.getConfigValue(), Map.class);
                if (requestId.equals(Objects.toString(existing.get("requestId"), ""))) {
                    appConfigRepo.deleteById(KEY_ACTIVE_ENVELOPE);
                }
            } catch (Exception e) {
                appConfigRepo.deleteById(KEY_ACTIVE_ENVELOPE);
            }
        });
    }
}
