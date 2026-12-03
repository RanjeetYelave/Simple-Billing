package com.billing.simple.billsoft.licensing;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.licensing.model.*;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Authoritative centralised backend licence and trial access evaluator.
 * Never defaults unknown or invalid states to ACTIVE.
 */
@Service
public class LicenseAccessService {

    public static final int DEFAULT_TRIAL_DAYS = 30;

    public enum AccessState {
        ACTIVE_PAID,
        PAID_NEARING_EXPIRY,
        PAID_EXPIRED,
        ACTIVE_TRIAL,
        TRIAL_NEARING_EXPIRY,
        TRIAL_EXPIRED,
        EMI_DUE_SOON,
        EMI_OVERDUE_GRACE,
        EMI_RESTRICTED,
        SUSPENDED,
        REVOKED,
        INVALID_SIGNATURE,
        CORRUPT_PAYLOAD,
        MACHINE_MISMATCH,
        PRODUCT_MISMATCH,
        CLOCK_ROLLBACK_SUSPECTED,
        UNKNOWN_RESTRICTED
    }

    public enum WarningLevel {
        NONE, INFO, WARNING, URGENT, CRITICAL
    }

    public record LicenseAccessResult(
            AccessState accessState,
            String licenseStatus,
            String reasonCode,
            String customerMessage,
            String actionHint,
            boolean businessAccessPermitted,
            boolean supportAccessPermitted,
            boolean recoveryAccessPermitted,
            boolean inWarningPeriod,
            boolean inGracePeriod,
            WarningLevel warningLevel,
            boolean isTrial,
            Long daysRemaining,
            Long trialDaysRemaining,
            LocalDate trialEndDate,
            Instant expiresAt,
            String emiDueDate,
            String emiGraceDeadline,
            Long emiDaysToDue,
            String emiStatus,
            String accessStatus,
            boolean clockRollbackSuspected
    ) {}

    private final LicenseCoordinator coordinator;
    private final AppConfigRepository appConfigRepo;
    private final ClockIntegrityService clockIntegrityService;

    @Value("${polling.registry.emi-warning-days:3}")
    private int emiWarningDays = 3;

    @Value("${polling.registry.expiry-warning-days:7}")
    private int expiryWarningDays = 7;

    @Autowired
    public LicenseAccessService(LicenseCoordinator coordinator,
                                AppConfigRepository appConfigRepo,
                                ClockIntegrityService clockIntegrityService) {
        this.coordinator = coordinator;
        this.appConfigRepo = appConfigRepo;
        this.clockIntegrityService = clockIntegrityService;
    }

