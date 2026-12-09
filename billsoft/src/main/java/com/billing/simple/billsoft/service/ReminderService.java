package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.NotificationStatus;
import com.billing.simple.billsoft.entities.Reminder;
import com.billing.simple.billsoft.repo.CustomerRepository;
import com.billing.simple.billsoft.repo.ReminderRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@Service
public class ReminderService {
    private static final Set<String> VALID_STATUSES = Set.of("BACKLOG", "TO_DO", "IN_PROGRESS", "DONE");
    private static final Set<String> VALID_PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "URGENT");

    private final ReminderRepository reminderRepository;
    private final CustomerRepository customerRepository;

    @Autowired(required = false)
    @Lazy
    private NotificationService notificationService;

    public ReminderService(ReminderRepository reminderRepository, CustomerRepository customerRepository) {
        this.reminderRepository = reminderRepository;
        this.customerRepository = customerRepository;
    }

    private Long requireFirmId(Long explicitFirmId) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && explicitFirmId != null && !authoritativeFirmId.equals(explicitFirmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long target = authoritativeFirmId != null ? authoritativeFirmId : explicitFirmId;
        if (target == null || target <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return target;
    }

    private Long requireActiveFirm() {
        Long firmId = TenantContext.getCurrentFirmId();
        if (firmId == null || firmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return firmId;
    }

    public static String normalizeStatus(String status, boolean completed) {
        if (completed) return "DONE";
        if (status == null || status.isBlank()) return "TO_DO";
        String up = status.trim().toUpperCase();
        if ("TODO".equals(up)) return "TO_DO";
        if (!VALID_STATUSES.contains(up)) {
            throw new IllegalArgumentException("Invalid task status: " + status);
        }
        return up;
    }

    public static String normalizePriority(String priority) {
        if (priority == null || priority.isBlank()) return "MEDIUM";
        String up = priority.trim().toUpperCase();
        if (!VALID_PRIORITIES.contains(up)) {
            throw new IllegalArgumentException("Invalid task priority: " + priority);
        }
        return up;
    }

    public List<Reminder> getByFirm(Long firmId) {
        Long target = requireFirmId(firmId);
        return reminderRepository.findByFirmIdOrderBySortOrderAscCreatedAtDesc(target);
    }

    public List<Reminder> getActiveByFirm(Long firmId) {
        Long target = requireFirmId(firmId);
        return reminderRepository.findByFirmIdAndCompletedFalse(target);
    }

    @Transactional
    public Reminder create(Reminder reminder) {
        Long firmId = requireActiveFirm();
        if (reminder.getFirmId() != null && !firmId.equals(reminder.getFirmId())) {
            throw new TenantSecurityException("Cross-firm reminder creation prohibited");
        }
        reminder.setFirmId(firmId);

        if (reminder.getTitle() == null || reminder.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Title is required");
        }
        reminder.setTitle(reminder.getTitle().trim());

        if (reminder.getCustomerId() != null) {
            if (!customerRepository.existsByIdAndFirmId(reminder.getCustomerId(), firmId)) {
                throw new TenantSecurityException("Referenced customer does not belong to the current firm");
            }
        }

        String normStatus = normalizeStatus(reminder.getStatus(), reminder.isCompleted());
        reminder.setStatus(normStatus);
        reminder.setCompleted("DONE".equals(normStatus));
        reminder.setProgress("DONE".equals(normStatus) ? 100 : ("IN_PROGRESS".equals(normStatus) ? 50 : 0));
        if (reminder.isCompleted() && reminder.getCompletedAt() == null) {
            reminder.setCompletedAt(LocalDateTime.now());
        }
        reminder.setPriority(normalizePriority(reminder.getPriority()));
        if (reminder.getType() == null || reminder.getType().isBlank()) {
            reminder.setType("task");
        }
        if (reminder.getSortOrder() == null) {
            reminder.setSortOrder(0);
        }
        return reminderRepository.save(reminder);
    }

    @Transactional
    public Reminder update(Long id, Reminder updated) {
        Long firmId = requireActiveFirm();
        if (updated.getFirmId() != null && !firmId.equals(updated.getFirmId())) {
            throw new TenantSecurityException("Cross-firm reminder update prohibited");
        }
        Reminder r = reminderRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Reminder not found"));

        if (updated.getTitle() == null || updated.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Title is required");
        }

        if (updated.getCustomerId() != null) {
            if (!customerRepository.existsByIdAndFirmId(updated.getCustomerId(), firmId)) {
                throw new TenantSecurityException("Referenced customer does not belong to the current firm");
            }
            r.setCustomerId(updated.getCustomerId());
        } else {
            r.setCustomerId(null);
        }

        r.setTitle(updated.getTitle().trim());
        r.setNote(updated.getNote());
        if (updated.getDueDate() != null && !updated.getDueDate().equals(r.getDueDate())) {
            r.setInboxNotified(false);
        }
        r.setDueDate(updated.getDueDate());

        String normStatus = normalizeStatus(updated.getStatus(), updated.isCompleted());
        boolean wasCompleted = r.isCompleted();
        boolean nowCompleted = "DONE".equals(normStatus);
        if (!nowCompleted && wasCompleted) {
            r.setInboxNotified(false);
        }

        r.setStatus(normStatus);
        r.setCompleted(nowCompleted);
        r.setProgress(nowCompleted ? 100 : ("IN_PROGRESS".equals(normStatus) ? 50 : 0));
        if (nowCompleted && r.getCompletedAt() == null) {
            r.setCompletedAt(LocalDateTime.now());
        } else if (!nowCompleted) {
            r.setCompletedAt(null);
        }

        if (updated.getType() != null && !updated.getType().isBlank()) {
            r.setType(updated.getType());
        }
        r.setTags(updated.getTags());
        r.setPriority(normalizePriority(updated.getPriority() != null ? updated.getPriority() : r.getPriority()));
        if (updated.getSortOrder() != null) {
            r.setSortOrder(updated.getSortOrder());
        }
        r.setArchived(updated.isArchived());

        Reminder saved = reminderRepository.save(r);
        if (nowCompleted && notificationService != null && saved.getId() != null) {
            String typeStr = "task".equalsIgnoreCase(saved.getType()) ? "task" : "reminder";
            notificationService.resolveByEventKey(firmId, "planner:" + typeStr + ":" + saved.getId(), NotificationStatus.ACTIONED);
        }
        return saved;
    }

    @Transactional
    public Reminder moveTask(Long id, String status, Integer sortOrder) {
        Long firmId = requireActiveFirm();
        Reminder r = reminderRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found"));

        String normStatus = normalizeStatus(status, false);
        boolean nowCompleted = "DONE".equals(normStatus);
        if (!nowCompleted && r.isCompleted()) {
            r.setInboxNotified(false);
        }
        r.setStatus(normStatus);
        r.setCompleted(nowCompleted);
        r.setProgress(nowCompleted ? 100 : ("IN_PROGRESS".equals(normStatus) ? 50 : 0));
        r.setCompletedAt(nowCompleted ? (r.getCompletedAt() != null ? r.getCompletedAt() : LocalDateTime.now()) : null);
        if (sortOrder != null) {
            r.setSortOrder(sortOrder);
        }
        Reminder saved = reminderRepository.save(r);
        if (nowCompleted && notificationService != null && saved.getId() != null) {
            String typeStr = "task".equalsIgnoreCase(saved.getType()) ? "task" : "reminder";
            notificationService.resolveByEventKey(firmId, "planner:" + typeStr + ":" + saved.getId(), NotificationStatus.ACTIONED);
        }
        return saved;
    }

    @Transactional
    public Reminder setArchived(Long id, boolean archived) {
        Long firmId = requireActiveFirm();
        Reminder r = reminderRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found"));
        r.setArchived(archived);
        return reminderRepository.save(r);
    }

    @Transactional
    public boolean delete(Long id) {
        Long firmId = requireActiveFirm();
        java.util.Optional<Reminder> existing = reminderRepository.findByIdAndFirmId(id, firmId);
        if (existing.isEmpty()) {
            return false;
        }
        Reminder r = existing.get();
        reminderRepository.deleteByIdAndFirmId(id, firmId);
        if (notificationService != null && r.getId() != null) {
            String typeStr = "task".equalsIgnoreCase(r.getType()) ? "task" : "reminder";
            notificationService.resolveByEventKey(firmId, "planner:" + typeStr + ":" + r.getId(), NotificationStatus.DISMISSED);
        }
        return true;
    }

    @Transactional
    public Reminder markDone(Long id) {
        Long firmId = requireActiveFirm();
        return markDoneInternal(id, firmId);
    }

    /**
     * Explicit firm-scoped internal method for NotificationService / background callers.
     */
    @Transactional
    public Reminder markDoneInternal(Long id, Long firmId) {
        if (firmId == null || firmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        Reminder r = reminderRepository.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Reminder not found"));
        r.setCompleted(true);
        r.setCompletedAt(LocalDateTime.now());
        r.setStatus("DONE");
        r.setProgress(100);
        Reminder saved = reminderRepository.save(r);
        if (notificationService != null && saved.getId() != null) {
            String typeStr = "task".equalsIgnoreCase(saved.getType()) ? "task" : "reminder";
            notificationService.resolveByEventKey(firmId, "planner:" + typeStr + ":" + saved.getId(), NotificationStatus.ACTIONED);
        }
        return saved;
    }
}
