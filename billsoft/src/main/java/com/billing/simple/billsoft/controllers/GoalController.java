package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.Goal;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import com.billing.simple.billsoft.service.GoalService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/goals")
public class GoalController {
    private final GoalService service;

    public GoalController(GoalService service) {
        this.service = service;
    }

    @GetMapping
    public List<Goal> listByFirm(@RequestParam(required = false) Long firmId) {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId != null && firmId != null && !authFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        return service.getGoalsByFirm(authFirmId != null ? authFirmId : firmId);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Goal> getById(@PathVariable Long id) {
        Goal g = service.getGoalById(id, TenantContext.getCurrentFirmId());
        return g != null ? ResponseEntity.ok(g) : ResponseEntity.notFound().build();
    }

    @PostMapping
    public Goal create(@RequestBody Goal goal) {
        return service.createGoal(goal);
    }

    @PutMapping("/{id}")
    public Goal update(@PathVariable Long id, @RequestBody Goal goal) {
        return service.updateGoal(id, goal);
    }

    @PostMapping("/{id}/pause")
    public Goal pause(@PathVariable Long id, @RequestParam(defaultValue = "true") boolean paused) {
        return service.setPaused(id, paused);
    }

    @PostMapping("/{id}/archive")
    public Goal archive(@PathVariable Long id, @RequestParam(defaultValue = "true") boolean archived) {
        return service.setArchived(id, archived);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        return service.deleteGoal(id) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    @PostMapping("/{id}/check-in")
    public Goal checkIn(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> payload) {
        LocalDate date = null;
        String notes = null;
        if (payload != null) {
            if (payload.get("date") != null && !payload.get("date").toString().isBlank()) {
                date = LocalDate.parse(payload.get("date").toString());
            } else if (payload.get("logDate") != null && !payload.get("logDate").toString().isBlank()) {
                date = LocalDate.parse(payload.get("logDate").toString());
            }
            if (payload.get("notes") != null) {
                notes = payload.get("notes").toString();
            }
        }
        return service.checkInHabit(id, date, notes);
    }

    @PostMapping("/{id}/increment")
    public Goal increment(
            @PathVariable Long id,
            @RequestParam(required = false) BigDecimal delta,
            @RequestBody(required = false) Map<String, Object> payload) {
        BigDecimal effectiveDelta = delta;
        LocalDate logDate = null;
        String notes = null;
        if (payload != null) {
            if (payload.get("delta") != null) {
                effectiveDelta = new BigDecimal(payload.get("delta").toString());
            }
            if (payload.get("logDate") != null && !payload.get("logDate").toString().isBlank()) {
                logDate = LocalDate.parse(payload.get("logDate").toString());
            }
            if (payload.get("notes") != null) {
                notes = payload.get("notes").toString();
            }
        }
        return service.incrementProgress(id, effectiveDelta, logDate, notes);
    }

    @PostMapping("/{id}/reset")
    public Goal reset(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> payload) {
        LocalDate resetDate = null;
        String notes = null;
        if (payload != null) {
            if (payload.get("resetDate") != null && !payload.get("resetDate").toString().isBlank()) {
                resetDate = LocalDate.parse(payload.get("resetDate").toString());
            }
            if (payload.get("notes") != null) {
                notes = payload.get("notes").toString();
            }
        }
        return service.resetQuitHabit(id, resetDate, notes);
    }

    @GetMapping("/{id}/timeline")
    public Map<String, Object> getTimeline(@PathVariable Long id) {
        return service.getGoalTimeline(id);
    }
}
