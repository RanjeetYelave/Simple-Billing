package com.billing.simple.billsoft.licensing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tracks a monotonic high-water UTC timestamp and trial anchor date per machine
 * to detect suspicious backwards system clock manipulation and trivial trial resets
 * without breaking legitimate timezone changes, sleep/resume, or small NTP drift.
 */
@Service
public class ClockIntegrityService {

    private static final Logger log = LoggerFactory.getLogger(ClockIntegrityService.class);
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    private static final long ROLLBACK_TOLERANCE_SECONDS = 300L; // 5 minutes for benign NTP/DST adjustments
    private static final String INTEGRITY_FILE_NAME = "clock_integrity.json";
    private static final String SALT = "RupeeCRM-ClockIntegrity-v1";

    private final File stateFile;
    private final ObjectMapper mapper;
    private Clock clock = Clock.systemUTC();

    private Instant highWaterUtc;
    private LocalDate trialAnchorDate;
    private boolean rollbackDetected = false;
    private boolean anchorTampered = false;

    public ClockIntegrityService() {
        this(new File(LicensingConfig.getStorageDirectory(), INTEGRITY_FILE_NAME));
    }

    public ClockIntegrityService(File stateFile) {
        this.stateFile = stateFile;
        this.mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        load();
    }

    public void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public Clock getClock() {
        return clock;
    }

    public synchronized ClockEvaluation evaluateAndRecord(String machineId, Instant trustedIssuedAt) {
        Instant now = Instant.now(clock);
        LocalDate today = LocalDate.ofInstant(now, DEFAULT_ZONE);

        boolean suspiciousRollback = false;
        if (highWaterUtc != null && now.isBefore(highWaterUtc.minusSeconds(ROLLBACK_TOLERANCE_SECONDS))) {
            suspiciousRollback = true;
            rollbackDetected = true;
            log.warn("Clock rollback detected: current UTC {} is behind high-water UTC {}", now, highWaterUtc);
        } else if (trustedIssuedAt != null && now.isBefore(trustedIssuedAt.minusSeconds(ROLLBACK_TOLERANCE_SECONDS))) {
            suspiciousRollback = true;
            rollbackDetected = true;
            log.warn("Clock rollback detected: current UTC {} is earlier than license issuedAt {}", now, trustedIssuedAt);
        }

        if (!suspiciousRollback && (highWaterUtc == null || now.isAfter(highWaterUtc))) {
            highWaterUtc = now;
        }

        if (trialAnchorDate == null) {
            trialAnchorDate = today;
        } else if (today.isBefore(trialAnchorDate)) {
            suspiciousRollback = true;
            rollbackDetected = true;
        }

        persist(machineId);

        Instant effectiveNow = (highWaterUtc != null && highWaterUtc.isAfter(now)) ? highWaterUtc : now;
        LocalDate effectiveToday = LocalDate.ofInstant(effectiveNow, DEFAULT_ZONE);
        return new ClockEvaluation(suspiciousRollback || anchorTampered, effectiveNow, effectiveToday, trialAnchorDate);
    }

    public synchronized LocalDate resolveEffectiveTrialStart(LocalDate dbTrialStart, String machineId) {
        evaluateAndRecord(machineId, null);
        if (trialAnchorDate == null) {
            trialAnchorDate = dbTrialStart != null ? dbTrialStart : LocalDate.ofInstant(Instant.now(clock), DEFAULT_ZONE);
            persist(machineId);
            return trialAnchorDate;
        }
        if (dbTrialStart != null && dbTrialStart.isBefore(trialAnchorDate)) {
            trialAnchorDate = dbTrialStart;
            persist(machineId);
        }
        // Return the earliest known start date so deleting/resetting DB cannot extend trial
        return trialAnchorDate;
    }

    public synchronized void recordTrustedServerTime(Instant serverInstant, String machineId) {
        if (serverInstant == null) return;
        if (highWaterUtc == null || serverInstant.isAfter(highWaterUtc)) {
            highWaterUtc = serverInstant;
            persist(machineId);
        }
    }

    public synchronized boolean isRollbackDetected() {
        return rollbackDetected || anchorTampered;
    }

    private void load() {
        if (stateFile == null || !stateFile.exists() || !stateFile.isFile()) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> raw = mapper.readValue(stateFile, Map.class);
            Object hw = raw.get("highWaterUtc");
            if (hw != null) {
                highWaterUtc = Instant.parse(hw.toString());
            }
            Object anchor = raw.get("trialAnchorDate");
            if (anchor != null) {
                trialAnchorDate = LocalDate.parse(anchor.toString());
            }
        } catch (Exception e) {
            log.warn("Clock integrity file unreadable; marking anchor suspect: {}", e.getMessage());
            anchorTampered = true;
        }
    }

    private void persist(String machineId) {
        if (stateFile == null) return;
        try {
            File parent = stateFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            if (highWaterUtc != null) payload.put("highWaterUtc", highWaterUtc.toString());
            if (trialAnchorDate != null) payload.put("trialAnchorDate", trialAnchorDate.toString());
            payload.put("digest", computeDigest(machineId, highWaterUtc, trialAnchorDate));

            File tmp = new File(parent, stateFile.getName() + ".tmp");
            mapper.writeValue(tmp, payload);
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception ignored) {
        }
    }

    private String computeDigest(String machineId, Instant hw, LocalDate anchor) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String raw = SALT + "|" + (machineId != null ? machineId : "") + "|" + (hw != null ? hw : "") + "|" + (anchor != null ? anchor : "");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public record ClockEvaluation(
            boolean rollbackSuspected,
            Instant effectiveUtcNow,
            LocalDate effectiveLocalDate,
            LocalDate trialAnchorDate
    ) {}
}
