package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.Goal;
import com.billing.simple.billsoft.entities.GoalLog;
import com.billing.simple.billsoft.entities.GoalType;
import com.billing.simple.billsoft.repo.GoalLogRepository;
import com.billing.simple.billsoft.repo.GoalRepository;
import com.billing.simple.billsoft.security.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GoalServiceTest {

    @Mock
    private GoalRepository goalRepository;

    @Mock
    private GoalLogRepository goalLogRepository;

    private GoalService goalService;

    @BeforeEach
    void setUp() {
        TenantContext.setCurrentFirmId(1L);
        goalService = new GoalService(goalRepository, goalLogRepository);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void testGoalProgressAndCompletion() {
        Goal goal = Goal.builder()
                .id(1L).firmId(1L).title("Read 12 Books").goalType(GoalType.GOAL)
                .targetValue(BigDecimal.valueOf(12)).currentValue(BigDecimal.ZERO).status("ACTIVE")
                .build();
        when(goalRepository.findByIdAndFirmId(1L, 1L)).thenReturn(Optional.of(goal));
        when(goalRepository.save(any(Goal.class))).thenAnswer(inv -> inv.getArgument(0));
        when(goalLogRepository.save(any(GoalLog.class))).thenAnswer(inv -> inv.getArgument(0));

        Goal updated = goalService.incrementProgress(1L, BigDecimal.valueOf(12), LocalDate.now(), "Finished all 12");
        assertEquals(BigDecimal.valueOf(12), updated.getCurrentValue());
        assertEquals("ACHIEVED", updated.getStatus());
    }

    @Test
    void testWeekdayHabitScheduleSkipsWeekendsAndSupportsBackdatedCheckIn() {
        // Find a Monday-Wednesday window
        LocalDate monday = LocalDate.now().minusDays(7);
        while (monday.getDayOfWeek() != DayOfWeek.MONDAY) {
            monday = monday.minusDays(1);
        }
        LocalDate fridayBefore = monday.minusDays(3); // Friday before that weekend

        Goal habit = Goal.builder()
                .id(2L).firmId(1L).title("Exercise").goalType(GoalType.HABIT)
                .frequency("WEEKDAYS").startDate(fridayBefore).status("ACTIVE")
                .currentStreak(0).longestStreak(0)
                .build();

        List<GoalLog> logs = new ArrayList<>();
        logs.add(GoalLog.builder().firmId(1L).goalId(2L).actionType("CHECK_IN").logDate(fridayBefore).build());

        when(goalRepository.findByIdAndFirmId(2L, 1L)).thenReturn(Optional.of(habit));
        when(goalRepository.save(any(Goal.class))).thenAnswer(inv -> inv.getArgument(0));
        when(goalLogRepository.findByGoalIdAndFirmIdOrderByLogDateAscCreatedAtAsc(2L, 1L)).thenAnswer(inv -> logs);
        when(goalLogRepository.save(any(GoalLog.class))).thenAnswer(inv -> {
            GoalLog l = inv.getArgument(0);
            logs.add(l);
            return l;
        });

        // Backdated check-in on Monday -> Friday + Monday across Sat/Sun = streak of 2
        Goal afterMon = goalService.checkInHabit(2L, monday, "Backdated Monday");
        assertTrue(afterMon.getLongestStreak() >= 2);
        assertEquals(monday, afterMon.getLastCheckInDate());
    }

    @Test
    void testCustomDaysScheduleRecognition() {
        Goal custom = Goal.builder()
                .goalType(GoalType.HABIT).frequency("CUSTOM_DAYS").daysOfWeek("MON,WED,FRI").build();
        LocalDate mon = LocalDate.of(2026, 12, 7); // Monday
        LocalDate tue = LocalDate.of(2026, 12, 8); // Tuesday
        LocalDate wed = LocalDate.of(2026, 12, 9); // Wednesday
        assertTrue(GoalService.isScheduledOn(custom, mon));
        assertFalse(GoalService.isScheduledOn(custom, tue));
        assertTrue(GoalService.isScheduledOn(custom, wed));
    }

    @Test
    void testQuitHabitReset() {
        Goal quit = Goal.builder()
                .id(3L).firmId(1L).title("No Junk Food").goalType(GoalType.QUIT_HABIT)
                .startDate(LocalDate.now().minusDays(10)).currentStreak(10).status("ACTIVE")
                .build();
        when(goalRepository.findByIdAndFirmId(3L, 1L)).thenReturn(Optional.of(quit));
        when(goalRepository.save(any(Goal.class))).thenAnswer(inv -> inv.getArgument(0));
        when(goalLogRepository.save(any(GoalLog.class))).thenAnswer(inv -> inv.getArgument(0));

        Goal reset = goalService.resetQuitHabit(3L, LocalDate.now(), "Slip up");
        assertEquals(0, reset.getCurrentStreak());
        assertEquals(LocalDate.now(), reset.getStartDate());
    }
}
