package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.licensing.LicenseCoordinator;
import com.billing.simple.billsoft.licensing.LicenseVerifier;
import com.billing.simple.billsoft.licensing.model.CustomerMessage;
import com.billing.simple.billsoft.licensing.model.CustomerMessageEnvelope;
import com.billing.simple.billsoft.licensing.model.LicensePayload;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class CustomerMessageLifecycleAndRefreshTest {

    @TempDir
    File tempDir;

    private String signWithKeyPair(KeyPair kp, String canonical) throws Exception {
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(kp.getPrivate());
        sig.update(canonical.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(sig.sign());
    }

    @Test
    public void testLegacyV1AndLifecycleV2VerificationAndTamperRejection() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        LicenseVerifier verifier = new LicenseVerifier(pubB64);
        String mid = "MID-TEST-001";
        Instant created = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);

        // 1. Legacy v1 message (no priority, no expiry, no schemaVersion)
        CustomerMessage legacy = new CustomerMessage("MSG-1", "Legacy", "Body", created, null);
        String canonV1 = LicenseVerifier.buildMessageCanonicalString(mid, legacy);
        legacy.setSignature(signWithKeyPair(kp, canonV1));
        assertTrue(verifier.verifyMessage(mid, legacy), "Legacy v1 message must verify");
        assertEquals("NORMAL", legacy.getEffectivePriority());
        assertTrue(legacy.isCurrentlyEligible(Instant.now()));

        // 2. V2 message with IMPORTANT priority and future expiry
        CustomerMessage v2 = new CustomerMessage("MSG-2", "Important Notice", "Details", created, null);
        v2.setSchemaVersion(2);
        v2.setPriority("IMPORTANT");
        v2.setPublishAt(created);
        v2.setExpiresAt(Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS));
        String canonV2 = LicenseVerifier.buildMessageCanonicalString(mid, v2);
        v2.setSignature(signWithKeyPair(kp, canonV2));

        assertTrue(verifier.verifyMessage(mid, v2), "V2 message must verify");
        assertFalse(verifier.verifyMessage("OTHER-MID", v2), "Wrong MID must fail verification");
        assertTrue(v2.isCurrentlyEligible(Instant.now()));

        // 3. Tampering priority or expiry must fail verification
        v2.setPriority("URGENT");
        assertFalse(verifier.verifyMessage(mid, v2), "Tampered priority must fail v2 verification");
    }

    @Test
    public void testExpiryActivationAndInactiveFiltering() {
        Instant now = Instant.now();

        CustomerMessage expired = new CustomerMessage("MSG-E", "Expired", "Body", now.minusSeconds(7200), "sig");
        expired.setExpiresAt(now.minusSeconds(10));
        assertFalse(expired.isCurrentlyEligible(now));

        CustomerMessage scheduled = new CustomerMessage("MSG-S", "Future", "Body", now, "sig");
        scheduled.setPublishAt(now.plusSeconds(600));
        assertFalse(scheduled.isCurrentlyEligible(now));

        CustomerMessage inactive = new CustomerMessage("MSG-I", "Inactive", "Body", now, "sig");
        inactive.setActive(false);
        assertFalse(inactive.isCurrentlyEligible(now));

        CustomerMessage active = new CustomerMessage("MSG-A", "Active", "Body", now.minusSeconds(60), "sig");
        active.setPublishAt(now.minusSeconds(30));
        active.setExpiresAt(now.plusSeconds(600));
        active.setPriority("URGENT");
        assertTrue(active.isCurrentlyEligible(now));
        assertEquals("URGENT", active.getEffectivePriority());
    }

    @Test
    public void testUnifiedRefreshSuccessAndPartialFailure() throws Exception {
        File cacheFile = new File(tempDir, "announcements_cache.json");
        File ackFile = new File(tempDir, "acknowledged.json");

        AnnouncementService service = new AnnouncementService(cacheFile, ackFile);
        LicenseCoordinator mockCoord = mock(LicenseCoordinator.class);
        java.lang.reflect.Field f = AnnouncementService.class.getDeclaredField("licenseCoordinator");
        f.setAccessible(true);
        f.set(service, mockCoord);

        // Point announcements URL to an unreachable local port so announcements fail while customer messages succeed
        String prevUrl = System.getProperty("rupeecrm.announcements.url");
        String prevApi = System.getProperty("rupeecrm.announcements.api.url");
        try {
            System.setProperty("rupeecrm.announcements.url", "http://127.0.0.1:1/announcements.txt");
            System.setProperty("rupeecrm.announcements.api.url", "http://127.0.0.1:1/announcements_api.txt");

            when(mockCoord.syncCustomerMessages()).thenReturn(
                    new LicenseCoordinator.CustomerMessageSyncResult(true, 2, null, false));

            AnnouncementService.UnifiedRefreshResult partial = service.refreshAll(true);
            assertEquals("PARTIAL", partial.overallStatus());
            assertFalse(partial.announcementsSuccess());
            assertTrue(partial.customerMessagesSuccess());
            assertEquals(2, partial.customerMessagesCount());
            verify(mockCoord, times(1)).syncCustomerMessages();

            // If both fail -> FAILED
            when(mockCoord.syncCustomerMessages()).thenReturn(
                    new LicenseCoordinator.CustomerMessageSyncResult(false, 2, "Network error", true));
            AnnouncementService.UnifiedRefreshResult failed = service.refreshAll(true);
            assertEquals("FAILED", failed.overallStatus());
            assertFalse(failed.announcementsSuccess());
            assertFalse(failed.customerMessagesSuccess());
        } finally {
            if (prevUrl != null) System.setProperty("rupeecrm.announcements.url", prevUrl);
            else System.clearProperty("rupeecrm.announcements.url");
            if (prevApi != null) System.setProperty("rupeecrm.announcements.api.url", prevApi);
            else System.clearProperty("rupeecrm.announcements.api.url");
        }
    }
}
