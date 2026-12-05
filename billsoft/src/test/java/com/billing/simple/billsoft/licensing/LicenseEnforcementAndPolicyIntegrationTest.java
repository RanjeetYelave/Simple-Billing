package com.billing.simple.billsoft.licensing;

import com.billing.simple.billsoft.config.LicenseEnforcementFilter;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.licensing.model.*;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.service.scheduler.CheckType;
import com.billing.simple.billsoft.service.scheduler.GitCheckExecutionResult;
import com.billing.simple.billsoft.service.scheduler.GitCheckSchedulerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.*;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LicenseEnforcementAndPolicyIntegrationTest {

    @TempDir
    Path tempDir;

    private LicensePayload buildSignedPayload(KeyPair kp, String mid, MembershipPlan plan,
                                              LicenseStatus status, int revision, Instant expiresAt,
                                              String emiStatus, String accessStatus, String nextDueDate) throws Exception {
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
        state.setNextDueDate(nextDueDate);
        state.setGraceDeadline("2027-01-10");
        state.setEmiStatus(emiStatus);
        state.setAccessStatus(accessStatus);

        EmiPayload emi = new EmiPayload();
        emi.setEnabled(true);
        emi.setPricing(pricing);
        emi.setSchedule(schedule);
        emi.setState(state);

        LicensePayload p = new LicensePayload(
                3, "LIC-ENF-1", mid, "Test Customer", "RupeeCRM",
                plan.name(), plan, status, revision,
                Instant.parse("2026-12-01T00:00:00Z"), expiresAt,
                false, null, "Test", emi, null
        );
        String canonical = LicenseVerifier.buildCanonicalString(p);
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(kp.getPrivate());
        sig.update(canonical.getBytes(StandardCharsets.UTF_8));
        p.setSignature(Base64.getEncoder().encodeToString(sig.sign()));
        return p;
    }

    private LicenseCoordinator coordinatorWith(KeyPair kp, String mid, LicensePayload lic) throws Exception {
        File dir = tempDir.resolve("coord-" + System.nanoTime()).toFile();
        dir.mkdirs();
        File midFile = new File(dir, "mid.dat");
        Files.writeString(midFile.toPath(), mid, StandardCharsets.UTF_8);
        LicenseStorage storage = new LicenseStorage(dir);
        if (lic != null) {
            storage.saveLocalLicense(lic);
        }
        LicenseCoordinator c = new LicenseCoordinator(new MachineIdentity(midFile), new LicenseVerifier(kp.getPublic()), storage);
        c.validateOnStartup();
        return c;
    }

    @Test
    void backendEnforcementBlocksAllRestrictedStatesAndExemptsSupportRecovery() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String mid = "QKNG-VJEX-W2XW-R1TW";
        ClockIntegrityService clockIntegrity = new ClockIntegrityService(tempDir.resolve("clock1.json").toFile());
        clockIntegrity.setClock(Clock.fixed(Instant.parse("2026-12-03T05:00:00Z"), ZoneOffset.UTC));
        AppConfigRepository appConfigRepo = mock(AppConfigRepository.class);

        // 1. Active paid -> business APIs allowed
        LicensePayload active = buildSignedPayload(kp, mid, MembershipPlan.GOLD, LicenseStatus.ACTIVE, 1, null, "ACTIVE", "NORMAL", "2027-01-03");
        LicenseAccessService svcActive = new LicenseAccessService(coordinatorWith(kp, mid, active), appConfigRepo, clockIntegrity);
        var activeEval = svcActive.evaluate();
        assertTrue(activeEval.businessAccessPermitted(), "Expected active paid license to be permitted, got: " + activeEval);
        LicenseEnforcementFilter filterActive = new LicenseEnforcementFilter(svcActive);
        MockHttpServletResponse resActive = new MockHttpServletResponse();
        filterActive.doFilter(new MockHttpServletRequest("GET", "/api/invoices"), resActive, new MockFilterChain());
        assertEquals(200, resActive.getStatus(), "Unexpected 403 body: " + resActive.getContentAsString());

        // 2. EMI_RESTRICTED -> business APIs blocked 403, licensing/health exempt
        LicensePayload emiRestricted = buildSignedPayload(kp, mid, MembershipPlan.GOLD, LicenseStatus.ACTIVE, 2, null, "OVERDUE", "RESTRICTED", "2026-11-20");
        LicenseAccessService svcEmi = new LicenseAccessService(coordinatorWith(kp, mid, emiRestricted), appConfigRepo, clockIntegrity);
        assertEquals(LicenseAccessService.AccessState.EMI_RESTRICTED, svcEmi.evaluate().accessState());
        assertFalse(svcEmi.evaluate().businessAccessPermitted());

        LicenseEnforcementFilter filterEmi = new LicenseEnforcementFilter(svcEmi);
        MockHttpServletResponse resBlocked = new MockHttpServletResponse();
        filterEmi.doFilter(new MockHttpServletRequest("POST", "/api/products"), resBlocked, new MockFilterChain());
        assertEquals(403, resBlocked.getStatus());
        assertTrue(resBlocked.getContentAsString().contains("EMI_GRACE_EXHAUSTED"));
        assertTrue(resBlocked.getContentAsString().contains("rupeecrm@gmail.com"));

        MockHttpServletResponse resSupport = new MockHttpServletResponse();
        filterEmi.doFilter(new MockHttpServletRequest("GET", "/api/licensing/status"), resSupport, new MockFilterChain());
        assertEquals(200, resSupport.getStatus());

        // 3. SUSPENDED, REVOKED, INVALID_SIGNATURE, MACHINE_MISMATCH, EXPIRED -> all blocked 403
        for (LicensePayload bad : new LicensePayload[]{
                buildSignedPayload(kp, mid, MembershipPlan.GOLD, LicenseStatus.SUSPENDED, 3, null, "ACTIVE", "NORMAL", "2027-01-03"),
                buildSignedPayload(kp, mid, MembershipPlan.GOLD, LicenseStatus.REVOKED, 4, null, "ACTIVE", "NORMAL", "2027-01-03"),
                buildSignedPayload(kp, "OTHER-MID-0000", MembershipPlan.GOLD, LicenseStatus.ACTIVE, 5, null, "ACTIVE", "NORMAL", "2027-01-03"),
                buildSignedPayload(kp, mid, MembershipPlan.BRONZE, LicenseStatus.ACTIVE, 6, Instant.parse("2026-12-01T00:00:00Z"), "ACTIVE", "NORMAL", "2027-01-03")
        }) {
            LicenseEnforcementFilter f = new LicenseEnforcementFilter(new LicenseAccessService(coordinatorWith(kp, mid, bad), appConfigRepo, clockIntegrity));
            MockHttpServletResponse r = new MockHttpServletResponse();
            f.doFilter(new MockHttpServletRequest("GET", "/api/customers"), r, new MockFilterChain());
            assertEquals(403, r.getStatus(), "Expected 403 for restricted payload status=" + bad.getStatus());
        }

        // 4. Trial expired -> blocked 403
        AppConfig expiredStart = new AppConfig();
        expiredStart.setConfigKey("trial_start_date");
        expiredStart.setConfigValue("2026-10-01");
        when(appConfigRepo.findById("trial_start_date")).thenReturn(Optional.of(expiredStart));
        LicenseAccessService svcTrialExp = new LicenseAccessService(coordinatorWith(kp, mid, null), appConfigRepo, clockIntegrity);
        assertEquals(LicenseAccessService.AccessState.TRIAL_EXPIRED, svcTrialExp.evaluate().accessState());
        MockHttpServletResponse rTrial = new MockHttpServletResponse();
        new LicenseEnforcementFilter(svcTrialExp).doFilter(new MockHttpServletRequest("GET", "/api/invoices"), rTrial, new MockFilterChain());
        assertEquals(403, rTrial.getStatus());
        assertTrue(rTrial.getContentAsString().contains("TRIAL_EXPIRED"));
    }

    @Test
    void schedulerEnforcesCalendarDayDailyAndHourlyEscalationPolicy() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        Instant day1 = LocalDateTime.of(2026, 12, 3, 10, 0).atZone(ist).toInstant();
        final Instant[] nowRef = {day1};
        Clock mutableClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return nowRef[0]; }
        };

        File dir = tempDir.resolve("sched").toFile();
        dir.mkdirs();
        GitCheckSchedulerService scheduler = new GitCheckSchedulerService(
                mutableClock, new File(dir, "state.json"), new File(dir, "lock"));

        LicensePayload normalGold = buildSignedPayload(kp, "MID-1", MembershipPlan.GOLD, LicenseStatus.ACTIVE, 1, null, "ACTIVE", "NORMAL", "2027-01-15");
        LicensePayload emiDueSoon = buildSignedPayload(kp, "MID-1", MembershipPlan.GOLD, LicenseStatus.ACTIVE, 2, null, "ACTIVE", "NORMAL", "2026-12-05");
        final LicensePayload[] currentLic = {normalGold};
        scheduler.setLicenseSupplier(() -> currentLic[0]);

        AtomicInteger registryCalls = new AtomicInteger(0);
        AtomicInteger updateCalls = new AtomicInteger(0);
        scheduler.registerHandler(CheckType.LICENSE, (t, etag) -> {
            registryCalls.incrementAndGet();
            return GitCheckExecutionResult.success("etag-1");
        });
        scheduler.registerHandler(CheckType.APP_UPDATES, (t, etag) -> {
            updateCalls.incrementAndGet();
            return GitCheckExecutionResult.success(null);
        });

        // Day 1: both run once
        scheduler.evaluateDueChecks();
        assertEquals(1, registryCalls.get());
        assertEquals(1, updateCalls.get());

        // Same day 3 hours later: neither repeats
        nowRef[0] = day1.plus(Duration.ofHours(3));
        scheduler.evaluateDueChecks();
        assertEquals(1, registryCalls.get());
        assertEquals(1, updateCalls.get());

        // Next calendar day (00:05 IST): still not due under 30d lifetime / 72h app update policy
        nowRef[0] = LocalDateTime.of(2026, 12, 4, 0, 5).atZone(ist).toInstant();
        scheduler.evaluateDueChecks();
        assertEquals(1, registryCalls.get());
        assertEquals(1, updateCalls.get());

        // Escalate to daily (24h) when EMI due within 3 days
        currentLic[0] = emiDueSoon;
        assertTrue(scheduler.isHourlyEscalationActive(emiDueSoon, nowRef[0]));
        scheduler.triggerCheck(CheckType.LICENSE, true);
        assertEquals(2, registryCalls.get());
        nowRef[0] = nowRef[0].plus(Duration.ofHours(24));
        scheduler.evaluateDueChecks();
        assertEquals(3, registryCalls.get(), "Escalated daily check must trigger after 24 hours");

        // Resolve EMI due date -> returns to daily schedule
        currentLic[0] = normalGold;
        assertFalse(scheduler.isHourlyEscalationActive(normalGold, nowRef[0]));
        assertFalse(scheduler.isCheckDue(CheckType.LICENSE));
    }

    @Test
    void clockIntegrityDetectsLargeRollbackAndPreventsTrialReset() {
        final Instant[] nowRef = {Instant.parse("2026-12-03T10:00:00Z")};
        Clock mutableClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return nowRef[0]; }
        };
        ClockIntegrityService ci = new ClockIntegrityService(tempDir.resolve("clock_rb.json").toFile());
        ci.setClock(mutableClock);

        // Initial evaluation sets high-water and anchor
        var eval1 = ci.evaluateAndRecord("MID-RB", null);
        assertFalse(eval1.rollbackSuspected());

        // Small 2-minute NTP drift is tolerated
        nowRef[0] = Instant.parse("2026-12-03T09:58:00Z");
        assertFalse(ci.evaluateAndRecord("MID-RB", null).rollbackSuspected());

        // 3-hour backwards rollback is flagged
        nowRef[0] = Instant.parse("2026-12-03T07:00:00Z");
        assertTrue(ci.evaluateAndRecord("MID-RB", null).rollbackSuspected());

        // DB reset with newer trial_start_date cannot overwrite earlier anchor
        LocalDate effectiveStart = ci.resolveEffectiveTrialStart(LocalDate.of(2026, 12, 20), "MID-RB");
        assertEquals(LocalDate.of(2026, 12, 3), effectiveStart);
    }
}