    public LicenseAccessResult evaluate() {
        String machineId = coordinator != null && coordinator.getMachineIdentity() != null
                ? coordinator.getMachineIdentity().getMachineId() : "";
        LicensePayload license = coordinator != null ? coordinator.getActiveLicense() : null;
        LicenseVerifier verifier = coordinator != null ? coordinator.getLicenseVerifier() : new LicenseVerifier();

        if (license == null) {
            return evaluateTrialOrMissing(machineId);
        }

        ClockIntegrityService.ClockEvaluation clockEval = clockIntegrityService != null
                ? clockIntegrityService.evaluateAndRecord(machineId, license.getIssuedAt())
                : new ClockIntegrityService.ClockEvaluation(false, Instant.now(), LocalDate.now(), LocalDate.now());

        ValidationResult verified = verifier.verifyLicense(license, machineId);
        if (verified == ValidationResult.INVALID_SIGNATURE) {
            return restricted(AccessState.INVALID_SIGNATURE, "INVALID_SIGNATURE", "INVALID_SIGNATURE",
                    "Licence signature verification failed. Business operations are restricted.",
                    "Click Check Online Activation or contact RupeeCRM Support.", clockEval.rollbackSuspected(), license);
        }
        if (verified == ValidationResult.CORRUPT_PAYLOAD) {
            return restricted(AccessState.CORRUPT_PAYLOAD, "CORRUPT_PAYLOAD", "CORRUPT_PAYLOAD",
                    "Local licence file is corrupted or unsupported.",
                    "Click Check Online Activation or contact RupeeCRM Support.", clockEval.rollbackSuspected(), license);
        }
        if (verified == ValidationResult.MACHINE_MISMATCH) {
            return restricted(AccessState.MACHINE_MISMATCH, "MACHINE_MISMATCH", "MACHINE_MISMATCH",
                    "This licence is bound to a different Machine ID.",
                    "Share your Machine ID with RupeeCRM Support to transfer or activate this device.", clockEval.rollbackSuspected(), license);
        }
        if (verified == ValidationResult.PRODUCT_MISMATCH) {
            return restricted(AccessState.PRODUCT_MISMATCH, "PRODUCT_MISMATCH", "PRODUCT_MISMATCH",
                    "This licence key is issued for a different software product.",
                    "Contact RupeeCRM Support for the correct RupeeCRM licence.", clockEval.rollbackSuspected(), license);
        }
        if (verified == ValidationResult.REVOKED || license.getStatus() == LicenseStatus.REVOKED) {
            String reason = nonBlank(license.getStatusReason(), "Licence has been permanently revoked by administration.");
            return restricted(AccessState.REVOKED, "REVOKED", "LICENSE_REVOKED",
                    reason, "Contact RupeeCRM Support for assistance.", clockEval.rollbackSuspected(), license);
        }
        if (verified == ValidationResult.SUSPENDED || license.getStatus() == LicenseStatus.SUSPENDED) {
            String reason = nonBlank(license.getStatusReason(), "Licence has been temporarily suspended by the developer.");
            return restricted(AccessState.SUSPENDED, "SUSPENDED", "LICENSE_SUSPENDED",
                    reason, "Resolve the administrative hold and click Check Online Activation, or contact RupeeCRM Support.", clockEval.rollbackSuspected(), license);
        }

        // Check rollback tampering when licence has an expiry
        if (clockEval.rollbackSuspected() && license.getPlan() != MembershipPlan.GOLD && license.getExpiresAt() != null) {
            if (verifier.isExpired(license, clockEval.effectiveUtcNow())) {
                return restricted(AccessState.PAID_EXPIRED, "EXPIRED", "LICENSE_EXPIRED",
                        "Your RupeeCRM licence has expired.",
                        "Renew your subscription and click Check Online Activation.", true, license);
            }
            return restricted(AccessState.CLOCK_ROLLBACK_SUSPECTED, "CLOCK_ROLLBACK", "CLOCK_ROLLBACK_SUSPECTED",
                    "System clock rollback detected. Please restore accurate date/time and verify online.",
                    "Correct your system clock and click Check Online Activation, or contact RupeeCRM Support.", true, license);
        }

        Instant effectiveNow = clockEval.effectiveUtcNow();
        if (verifier.isExpired(license, effectiveNow)) {
            return restricted(AccessState.PAID_EXPIRED, "EXPIRED", "LICENSE_EXPIRED",
                    "Your " + (license.getPlan() != null ? license.getPlan().name() : "") + " licence has expired.",
                    "Renew your subscription and click Check Online Activation, or contact RupeeCRM Support.", clockEval.rollbackSuspected(), license);
        }

        if (verified == ValidationResult.EMI_RESTRICTED) {
            String due = license.getEmi() != null && license.getEmi().getState() != null ? license.getEmi().getState().getNextDueDate() : null;
            return restricted(AccessState.EMI_RESTRICTED, "EMI_RESTRICTED", "EMI_GRACE_EXHAUSTED",
                    "Access restricted due to overdue EMI installment" + (due != null ? " (due " + due + ")." : "."),
                    "Complete your EMI payment and click Check Online / I Have Paid EMI, or contact RupeeCRM Support.", clockEval.rollbackSuspected(), license);
        }

        if (verified != ValidationResult.VALID) {
            return restricted(AccessState.UNKNOWN_RESTRICTED, "UNKNOWN", "UNKNOWN_LICENCE_STATE",
                    "Licence state could not be verified safely.",
                    "Click Check Online Activation or contact RupeeCRM Support.", clockEval.rollbackSuspected(), license);
        }

        // Permitted active paid states — check warning thresholds (EMI & Expiry)
        Long daysRemaining = null;
        if (license.getPlan() != MembershipPlan.GOLD && license.getExpiresAt() != null) {
            daysRemaining = Math.max(0L, ChronoUnit.DAYS.between(effectiveNow, license.getExpiresAt()));
        }

        String emiStatus = null;
        String accessStatus = "NORMAL";
        String emiDueDate = null;
        String emiGraceDeadline = null;
        Long emiDaysToDue = null;
        if (license.getEmi() != null && Boolean.TRUE.equals(license.getEmi().getEnabled()) && license.getEmi().getState() != null) {
            EmiStatePayload st = license.getEmi().getState();
            emiStatus = st.getEmiStatus();
            accessStatus = nonBlank(st.getAccessStatus(), "NORMAL");
            emiDueDate = st.getNextDueDate();
            emiGraceDeadline = st.getGraceDeadline();
            if (emiDueDate != null && !emiDueDate.isBlank()) {
                try {
                    LocalDate due = LocalDate.parse(emiDueDate);
                    emiDaysToDue = ChronoUnit.DAYS.between(clockEval.effectiveLocalDate(), due);
                } catch (Exception ignored) {}
            }
        }

        // Priority 1: EMI overdue within grace
        if ("OVERDUE".equalsIgnoreCase(emiStatus) || "GRACE".equalsIgnoreCase(emiStatus)) {
            return new LicenseAccessResult(
                    AccessState.EMI_OVERDUE_GRACE, "ACTIVE", "EMI_OVERDUE_GRACE",
                    "EMI installment is overdue" + (emiGraceDeadline != null ? " — grace ends " + emiGraceDeadline + "." : "."),
                    "Pay your overdue EMI immediately to avoid service restriction.",
                    true, true, true, true, true, WarningLevel.URGENT,
                    false, daysRemaining, null, null, license.getExpiresAt(),
                    emiDueDate, emiGraceDeadline, emiDaysToDue, emiStatus, accessStatus, clockEval.rollbackSuspected()
            );
        }

        // Priority 2: EMI due soon / today
        if (emiDaysToDue != null && emiDaysToDue <= emiWarningDays && !"SETTLED".equalsIgnoreCase(emiStatus)) {
            WarningLevel lvl = emiDaysToDue <= 0 ? WarningLevel.URGENT : WarningLevel.WARNING;
            String msg = emiDaysToDue <= 0
                    ? "Your EMI installment is due today (" + emiDueDate + ")."
                    : "Your EMI installment is due in " + emiDaysToDue + " day(s) on " + emiDueDate + ".";
            return new LicenseAccessResult(
                    AccessState.EMI_DUE_SOON, "ACTIVE", "EMI_DUE_SOON",
                    msg, "Please complete your EMI payment on time to avoid restriction.",
                    true, true, true, true, false, lvl,
                    false, daysRemaining, null, null, license.getExpiresAt(),
                    emiDueDate, emiGraceDeadline, emiDaysToDue, emiStatus, accessStatus, clockEval.rollbackSuspected()
            );
        }

        // Priority 3: Paid licence nearing expiry
        if (daysRemaining != null && daysRemaining <= expiryWarningDays) {
            WarningLevel lvl = daysRemaining <= 1 ? WarningLevel.URGENT : (daysRemaining <= 3 ? WarningLevel.WARNING : WarningLevel.INFO);
            return new LicenseAccessResult(
                    AccessState.PAID_NEARING_EXPIRY, "ACTIVE", "PAID_NEARING_EXPIRY",
                    "Your " + (license.getPlan() != null ? license.getPlan().name() : "") + " licence expires in " + daysRemaining + " day(s).",
                    "Renew your subscription before expiry to avoid interruption.",
                    true, true, true, true, false, lvl,
                    false, daysRemaining, null, null, license.getExpiresAt(),
                    emiDueDate, emiGraceDeadline, emiDaysToDue, emiStatus, accessStatus, clockEval.rollbackSuspected()
            );
        }

        return new LicenseAccessResult(
                AccessState.ACTIVE_PAID, "ACTIVE", "ACTIVE_PAID",
                "Licence is active and valid.", null,
                true, true, true, false, false, WarningLevel.NONE,
                false, daysRemaining, null, null, license.getExpiresAt(),
                emiDueDate, emiGraceDeadline, emiDaysToDue, emiStatus, accessStatus, clockEval.rollbackSuspected()
        );
    }

