package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.Goal;
import com.billing.simple.billsoft.entities.GoalLog;
import com.billing.simple.billsoft.entities.GoalType;
import com.billing.simple.billsoft.repo.GoalLogRepository;
import com.billing.simple.billsoft.repo.GoalRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class GoalService {
    private static final Set<String> VALID_FREQUENCIES = Set.of("DAILY", "WEEKDAYS", "CUSTOM_DAYS");

    private final GoalRepository goalRepository;
    private final GoalLogRepository goalLogRepository;

    public GoalService(GoalRepository goalRepository, GoalLogRepository goalLogRepository) {
        this.goalRepository = goalRepository;
        this.goalLogRepository = goalLogRepository;
    }

    private Long requireActiveFirm() {
        Long firmId = TenantContext.getCurrentFirmId();
        if (firmId == null || firmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return firmId;
    }

    private Long resolveFirmId(Long explicitFirmId) {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId != null && explicitFirmId != null && !authFirmId.equals(explicitFirmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long target = authFirmId != null ? authFirmId : explicitFirmId;
        if (target == null || target <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return target;
    }

    public List<Goal> getGoalsByFirm(Long firmId) {
        Long target = resolveFirmId(firmId);
        List<Goal> list = goalRepository.findByFirmIdOrderByCreatedAtDesc(target);
        LocalDate today = LocalDate.now();
        for (Goal g : list) {
            if (g.getGoalType() == GoalType.QUIT_HABIT && "ACTIVE".equalsIgnoreCase(g.getStatus()) && g.getStartDate() != null) {
                long days = Math.max(0, ChronoUnit.DAYS.between(g.getStartDate(), today));
                g.setCurrentStreak((int) days);
                if (g.getLongestStreak() == null || days > g.getLongestStreak()) {
                    g.setLongestStreak((int) days);
                }
            } else if (g.getGoalType() == GoalType.HABIT && "ACTIVE".equalsIgnoreCase(g.getStatus())) {
                recomputeHabitStreakInMemory(g, target, today);
            }
        }
        return list;
    }

    public Goal getGoalById(Long id, Long firmId) {
        Long target = resolveFirmId(firmId);
        return goalRepository.findByIdAndFirmId(id, target).orElse(null);
    }

    @Transactional
    public Goal createGoal(Goal goal) {
        Long firmId = requireActiveFirm();
        if (goal.getFirmId() != null && !firmId.equals(goal.getFirmId())) {
            throw new TenantSecurityException("Cross-firm goal creation prohibited");
        }
        goal.setFirmId(firmId);
        if (goal.getTitle() == null || goal.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Goal title is required");
        }
        goal.setTitle(goal.getTitle().trim());
        if (goal.getGoalType() == null) {
            goal.setGoalType(GoalType.GOAL);
        }
        if (goal.getStartDate() == null) {
            goal.setStartDate(LocalDate.now());
        }
        if (goal.getStatus() == null || goal.getStatus().isBlank()) {
            goal.setStatus("ACTIVE");
        }
        String freq = goal.getFrequency() != null ? goal.getFrequency().trim().toUpperCase() : "DAILY";
        if (!VALID_FREQUENCIES.contains(freq)) {
            throw new IllegalArgumentException("Invalid habit frequency: " + freq);
        }
        goal.setFrequency(freq);
        if (goal.getCurrentValue() == null) goal.setCurrentValue(BigDecimal.ZERO);
        if (goal.getTargetValue() == null) goal.setTargetValue(BigDecimal.ZERO);
        if (goal.getCurrentStreak() == null) goal.setCurrentStreak(0);
        if (goal.getLongestStreak() == null) goal.setLongestStreak(0);

        Goal saved = goalRepository.save(goal);
        goalLogRepository.save(GoalLog.builder()
                .firmId(firmId)
                .goalId(saved.getId())
                .actionType("INITIAL")
                .deltaValue(saved.getCurrentValue())
                .resultingValue(saved.getCurrentValue())
                .logDate(saved.getStartDate())
                .notes("Created " + saved.getGoalType().name())
                .build());
        return saved;
    }

    @Transactional
    public Goal updateGoal(Long id, Goal updated) {
        Long firmId = requireActiveFirm();
        Goal existing = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));
        if (updated.getTitle() == null || updated.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Goal title is required");
        }
        existing.setTitle(updated.getTitle().trim());
        if (updated.getGoalType() != null) existing.setGoalType(updated.getGoalType());
        if (updated.getTargetValue() != null) existing.setTargetValue(updated.getTargetValue());
        if (updated.getCurrentValue() != null) existing.setCurrentValue(updated.getCurrentValue());
        existing.setUnit(updated.getUnit());
        if (updated.getStartDate() != null) existing.setStartDate(updated.getStartDate());
        existing.setTargetDate(updated.getTargetDate());
        if (updated.getStatus() != null && !updated.getStatus().isBlank()) {
            existing.setStatus(updated.getStatus());
        }
        if (updated.getFrequency() != null && !updated.getFrequency().isBlank()) {
            String freq = updated.getFrequency().trim().toUpperCase();
            if (!VALID_FREQUENCIES.contains(freq)) {
                throw new IllegalArgumentException("Invalid habit frequency: " + freq);
            }
            existing.setFrequency(freq);
        }
        existing.setDaysOfWeek(updated.getDaysOfWeek());
        existing.setIcon(updated.getIcon());
        existing.setColor(updated.getColor());
        existing.setNotes(updated.getNotes());
        existing.setTags(updated.getTags());
        existing.setArchived(updated.isArchived());
        return goalRepository.save(existing);
    }

    @Transactional
    public Goal setPaused(Long id, boolean paused) {
        Long firmId = requireActiveFirm();
        Goal existing = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));
        existing.setStatus(paused ? "PAUSED" : "ACTIVE");
        return goalRepository.save(existing);
    }

    @Transactional
    public Goal setArchived(Long id, boolean archived) {
        Long firmId = requireActiveFirm();
        Goal existing = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));
        existing.setArchived(archived);
        return goalRepository.save(existing);
    }

    @Transactional
    public boolean deleteGoal(Long id) {
        Long firmId = requireActiveFirm();
        if (!goalRepository.existsByIdAndFirmId(id, firmId)) {
            return false;
        }
        goalLogRepository.deleteByGoalIdAndFirmId(id, firmId);
        goalRepository.deleteByIdAndFirmId(id, firmId);
        return true;
    }

    // ════════════════════════════════════════════════════════════════
    // SCHEDULE-AWARE HABIT CHECK-IN & STREAKS
    // ════════════════════════════════════════════════════════════════

    public static boolean isScheduledOn(Goal goal, LocalDate date) {
        if (date == null) return false;
        String freq = goal.getFrequency() != null ? goal.getFrequency().trim().toUpperCase() : "DAILY";
        DayOfWeek dow = date.getDayOfWeek();
        switch (freq) {
            case "WEEKDAYS":
                return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY;
            case "CUSTOM_DAYS": {
                String raw = goal.getDaysOfWeek();
                if (raw == null || raw.isBlank()) return true;
                Set<DayOfWeek> allowed = parseDaysOfWeek(raw);
                return allowed.isEmpty() || allowed.contains(dow);
            }
            case "DAILY":
            default:
                return true;
        }
    }

    private static Set<DayOfWeek> parseDaysOfWeek(String raw) {
        Set<DayOfWeek> set = EnumSet.noneOf(DayOfWeek.class);
        for (String token : raw.split(",")) {
            String t = token.trim().toUpperCase();
            if (t.isEmpty()) continue;
            switch (t) {
                case "MON": case "MONDAY": set.add(DayOfWeek.MONDAY); break;
                case "TUE": case "TUESDAY": set.add(DayOfWeek.TUESDAY); break;
                case "WED": case "WEDNESDAY": set.add(DayOfWeek.WEDNESDAY); break;
                case "THU": case "THURSDAY": set.add(DayOfWeek.THURSDAY); break;
                case "FRI": case "FRIDAY": set.add(DayOfWeek.FRIDAY); break;
                case "SAT": case "SATURDAY": set.add(DayOfWeek.SATURDAY); break;
                case "SUN": case "SUNDAY": set.add(DayOfWeek.SUNDAY); break;
                default: break;
            }
        }
        return set;
    }

    @Transactional
    public Goal checkInHabit(Long id) {
        return checkInHabit(id, LocalDate.now(), null);
    }

    @Transactional
    public Goal checkInHabit(Long id, LocalDate checkInDate, String notes) {
        Long firmId = requireActiveFirm();
        Goal existing = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));

        LocalDate targetDate = checkInDate != null ? checkInDate : LocalDate.now();
        if (targetDate.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Cannot check in for a future date");
        }

        if (existing.getGoalType() == GoalType.QUIT_HABIT) {
            // Confirming a clean day without resetting
            long days = existing.getStartDate() != null
                    ? Math.max(0, ChronoUnit.DAYS.between(existing.getStartDate(), LocalDate.now()))
                    : 0;
            existing.setCurrentStreak((int) days);
            if (existing.getLongestStreak() == null || days > existing.getLongestStreak()) {
                existing.setLongestStreak((int) days);
            }
            existing.setLastCheckInDate(targetDate);
            Goal saved = goalRepository.save(existing);
            goalLogRepository.save(GoalLog.builder()
                    .firmId(firmId)
                    .goalId(saved.getId())
                    .actionType("CHECK_IN")
                    .deltaValue(BigDecimal.ONE)
                    .resultingValue(BigDecimal.valueOf(days))
                    .logDate(targetDate)
                    .notes(notes != null && !notes.isBlank() ? notes.trim() : "Clean Day Confirmed")
                    .build());
            return saved;
        }

        List<GoalLog> logs = goalLogRepository.findByGoalIdAndFirmIdOrderByLogDateAscCreatedAtAsc(id, firmId);
        boolean alreadyLogged = logs.stream()
                .anyMatch(l -> "CHECK_IN".equals(l.getActionType()) && targetDate.equals(l.getLogDate()));
        if (alreadyLogged) {
            return existing;
        }

        GoalLog newLog = GoalLog.builder()
                .firmId(firmId)
                .goalId(existing.getId())
                .actionType("CHECK_IN")
                .deltaValue(BigDecimal.ONE)
                .resultingValue(BigDecimal.ONE)
                .logDate(targetDate)
                .notes(notes != null && !notes.isBlank() ? notes.trim() : "Habit Check-In")
                .build();
        goalLogRepository.save(newLog);

        if (existing.getLastCheckInDate() == null || targetDate.isAfter(existing.getLastCheckInDate())) {
            existing.setLastCheckInDate(targetDate);
        }

        recomputeHabitStreakInMemory(existing, firmId, LocalDate.now());
        return goalRepository.save(existing);
    }

    private void recomputeHabitStreakInMemory(Goal goal, Long firmId, LocalDate today) {
        List<GoalLog> logs = goalLogRepository.findByGoalIdAndFirmIdOrderByLogDateAscCreatedAtAsc(goal.getId(), firmId);
        Set<LocalDate> checkedDates = new HashSet<>();
        LocalDate earliest = goal.getStartDate() != null ? goal.getStartDate() : today;
        for (GoalLog l : logs) {
            if ("CHECK_IN".equals(l.getActionType()) && l.getLogDate() != null) {
                checkedDates.add(l.getLogDate());
                if (l.getLogDate().isBefore(earliest)) {
                    earliest = l.getLogDate();
                }
            }
        }

        // Compute longest streak across history
        int longest = goal.getLongestStreak() != null ? goal.getLongestStreak() : 0;
        int running = 0;
        LocalDate cursor = earliest;
        while (!cursor.isAfter(today)) {
            if (isScheduledOn(goal, cursor)) {
                if (checkedDates.contains(cursor)) {
                    running++;
                    if (running > longest) longest = running;
                } else if (cursor.isBefore(today)) {
                    running = 0;
                }
            }
            cursor = cursor.plusDays(1);
        }

        // Compute current streak backwards from today (if today is scheduled & not yet checked in, allow streak up to yesterday)
        int current = 0;
        LocalDate back = today;
        if (isScheduledOn(goal, today) && !checkedDates.contains(today)) {
            back = today.minusDays(1);
        }
        while (!back.isBefore(earliest)) {
            if (isScheduledOn(goal, back)) {
                if (checkedDates.contains(back)) {
                    current++;
                } else {
                    break;
                }
            }
            back = back.minusDays(1);
        }

        goal.setCurrentStreak(current);
        goal.setLongestStreak(Math.max(longest, current));
    }

    @Transactional
    public Goal incrementProgress(Long id, BigDecimal delta, LocalDate logDate, String notes) {
        Long firmId = requireActiveFirm();
        Goal existing = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));

        BigDecimal effDelta = delta != null ? delta : BigDecimal.ONE;
        BigDecimal current = existing.getCurrentValue() != null ? existing.getCurrentValue() : BigDecimal.ZERO;
        BigDecimal next = current.add(effDelta);
        if (next.compareTo(BigDecimal.ZERO) < 0) next = BigDecimal.ZERO;
        existing.setCurrentValue(next);

        if (existing.getTargetValue() != null && existing.getTargetValue().compareTo(BigDecimal.ZERO) > 0) {
            if (next.compareTo(existing.getTargetValue()) >= 0) {
                existing.setStatus("ACHIEVED");
            } else if ("ACHIEVED".equalsIgnoreCase(existing.getStatus())) {
                existing.setStatus("ACTIVE");
            }
        }

        Goal saved = goalRepository.save(existing);
        goalLogRepository.save(GoalLog.builder()
                .firmId(firmId)
                .goalId(saved.getId())
                .actionType("INCREMENT")
                .deltaValue(effDelta)
                .resultingValue(next)
                .logDate(logDate != null ? logDate : LocalDate.now())
                .notes(notes != null && !notes.isBlank() ? notes.trim() : "Progress Updated")
                .build());
        return saved;
    }

    @Transactional
    public Goal resetQuitHabit(Long id, LocalDate resetDate, String notes) {
        Long firmId = requireActiveFirm();
        Goal existing = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));
        LocalDate effDate = resetDate != null ? resetDate : LocalDate.now();
        existing.setStartDate(effDate);
        existing.setCurrentStreak(0);
        existing.setStatus("ACTIVE");
        Goal saved = goalRepository.save(existing);
        goalLogRepository.save(GoalLog.builder()
                .firmId(firmId)
                .goalId(saved.getId())
                .actionType("RESET")
                .deltaValue(BigDecimal.ZERO)
                .resultingValue(BigDecimal.ZERO)
                .logDate(effDate)
                .notes(notes != null && !notes.isBlank() ? notes.trim() : "Quit Habit Reset")
                .build());
        return saved;
    }

    public Map<String, Object> getGoalTimeline(Long id) {
        Long firmId = requireActiveFirm();
        Goal goal = goalRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Goal not found"));
        List<GoalLog> logs = goalLogRepository.findByGoalIdAndFirmIdOrderByLogDateAscCreatedAtAsc(id, firmId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("goalId", goal.getId());
        result.put("title", goal.getTitle());
        result.put("goalType", goal.getGoalType());
        result.put("frequency", goal.getFrequency());
        result.put("daysOfWeek", goal.getDaysOfWeek());
        result.put("currentStreak", goal.getCurrentStreak());
        result.put("longestStreak", goal.getLongestStreak());
        result.put("logs", logs);
        return result;
    }
}
