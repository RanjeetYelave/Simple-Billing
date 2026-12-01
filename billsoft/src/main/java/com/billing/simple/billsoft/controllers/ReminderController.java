package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.Reminder;
import com.billing.simple.billsoft.service.ReminderService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/reminders")
public class ReminderController {
    private final ReminderService reminderService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.service.UowTrackingService uowTrackingService;

    public ReminderController(ReminderService reminderService) {
        this.reminderService = reminderService;
    }

    @GetMapping
    public List<Reminder> listAll(@RequestParam(value = "firmId", required = false) Long firmId,
                                  @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null) {
            return reminderService.getByFirm(authoritativeFirmId);
        }
        return java.util.Collections.emptyList();
    }

    @GetMapping("/firm/{firmId}")
    public List<Reminder> listByFirm(@PathVariable Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId == null || !authoritativeFirmId.equals(firmId)) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException("Cross-firm access prohibited");
        }
        return reminderService.getByFirm(firmId);
    }

    @GetMapping("/firm/{firmId}/active")
    public List<Reminder> listActiveByFirm(@PathVariable Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId == null || !authoritativeFirmId.equals(firmId)) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException("Cross-firm access prohibited");
        }
        return reminderService.getActiveByFirm(firmId);
    }

    @PostMapping
    public Reminder create(@RequestBody Reminder reminder) {
        Reminder saved = reminderService.create(reminder);
        if (uowTrackingService != null && saved != null) {
            uowTrackingService.recordCompletedOperation("REMINDER_CREATE", saved.getFirmId(),
                    com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
                    "REMINDER", String.valueOf(saved.getId()), null);
        }
        return saved;
    }

    @PutMapping("/{id}")
    public Reminder update(@PathVariable Long id, @RequestBody Reminder reminder) {
        return reminderService.update(id, reminder);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        boolean deleted = reminderService.delete(id);
        return deleted ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    @RequestMapping(value = "/{id}/done", method = {RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.POST})
    public Reminder markDone(@PathVariable Long id) {
        return reminderService.markDone(id);
    }
}
