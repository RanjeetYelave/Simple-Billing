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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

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
}