    private LicenseAccessResult evaluateTrialOrMissing(String machineId) {
        LocalDate dbStart = null;
        if (appConfigRepo != null) {
            String startStr = appConfigRepo.findById("trial_start_date").map(AppConfig::getConfigValue).orElse(null);
            if (startStr != null && !startStr.isBlank()) {
                try {
                    dbStart = LocalDate.parse(startStr.trim());
                } catch (Exception ignored) {}
            }
        }

        ClockIntegrityService.ClockEvaluation clockEval = clockIntegrityService != null
                ? clockIntegrityService.evaluateAndRecord(machineId, null)
                : new ClockIntegrityService.ClockEvaluation(false, Instant.now(), LocalDate.now(), LocalDate.now());

        if (dbStart == null) {
            // Trial not yet started (or fresh test context): active 30-day evaluation
            return new LicenseAccessResult(
                    AccessState.ACTIVE_TRIAL, "trial", "ACTIVE_TRIAL",
                    "30-day evaluation trial active.", null,
                    true, true, true, false, false, WarningLevel.NONE,
                    true, null, (long) DEFAULT_TRIAL_DAYS, clockEval.effectiveLocalDate().plusDays(DEFAULT_TRIAL_DAYS),
                    null, null, null, null, "NONE", "NORMAL", clockEval.rollbackSuspected()
            );
        }

        LocalDate anchorStart = clockIntegrityService != null
                ? clockIntegrityService.resolveEffectiveTrialStart(dbStart, machineId)
                : dbStart;
        LocalDate trialEnd = anchorStart.plusDays(DEFAULT_TRIAL_DAYS);
        long daysPassed = ChronoUnit.DAYS.between(anchorStart, clockEval.effectiveLocalDate());
        long remaining = Math.max(0L, DEFAULT_TRIAL_DAYS - daysPassed);

        if (remaining <= 0) {
            return new LicenseAccessResult(
                    AccessState.TRIAL_EXPIRED, "expired", "TRIAL_EXPIRED",
                    "Your 30-day free evaluation trial expired on " + trialEnd + ".",
                    "Activate a RupeeCRM licence or contact RupeeCRM Support.",
                    false, true, true, true, false, WarningLevel.CRITICAL,
                    true, null, 0L, trialEnd,
                    null, null, null, null, "NONE", "RESTRICTED", clockEval.rollbackSuspected()
            );
        }

        if (clockEval.rollbackSuspected()) {
            return new LicenseAccessResult(
                    AccessState.CLOCK_ROLLBACK_SUSPECTED, "CLOCK_ROLLBACK", "CLOCK_ROLLBACK_SUSPECTED",
                    "System clock rollback detected during trial evaluation.",
                    "Restore accurate system date and time, or activate a licence.",
                    false, true, true, true, false, WarningLevel.CRITICAL,
                    true, null, remaining, trialEnd,
                    null, null, null, null, "NONE", "RESTRICTED", true
            );
        }

        if (remaining <= expiryWarningDays) {
            WarningLevel lvl = remaining <= 1 ? WarningLevel.URGENT : (remaining <= 3 ? WarningLevel.WARNING : WarningLevel.INFO);
            return new LicenseAccessResult(
                    AccessState.TRIAL_NEARING_EXPIRY, "trial", "TRIAL_NEARING_EXPIRY",
                    "Your free evaluation trial ends in " + remaining + " day(s) (" + trialEnd + ").",
                    "Activate a licence before trial expiry to keep uninterrupted access.",
                    true, true, true, true, false, lvl,
                    true, null, remaining, trialEnd,
                    null, null, null, null, "NONE", "NORMAL", false
            );
        }

        return new LicenseAccessResult(
                AccessState.ACTIVE_TRIAL, "trial", "ACTIVE_TRIAL",
                "Evaluation trial active (" + remaining + " days remaining).", null,
                true, true, true, false, false, WarningLevel.NONE,
                true, null, remaining, trialEnd,
                null, null, null, null, "NONE", "NORMAL", false
        );
    }

    private LicenseAccessResult restricted(AccessState state, String licStatus, String reasonCode,
                                           String message, String hint, boolean rollbackSuspected, LicensePayload lic) {
        return new LicenseAccessResult(
                state, licStatus, reasonCode, message, hint,
                false, true, true, true, false, WarningLevel.CRITICAL,
                false, 0L, null, null, lic != null ? lic.getExpiresAt() : null,
                lic != null && lic.getEmi() != null && lic.getEmi().getState() != null ? lic.getEmi().getState().getNextDueDate() : null,
                lic != null && lic.getEmi() != null && lic.getEmi().getState() != null ? lic.getEmi().getState().getGraceDeadline() : null,
                null,
                lic != null && lic.getEmi() != null && lic.getEmi().getState() != null ? lic.getEmi().getState().getEmiStatus() : "NONE",
                "RESTRICTED",
                rollbackSuspected
        );
    }

    private static String nonBlank(String s, String fallback) {
        return (s != null && !s.isBlank()) ? s : fallback;
    }
}
