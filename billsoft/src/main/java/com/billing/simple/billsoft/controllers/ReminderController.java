package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.Reminder;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import com.billing.simple.billsoft.service.ReminderService;
import com.billing.simple.billsoft.service.UowTrackingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/reminders")
public class ReminderController {
    private final ReminderService reminderService;

    @Autowired(required = false)
    private UowTrackingService uowTrackingService;

    public ReminderController(ReminderService reminderService) {
        this.reminderService = reminderService;
    }

    @GetMapping
    public List<Reminder> listAll() {
        Long firmId = TenantContext.getCurrentFirmId();
        return reminderService.getByFirm(firmId);
    }

    @GetMapping("/firm/{firmId}")
    public List<Reminder> listByFirm(@PathVariable Long firmId) {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId == null || !authFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        return reminderService.getByFirm(authFirmId);
    }

    @GetMapping("/firm/{firmId}/active")
    public List<Reminder> listActiveByFirm(@PathVariable Long firmId) {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId == null || !authFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        return reminderService.getActiveByFirm(authFirmId);
    }

    @PostMapping
    public Reminder create(@RequestBody Reminder reminder) {
        Reminder saved = reminderService.create(reminder);
        if (uowTrackingService != null && saved != null) {
            uowTrackingService.recordCompletedOperation("REMINDER_CREATE", saved.getFirmId(),
                    TenantContext.getCurrentEmployeeId(), "REMINDER", String.valueOf(saved.getId()), null);
        }
        return saved;
    }

    @PutMapping("/{id}")
    public Reminder update(@PathVariable Long id, @RequestBody Reminder reminder) {
        return reminderService.update(id, reminder);
    }

    @PutMapping("/{id}/move")
    public Reminder move(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        String status = payload.get("status") != null ? payload.get("status").toString() : "TO_DO";
        Integer sortOrder = payload.get("sortOrder") != null
                ? Integer.valueOf(payload.get("sortOrder").toString())
                : null;
        return reminderService.moveTask(id, status, sortOrder);
    }

    @PostMapping("/{id}/archive")
    public Reminder archive(@PathVariable Long id, @RequestParam(defaultValue = "true") boolean archived) {
        return reminderService.setArchived(id, archived);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        return reminderService.delete(id) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    @RequestMapping(value = "/{id}/done", method = {RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.POST})
    public Reminder markDone(@PathVariable Long id) {
        return reminderService.markDone(id);
    }
}
