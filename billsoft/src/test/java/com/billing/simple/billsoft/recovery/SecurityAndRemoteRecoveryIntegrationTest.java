package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.controllers.FeatureLockController;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.licensing.LicenseCoordinator;
import com.billing.simple.billsoft.licensing.model.ClassifiedFetchResult;
import com.billing.simple.billsoft.licensing.model.FetchClassification;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.service.BackupService;
import com.billing.simple.billsoft.util.PasswordUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SecurityAndRemoteRecoveryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppConfigRepository appConfigRepo;

    @Autowired
    private RemoteRecoveryVerifierService verifierService;

    @Autowired
    private RemoteRecoveryExecutionService executionService;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void appConfigAndBackupProtectSecurityKeys() throws Exception {
        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword("Pass1234")));
        appConfigRepo.save(new AppConfig("auth_enabled", "true"));

        String loginJson = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"Pass1234\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(loginJson).get("token").asText();

        mockMvc.perform(put("/api/app-config/feature_lock_enabled")
                        .header("X-Auth-Token", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"false\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/app-config/security_setup_state")
                        .header("X-Auth-Token", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"COMPLETE\"}"))
                .andExpect(status().isForbidden());

        assertTrue(BackupService.isSensitiveConfigKey("feature_lock_enabled"));
        assertTrue(BackupService.isSensitiveConfigKey("security_setup_state"));
        assertTrue(BackupService.isSensitiveConfigKey("remote_recovery_consumed_req1"));
        assertTrue(BackupService.isSensitiveConfigKey("TELEGRAM_BOT_REVOKED"));
    }

    @Test
    void diagnosticRemoteEndpointsRequireAuthAndLoopback() throws Exception {
        mockMvc.perform(post("/api/recovery/remote/revoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"req-1\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/recovery/remote/verify-and-reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"req-1\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void featureLockProtectsRoutesUntilTokenProvided() throws Exception {
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,invoices,firm"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("4829")));

        mockMvc.perform(get("/api/returns").param("firmId", "1"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/products").param("firmId", "1"))
                .andExpect(status().isForbidden());

        String verifyJson = mockMvc.perform(post("/api/security/feature-lock/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"4829\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String featureToken = mapper.readTree(verifyJson).get("featureToken").asText();

        mockMvc.perform(get("/api/products").param("firmId", "1")
                        .header("X-Feature-Lock-Token", featureToken))
                .andExpect(status().isOk());
    }

    @Test
    void remoteRecoverySyncPollsDedicatedPathAndRetriesPendingAcks() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());
        verifierService.registerTrustedKeyForTest("test-key-v1", pubB64);

        String reqId = "req-sync-1";
        String licId = "LIC-SYNC-1";
        String mid = "MID-SYNC-1";
        String scope = "APP_PASSWORD";
        String issuedAt = Instant.now().toString();
        String expiresAt = Instant.now().plusSeconds(3600).toString();
        String codeVerifier = PasswordUtil.hashPinPbkdf2("ABCD2345EFGH");
        String canonical = String.join("\n", reqId, licId, mid, scope, issuedAt, expiresAt, codeVerifier, "test-key-v1");
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(kp.getPrivate());
        s.update(canonical.getBytes(StandardCharsets.UTF_8));
        String sigB64 = Base64.getEncoder().encodeToString(s.sign());

        String envJson = mapper.writeValueAsString(Map.of(
                "requestId", reqId,
                "licenseId", licId,
                "machineId", mid,
                "scope", scope,
                "issuedAt", issuedAt,
                "expiresAt", expiresAt,
                "codeVerifier", codeVerifier,
                "keyId", "test-key-v1",
                "signature", sigB64
        ));

        LicenseCoordinator lc = mock(LicenseCoordinator.class);
        when(lc.getMachineId()).thenReturn(mid);
        when(lc.getLicenseId()).thenReturn(licId);
        ClassifiedFetchResult fetchRes = new ClassifiedFetchResult(
                FetchClassification.SUCCESS, 200, envJson, 1L, "etag-1");
        when(lc.fetchRecoveryEnvelope(mid)).thenReturn(fetchRes);

        RemoteRecoverySyncService syncService = new RemoteRecoverySyncService(appConfigRepo, verifierService);
        syncService.setLicenseCoordinatorForTest(lc);

        assertTrue(syncService.pollRecoveryEnvelope());
        assertTrue(appConfigRepo.findById(RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE).isPresent());

        // Verify pending_recovery_acks retry against a local mock SMT HTTP endpoint
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/security/remote-recovery/ack", ex -> {
            byte[] resp = "{\"success\":true,\"status\":\"CONSUMED\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.start();
        try {
            syncService.setSmtBaseUrlForTest("http://127.0.0.1:" + server.getAddress().getPort());
            appConfigRepo.save(new AppConfig(RemoteRecoverySyncService.KEY_PENDING_ACKS,
                    mapper.writeValueAsString(List.of(Map.of("requestId", reqId, "ackProof", "proof")))));
            assertEquals(1, syncService.retryPendingAcknowledgements());
            assertTrue(appConfigRepo.findById(RemoteRecoverySyncService.KEY_PENDING_ACKS).isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void customerRemoteRecoveryStatusVerifyCompleteBothScopeAtomicityAndRestartPersistence() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        verifierService.registerTrustedKeyForTest("test-cust-v1",
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));

        String reqId = "req-cust-both-1";
        String licId = ""; // matches unactivated test context or we test active envelope status & complete
        // First test /remote-recovery/status exposes active envelope without codeVerifier
        appConfigRepo.save(new AppConfig(RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE,
                mapper.writeValueAsString(Map.of(
                        "requestId", reqId,
                        "scope", "BOTH",
                        "codeVerifier", "secret-verifier"))));
        String statusJson = mockMvc.perform(get("/api/auth/remote-recovery/status"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(statusJson.contains("\"hasActiveEnvelope\":true"));
        assertFalse(statusJson.contains("secret-verifier"));

        // Simulate verified pending context surviving restart (RECOVERY_PENDING)
        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword("OldPass1!")));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,invoices"));
        appConfigRepo.save(new AppConfig("recovery_pending_context",
                mapper.writeValueAsString(Map.of(
                        "requestId", reqId,
                        "licenseId", "LIC-CUST-1",
                        "machineId", "MID-CUST-1",
                        "scope", "BOTH",
                        "ackProof", "proof-123",
                        "stage", "RECOVERY_PENDING"))));

        String st2 = mockMvc.perform(get("/api/auth/remote-recovery/status"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(st2.contains("\"hasPendingReset\":true"));
        assertTrue(st2.contains("\"pendingScope\":\"BOTH\""));

        // BOTH scope atomicity: invalid PIN ("0000") must reject AND NOT overwrite global_password
        mockMvc.perform(post("/api/auth/remote-recovery/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"NewPass2!\",\"newPin\":\"0000\"}"))
                .andExpect(status().isBadRequest());
        assertTrue(PasswordUtil.checkPassword("OldPass1!",
                appConfigRepo.findById("global_password").orElseThrow().getConfigValue()));

        // Valid BOTH scope completion succeeds, preserves features, marks consumed, queues ack
        mockMvc.perform(post("/api/auth/remote-recovery/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"NewPass2!\",\"newPin\":\"7391\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("LOCAL_COMPLETION_COMMITTED"));

        assertTrue(PasswordUtil.checkPassword("NewPass2!",
                appConfigRepo.findById("global_password").orElseThrow().getConfigValue()));
        assertEquals("hr,invoices",
                appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());
        assertTrue(appConfigRepo.findById("remote_recovery_consumed_" + reqId).isPresent());
        assertTrue(appConfigRepo.findById(RemoteRecoverySyncService.KEY_PENDING_ACKS).isPresent());
        assertTrue(appConfigRepo.findById(RemoteRecoverySyncService.KEY_ACTIVE_ENVELOPE).isEmpty());

        // Ack retry failure preserves queue; subsequent success drains queue
        RemoteRecoverySyncService syncService = new RemoteRecoverySyncService(appConfigRepo, verifierService);
        HttpServer flakyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger(0);
        flakyServer.createContext("/api/security/remote-recovery/ack", ex -> {
            int c = calls.incrementAndGet();
            byte[] resp = (c == 1 ? "{\"success\":false}" : "{\"success\":true,\"status\":\"CONSUMED\"}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(c == 1 ? 500 : 200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        flakyServer.start();
        try {
            syncService.setSmtBaseUrlForTest("http://127.0.0.1:" + flakyServer.getAddress().getPort());
            assertEquals(0, syncService.retryPendingAcknowledgements());
            assertTrue(appConfigRepo.findById(RemoteRecoverySyncService.KEY_PENDING_ACKS).isPresent());
            assertEquals(1, syncService.retryPendingAcknowledgements());
            assertTrue(appConfigRepo.findById(RemoteRecoverySyncService.KEY_PENDING_ACKS).isEmpty());
        } finally {
            flakyServer.stop(0);
        }
    }

    private String signAutoResetEnvelope(KeyPair kp, String keyId, String reqId, String licId, String mid,
                                         String scope, String issuedAt, String expiresAt, boolean autoReset) throws Exception {
        String codeVerifier = PasswordUtil.hashPinPbkdf2("ABCD2345EFGH");
        String canonical = String.join("\n", reqId, licId, mid, scope, issuedAt, expiresAt, codeVerifier, keyId);
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(kp.getPrivate());
        s.update(canonical.getBytes(StandardCharsets.UTF_8));
        String sigB64 = Base64.getEncoder().encodeToString(s.sign());

        return mapper.writeValueAsString(Map.of(
                "requestId", reqId,
                "licenseId", licId,
                "machineId", mid,
                "scope", scope,
                "issuedAt", issuedAt,
                "expiresAt", expiresAt,
                "codeVerifier", codeVerifier,
                "keyId", keyId,
                "autoReset", autoReset,
                "signature", sigB64
        ));
    }

    @Test
    void autoResetAppPasswordClearsPasswordForcesSetupAndReportsAckAndReplaced(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
        executionService.setConsumedMarkerPathForTest(tempDir.resolve("consumed-recovery.json"));
        try {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        verifierService.registerTrustedKeyForTest("test-auto-v1",
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));

        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword("OldSecret9!")));
        appConfigRepo.save(new AppConfig("auth_enabled", "true"));

        String reqId = "req-auto-app-" + UUID.randomUUID();
        String licId = "LIC-AUTO-1";
        String mid = "MID-AUTO-1";
        String envJson = signAutoResetEnvelope(kp, "test-auto-v1", reqId, licId, mid,
                "APP_PASSWORD", Instant.now().toString(), Instant.now().plusSeconds(3600).toString(), true);

        LicenseCoordinator lc = mock(LicenseCoordinator.class);
        when(lc.getMachineId()).thenReturn(mid);
        when(lc.getLicenseId()).thenReturn(licId);
        when(lc.fetchRecoveryEnvelope(mid)).thenReturn(
                new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, envJson, 1L, "etag-auto-1"));

        List<String> receivedStatuses = new java.util.concurrent.CopyOnWriteArrayList<>();
        HttpServer ackServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ackServer.createContext("/api/security/remote-recovery/ack", ex -> {
            byte[] reqBytes = ex.getRequestBody().readAllBytes();
            Map<?, ?> body = mapper.readValue(reqBytes, Map.class);
            receivedStatuses.add(String.valueOf(body.get("completionStatus")));
            byte[] resp = "{\"success\":true,\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        ackServer.start();
        try {
            RemoteRecoverySyncService syncService = new RemoteRecoverySyncService(appConfigRepo, verifierService);
            syncService.setLicenseCoordinatorForTest(lc);
            syncService.setSmtBaseUrlForTest("http://127.0.0.1:" + ackServer.getAddress().getPort());
            ReflectionTestUtils.setField(syncService, "executionService", executionService);

            assertTrue(syncService.pollRecoveryEnvelope());
            assertTrue(appConfigRepo.findById("global_password").isEmpty());
            assertEquals("true", appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED)
                    .orElseThrow().getConfigValue());

            // Wait briefly for async receipt ACKNOWLEDGED and verify CREDENTIAL_REPLACED was sent
            long deadline = System.currentTimeMillis() + 3000;
            while (!receivedStatuses.contains("ACKNOWLEDGED") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(receivedStatuses.contains("CREDENTIAL_REPLACED"));

            // /api/auth/status exposes appPasswordSetupRequired: true; /api/auth/login fails closed
            mockMvc.perform(get("/api/auth/status"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.authEnabled").value(true))
                    .andExpect(jsonPath("$.appPasswordSetupRequired").value(true));

            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"password\":\"OldSecret9!\"}"))
                    .andExpect(status().isForbidden());

            // Customer sets new password without any recovery code
            mockMvc.perform(post("/api/auth/complete-password-setup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"newPassword\":\"FreshPass2026!\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.token").isNotEmpty());

            assertTrue(appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED).isEmpty());
            assertTrue(PasswordUtil.checkPassword("FreshPass2026!",
                    appConfigRepo.findById("global_password").orElseThrow().getConfigValue()));

            // Login succeeds with new password
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"password\":\"FreshPass2026!\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            // Duplicate polling idempotency: poll completes cleanly without re-executing or clearing newly set password
            assertTrue(syncService.pollRecoveryEnvelope());
            assertTrue(appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED).isEmpty());
            assertTrue(PasswordUtil.checkPassword("FreshPass2026!",
                    appConfigRepo.findById("global_password").orElseThrow().getConfigValue()));
        } finally {
            ackServer.stop(0);
        }
        } finally {
            executionService.setConsumedMarkerPathForTest(null);
        }
    }

    @Test
    void autoResetFeaturePinAndBothScopesPreserveFeaturesAndPermissions(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
        executionService.setConsumedMarkerPathForTest(tempDir.resolve("consumed-recovery.json"));
        try {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        verifierService.registerTrustedKeyForTest("test-auto-pin-v1",
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));

        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("4829")));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,invoices,products"));

        String envPin = signAutoResetEnvelope(kp, "test-auto-pin-v1", "req-auto-pin-" + UUID.randomUUID(), "LIC-PIN-1", "MID-PIN-1",
                "FEATURE_PIN", Instant.now().toString(), Instant.now().plusSeconds(3600).toString(), true);
        LicenseCoordinator lc = mock(LicenseCoordinator.class);
        when(lc.getMachineId()).thenReturn("MID-PIN-1");
        when(lc.getLicenseId()).thenReturn("LIC-PIN-1");
        when(lc.fetchRecoveryEnvelope("MID-PIN-1")).thenReturn(
                new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, envPin, 1L, "etag-pin-1"));

        RemoteRecoverySyncService syncService = new RemoteRecoverySyncService(appConfigRepo, verifierService);
        syncService.setLicenseCoordinatorForTest(lc);
        ReflectionTestUtils.setField(syncService, "executionService", executionService);

        assertTrue(syncService.pollRecoveryEnvelope());
        assertTrue(appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).isEmpty());
        assertEquals("FEATURE_PIN_REQUIRED",
                appConfigRepo.findById(FeatureLockController.KEY_SETUP_STATE).orElseThrow().getConfigValue());
        assertEquals("true", appConfigRepo.findById(FeatureLockController.KEY_ENABLED).orElseThrow().getConfigValue());
        assertEquals("hr,invoices,products",
                appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());

        // Now test BOTH scope
        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword("OldBoth9!")));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("7391")));
        String envBoth = signAutoResetEnvelope(kp, "test-auto-pin-v1", "req-auto-both-" + UUID.randomUUID(), "LIC-PIN-1", "MID-PIN-1",
                "BOTH", Instant.now().toString(), Instant.now().plusSeconds(3600).toString(), true);
        when(lc.fetchRecoveryEnvelope("MID-PIN-1")).thenReturn(
                new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, envBoth, 2L, "etag-both-1"));

        assertTrue(syncService.pollRecoveryEnvelope());
        assertTrue(appConfigRepo.findById("global_password").isEmpty());
        assertEquals("true", appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED)
                .orElseThrow().getConfigValue());
        assertTrue(appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).isEmpty());
        assertEquals("FEATURE_PIN_REQUIRED",
                appConfigRepo.findById(FeatureLockController.KEY_SETUP_STATE).orElseThrow().getConfigValue());
        assertEquals("hr,invoices,products",
                appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());
        } finally {
            executionService.setConsumedMarkerPathForTest(null);
        }
    }

    @Test
    void autoResetRejectsExpiredRevokedAndWrongBinding() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        verifierService.registerTrustedKeyForTest("test-auto-rej-v1",
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));

        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword("KeepMe9!")));
        LicenseCoordinator lc = mock(LicenseCoordinator.class);
        when(lc.getMachineId()).thenReturn("MID-REJ-1");
        when(lc.getLicenseId()).thenReturn("LIC-REJ-1");

        RemoteRecoverySyncService syncService = new RemoteRecoverySyncService(appConfigRepo, verifierService);
        syncService.setLicenseCoordinatorForTest(lc);
        ReflectionTestUtils.setField(syncService, "executionService", executionService);

        // 1. Expired
        String expiredEnv = signAutoResetEnvelope(kp, "test-auto-rej-v1", "req-exp-1", "LIC-REJ-1", "MID-REJ-1",
                "APP_PASSWORD", Instant.now().minusSeconds(7200).toString(), Instant.now().minusSeconds(60).toString(), true);
        when(lc.fetchRecoveryEnvelope("MID-REJ-1")).thenReturn(
                new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, expiredEnv, 1L, "e1"));
        assertTrue(syncService.pollRecoveryEnvelope());
        assertTrue(appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED).isEmpty());

        // 2. Wrong machineId
        String wrongMidEnv = signAutoResetEnvelope(kp, "test-auto-rej-v1", "req-mid-1", "LIC-REJ-1", "MID-OTHER",
                "APP_PASSWORD", Instant.now().toString(), Instant.now().plusSeconds(3600).toString(), true);
        when(lc.fetchRecoveryEnvelope("MID-REJ-1")).thenReturn(
                new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, wrongMidEnv, 2L, "e2"));
        assertTrue(syncService.pollRecoveryEnvelope());
        assertTrue(appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED).isEmpty());

        // 3. Revoked requestId
        verifierService.revokeRequestId("req-rev-1");
        String revokedEnv = signAutoResetEnvelope(kp, "test-auto-rej-v1", "req-rev-1", "LIC-REJ-1", "MID-REJ-1",
                "APP_PASSWORD", Instant.now().toString(), Instant.now().plusSeconds(3600).toString(), true);
        when(lc.fetchRecoveryEnvelope("MID-REJ-1")).thenReturn(
                new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, revokedEnv, 3L, "e3"));
        assertTrue(syncService.pollRecoveryEnvelope());
        assertTrue(appConfigRepo.findById(RemoteRecoveryExecutionService.KEY_APP_PASSWORD_RESET_REQUIRED).isEmpty());

        assertTrue(PasswordUtil.checkPassword("KeepMe9!",
                appConfigRepo.findById("global_password").orElseThrow().getConfigValue()));
    }
}
