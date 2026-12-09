package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

class RemoteRecoveryVerifierServiceTest {

    private String sign(KeyPair kp, String canonical) throws Exception {
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(kp.getPrivate());
        sig.update(canonical.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(sig.sign());
    }

    @Test
    void verifiesBindingExpiryReplayAndRevocation() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        RemoteRecoveryVerifierService verifier = new RemoteRecoveryVerifierService();
        verifier.registerTrustedKeyForTest("test-kid", pubB64);

        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        String issued = now.toString();
        String expires = now.plus(2, ChronoUnit.HOURS).toString();
        String canonical = String.join("\n", "req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid");
        String sig = sign(kp, canonical);

        // Wrong MID rejected
        assertFalse(verifier.verifyAndConsume("req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid", sig, "LIC-1", "MID-WRONG", now));
        // Wrong Licence rejected
        assertFalse(verifier.verifyAndConsume("req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid", sig, "LIC-WRONG", "MID-1", now));
        // Expired rejected
        assertFalse(verifier.verifyAndConsume("req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid", sig, "LIC-1", "MID-1", now.plus(3, ChronoUnit.HOURS)));
        // Tampered signature rejected
        assertFalse(verifier.verifyAndConsume("req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid", "AAAA", "LIC-1", "MID-1", now));

        // Valid accepted once
        assertTrue(verifier.verifyAndConsume("req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid", sig, "LIC-1", "MID-1", now));
        // Replay rejected
        assertFalse(verifier.verifyAndConsume("req-1", "LIC-1", "MID-1", "BOTH", issued, expires, "pbkdf2:100000:s:h", "test-kid", sig, "LIC-1", "MID-1", now));

        // Revoked keyId rejected
        verifier.revokeKeyId("test-kid");
        String canonical2 = String.join("\n", "req-2", "LIC-1", "MID-1", "APP_PASSWORD", issued, expires, "pbkdf2:100000:s:h", "test-kid");
        assertFalse(verifier.verifyAndConsume("req-2", "LIC-1", "MID-1", "APP_PASSWORD", issued, expires, "pbkdf2:100000:s:h", "test-kid", sign(kp, canonical2), "LIC-1", "MID-1", now));
    }

    @Test
    void replayAndRevocationPersistAcrossSimulatedRestartAndConcurrentRequests() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        Map<String, AppConfig> db = new ConcurrentHashMap<>();
        AppConfigRepository repo = Mockito.mock(AppConfigRepository.class);
        when(repo.existsById(anyString())).thenAnswer(inv -> db.containsKey(inv.getArgument(0)));
        when(repo.save(any(AppConfig.class))).thenAnswer(inv -> {
            AppConfig c = inv.getArgument(0);
            db.put(c.getConfigKey(), c);
            return c;
        });
        when(repo.saveAndFlush(any(AppConfig.class))).thenAnswer(inv -> {
            AppConfig c = inv.getArgument(0);
            db.put(c.getConfigKey(), c);
            return c;
        });

        RemoteRecoveryVerifierService instance1 = new RemoteRecoveryVerifierService(repo);
        instance1.registerTrustedKeyForTest("kid-1", pubB64);

        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        String issued = now.toString();
        String expires = now.plus(2, ChronoUnit.HOURS).toString();
        String canonical = String.join("\n", "req-persist-1", "LIC-1", "MID-1", "FEATURE_PIN", issued, expires, "pbkdf2:100000:s:h", "kid-1");
        String sig = sign(kp, canonical);

        // Concurrent consumption: only 1 of 2 threads can succeed
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<Boolean> task = () -> instance1.verifyAndConsume(
                "req-persist-1", "LIC-1", "MID-1", "FEATURE_PIN", issued, expires, "pbkdf2:100000:s:h", "kid-1", sig, "LIC-1", "MID-1", now);
        Future<Boolean> f1 = pool.submit(task);
        Future<Boolean> f2 = pool.submit(task);
        int wins = (f1.get() ? 1 : 0) + (f2.get() ? 1 : 0);
        pool.shutdown();
        assertEquals(1, wins, "Exactly one concurrent request may consume a recovery authorization");

        // Simulated restart (fresh service instance backed by same repo)
        RemoteRecoveryVerifierService instance2 = new RemoteRecoveryVerifierService(repo);
        instance2.registerTrustedKeyForTest("kid-1", pubB64);
        assertFalse(instance2.verifyAndConsume(
                "req-persist-1", "LIC-1", "MID-1", "FEATURE_PIN", issued, expires, "pbkdf2:100000:s:h", "kid-1", sig, "LIC-1", "MID-1", now),
                "Consumed requestId must remain rejected after restart");

        // Revoked requestId persists across restart
        instance2.revokeRequestId("req-rev-1");
        RemoteRecoveryVerifierService instance3 = new RemoteRecoveryVerifierService(repo);
        instance3.registerTrustedKeyForTest("kid-1", pubB64);
        String canonicalRev = String.join("\n", "req-rev-1", "LIC-1", "MID-1", "APP_PASSWORD", issued, expires, "pbkdf2:100000:s:h", "kid-1");
        assertFalse(instance3.verifyAndConsume(
                "req-rev-1", "LIC-1", "MID-1", "APP_PASSWORD", issued, expires, "pbkdf2:100000:s:h", "kid-1", sign(kp, canonicalRev), "LIC-1", "MID-1", now),
                "Revoked requestId must remain rejected after restart");
    }

    @Test
    void acceptsNumericLicenseIdMatchingPrefixedLocalLicenseIdAndRejectsMismatch() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        RemoteRecoveryVerifierService svc = new RemoteRecoveryVerifierService();
        svc.registerTrustedKeyForTest("kid-1", pubB64);

        Instant now = Instant.parse("2026-12-09T06:00:00Z");
        String issued = now.toString();
        String expires = now.plus(24, ChronoUnit.HOURS).toString();
        String canonical = String.join("\n", "req-num-10", "10", "QKNG-VJEX-W2XW-R1TW", "APP_PASSWORD",
                issued, expires, "pbkdf2:100000:s:h", "kid-1");
        String sig = sign(kp, canonical);

        assertTrue(svc.verifySignatureAndState(
                "req-num-10", "10", "QKNG-VJEX-W2XW-R1TW", "APP_PASSWORD",
                issued, expires, "pbkdf2:100000:s:h", "kid-1", sig,
                "LIC-10", "QKNG-VJEX-W2XW-R1TW", now));

        assertFalse(svc.verifySignatureAndState(
                "req-num-10", "10", "QKNG-VJEX-W2XW-R1TW", "APP_PASSWORD",
                issued, expires, "pbkdf2:100000:s:h", "kid-1", sig,
                "LIC-1", "QKNG-VJEX-W2XW-R1TW", now));

        assertFalse(svc.verifySignatureAndState(
                "req-num-10", "10", "QKNG-VJEX-W2XW-R1TW", "APP_PASSWORD",
                issued, expires, "pbkdf2:100000:s:h", "kid-1", sig,
                "LIC-10", "OTHER-MACHINE-ID", now));
    }
}
