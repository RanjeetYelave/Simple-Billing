package com.billing.simple.billsoft.licensing;

import com.billing.simple.billsoft.licensing.model.*;
import com.billing.simple.billsoft.service.scheduler.GitCheckSchedulerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LicenseLifecycleSyncAndRecoveryTest {

    @TempDir
    Path tempDir;

    private KeyPair keyPair;
    private LicenseVerifier verifier;
    private MachineIdentity machineIdentity;
    private LicenseStorage storage;
    private LicenseCoordinator coordinator;
    private ObjectMapper mapper;

    private static final String MACHINE_ID = "QKNG-VJEX-W2XW-R1TW";
    private static final String LICENSE_ID = "LIC-10";

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        keyPair = kpg.generateKeyPair();
        verifier = new LicenseVerifier(keyPair.getPublic());
        mapper = new ObjectMapper().registerModule(new JavaTimeModule());

        File dataDir = tempDir.toFile();
        File midFile = new File(dataDir, "mid.dat");
        java.nio.file.Files.writeString(midFile.toPath(), MACHINE_ID, StandardCharsets.UTF_8);

        machineIdentity = new MachineIdentity(midFile);
        storage = new LicenseStorage(dataDir);
        coordinator = new LicenseCoordinator(machineIdentity, verifier, storage);
    }

    @AfterEach
    void tearDown() {
        if (coordinator != null) {
            coordinator.shutdown();
        }
    }

    private LicensePayload buildSignedPayload(MembershipPlan plan, LicenseStatus status, int revision,
                                              String reason, String emiStatus, String accessStatus,
                                              Instant expiresAt) throws Exception {
        EmiPricingPayload pricing = new EmiPricingPayload();
        pricing.setAgreedPrice(new BigDecimal("19999.00"));
        pricing.setDownPayment(new BigDecimal("5000.00"));
        pricing.setFinancedAmount(new BigDecimal("14999.00"));
        pricing.setInterestType("NO_COST");
        pricing.setInterestRate(BigDecimal.ZERO);
        pricing.setTotalInterest(BigDecimal.ZERO);
        pricing.setTotalPayable(new BigDecimal("19999.00"));

        EmiSchedulePayload schedule = new EmiSchedulePayload();
        schedule.setTenureMonths(3);
        schedule.setInterval("MONTHLY");
        schedule.setFirstDueDate("2027-01-03");
        schedule.setGraceDays(7);
        schedule.setInstallmentAmount(new BigDecimal("4999.67"));

        EmiStatePayload state = new EmiStatePayload();
        state.setPaidAmount(BigDecimal.ZERO);
        state.setOutstandingAmount(new BigDecimal("14999.00"));
        state.setCurrentInstallment(1);
        state.setNextDueDate("2027-01-03");
        state.setGraceDeadline("2027-01-10");
        state.setEmiStatus(emiStatus);
        state.setAccessStatus(accessStatus);

        EmiPayload emi = new EmiPayload();
        emi.setEnabled(true);
        emi.setPricing(pricing);
        emi.setSchedule(schedule);
        emi.setState(state);
        LicensePayload p = new LicensePayload(
                3, LICENSE_ID, MACHINE_ID, "tana kaledhonkar", "RupeeCRM",
                plan.name(), plan, status, revision,
                Instant.parse("2026-12-02T18:31:49.966119Z"), expiresAt,
                false, null, reason, emi, null
        );
        String canonical = LicenseVerifier.buildCanonicalString(p);
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(keyPair.getPrivate());
        sig.update(canonical.getBytes(StandardCharsets.UTF_8));
        p.setSignature(Base64.getEncoder().encodeToString(sig.sign()));
        return p;
    }

    @Test
    void verifiesActualProductionSchema3PayloadFromRegistry() throws Exception {
        String prodJson = """
                {
                  "schemaVersion": 3,
                  "licenseId": "LIC-10",
                  "machineId": "QKNG-VJEX-W2XW-R1TW",
                  "customerName": "tana kaledhonkar",
                  "product": "RupeeCRM",
                  "edition": "BRONZE",
                  "plan": "BRONZE",
                  "status": "ACTIVE",
                  "revision": 6,
                  "issuedAt": "2026-12-02T18:31:49.966119Z",
                  "expiresAt": "2026-12-09T18:29:59Z",
                  "dataProtectionEnabled": false,
                  "dataProtectionExpiresAt": null,
                  "statusReason": "Expiry date updated via Management Tool",
                  "emi": {
                    "enabled": true,
                    "pricing": {
                      "agreedPrice": 19999,
                      "downPayment": 5000.0,
                      "financedAmount": 14999,
                      "interestType": "NO_COST",
                      "interestRate": 0,
                      "totalInterest": 0,
                      "totalPayable": 19999
                    },
                    "schedule": {
                      "tenureMonths": 3,
                      "interval": "MONTHLY",
                      "firstDueDate": "2027-01-03",
                      "graceDays": 7,
                      "installmentAmount": 4999.67
                    },
                    "state": {
                      "paidAmount": 0,
                      "outstandingAmount": 14999,
                      "currentInstallment": 1,
                      "nextDueDate": "2027-01-03",
                      "graceDeadline": "2027-01-10",
                      "emiStatus": "ACTIVE",
                      "accessStatus": "NORMAL"
                    }
                  },
                  "signature": "NUW/WKd49Z0cUK0DsqttjjaV06FNFnmJYz9QKinz/+95zT+Dr3mA/6N52Z6lQey5279yg4mW1PJ1nvflFV5GAw=="
                }
                """;
        LicensePayload payload = mapper.readValue(prodJson, LicensePayload.class);
        LicenseVerifier prodVerifier = new LicenseVerifier();
        assertEquals(ValidationResult.VALID, prodVerifier.verifyLicense(payload, MACHINE_ID));
    }

    @Test
    void suspendedLicenseRecoversOnSameDaySyncAndUpgradesTierWithoutStaleOverride() throws Exception {
        LicensePayload rev1Active = buildSignedPayload(MembershipPlan.BRONZE, LicenseStatus.ACTIVE, 1,
                "Initial License Issuance", "ACTIVE", "NORMAL", null);
        LicensePayload rev2Suspended = buildSignedPayload(MembershipPlan.BRONZE, LicenseStatus.SUSPENDED, 2,
                "Suspended: Administrative hold", "ACTIVE", "RESTRICTED", null);
        LicensePayload rev3Reactivated = buildSignedPayload(MembershipPlan.BRONZE, LicenseStatus.ACTIVE, 3,
                "Reactivated: Cleared", "ACTIVE", "NORMAL", null);
        LicensePayload rev4Upgraded = buildSignedPayload(MembershipPlan.GOLD, LicenseStatus.ACTIVE, 4,
                "Tier updated via Management Tool", "ACTIVE", "NORMAL", null);

        AtomicReference<String> remoteBody = new AtomicReference<>(mapper.writeValueAsString(rev1Active));
        AtomicInteger fetchCalls = new AtomicInteger(0);
        coordinator.setRegistryFetcher(subPath -> {
            fetchCalls.incrementAndGet();
            return remoteBody.get();
        });

        // 1. Activate rev 1
        assertTrue(coordinator.syncWithRegistry(true));
        assertEquals(ValidationResult.VALID, coordinator.getCurrentValidationResult());
        assertEquals(MembershipPlan.BRONZE, coordinator.getActiveLicense().getPlan());

        // 2. Suspend (rev 2)
        remoteBody.set(mapper.writeValueAsString(rev2Suspended));
        assertTrue(coordinator.syncWithRegistry(true));
        assertEquals(ValidationResult.SUSPENDED, coordinator.getCurrentValidationResult());
        assertEquals(LicenseStatus.SUSPENDED, coordinator.getActiveLicense().getStatus());

        // 3. Reactivate (rev 3) — even non-forced sync on the SAME DAY must NOT skip remote check!
        remoteBody.set(mapper.writeValueAsString(rev3Reactivated));
        int callsBefore = fetchCalls.get();
        assertTrue(coordinator.syncWithRegistry(false));
        assertTrue(fetchCalls.get() > callsBefore, "Suspended license must not skip same-day remote sync");
        assertEquals(ValidationResult.VALID, coordinator.getCurrentValidationResult());
        assertEquals(LicenseStatus.ACTIVE, coordinator.getActiveLicense().getStatus());

        // 4. Upgrade tier (rev 4 GOLD)
        remoteBody.set(mapper.writeValueAsString(rev4Upgraded));
        assertTrue(coordinator.syncWithRegistry(true));
        assertEquals(ValidationResult.VALID, coordinator.getCurrentValidationResult());
        assertEquals(MembershipPlan.GOLD, coordinator.getActiveLicense().getPlan());
        assertEquals(4, coordinator.getActiveLicense().getRevision());

        // 5. Stale snapshot (rev 2 SUSPENDED) must NOT overwrite rev 4 GOLD ACTIVE
        remoteBody.set(mapper.writeValueAsString(rev2Suspended));
        coordinator.syncWithRegistry(true);
        assertEquals(ValidationResult.VALID, coordinator.getCurrentValidationResult());
        assertEquals(MembershipPlan.GOLD, coordinator.getActiveLicense().getPlan());
        assertEquals(4, coordinator.getActiveLicense().getRevision());

        // 6. Invalid signature must NOT grant access or overwrite rev 4
        LicensePayload forged = buildSignedPayload(MembershipPlan.GOLD, LicenseStatus.SUSPENDED, 99,
                "Forged", "ACTIVE", "NORMAL", null);
        forged.setSignature(Base64.getEncoder().encodeToString(new byte[64]));
        remoteBody.set(mapper.writeValueAsString(forged));
        coordinator.syncWithRegistry(true);
        assertEquals(ValidationResult.VALID, coordinator.getCurrentValidationResult());
        assertEquals(4, coordinator.getActiveLicense().getRevision());

        // 7. Offline startup preserves valid local state and reconnection recovers updates
        coordinator.setRegistryFetcher(subPath -> {
            throw new RuntimeException("Network offline");
        });
        assertTrue(coordinator.validateOnStartup());
        assertEquals(ValidationResult.VALID, coordinator.getCurrentValidationResult());
    }

    @Test
    void schedulerUsesShortIntervalForSuspendedOrEmiOverdueEvenOnGoldPlan() throws Exception {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-03T04:00:00Z"), ZoneOffset.UTC);
        GitCheckSchedulerService scheduler = new GitCheckSchedulerService(
                fixedClock,
                new File(tempDir.toFile(), "sched_state.json"),
                new File(tempDir.toFile(), "sched.lock"));

        LicensePayload goldSuspended = buildSignedPayload(MembershipPlan.GOLD, LicenseStatus.SUSPENDED, 2,
                "Suspended", "ACTIVE", "RESTRICTED", null);
        Duration suspendedInterval = scheduler.calculateLicenseInterval(goldSuspended);
        assertTrue(suspendedInterval.toMinutes() <= 60,
                "Suspended license must escalate to <= 60 minutes, not 30 days");

        LicensePayload goldEmiOverdue = buildSignedPayload(MembershipPlan.GOLD, LicenseStatus.ACTIVE, 3,
                "Overdue EMI", "OVERDUE", "RESTRICTED", null);
        Duration emiInterval = scheduler.calculateLicenseInterval(goldEmiOverdue);
        assertTrue(emiInterval.toDays() <= 1,
                "GOLD license with OVERDUE EMI must poll daily, not 30 days");
    }
}
