package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.Reminder;
import com.billing.simple.billsoft.repo.CustomerRepository;
import com.billing.simple.billsoft.repo.ReminderRepository;
import com.billing.simple.billsoft.security.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReminderServiceKanbanTest {

    @Mock private ReminderRepository reminderRepository;
    @Mock private CustomerRepository customerRepository;

    private ReminderService service;

    @BeforeEach
    void setUp() {
        TenantContext.setCurrentFirmId(1L);
        service = new ReminderService(reminderRepository, customerRepository);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void supportsFourKanbanStatusesPriorityOrderingArchiveAndConsecutiveMoves() {
        when(reminderRepository.save(any(Reminder.class))).thenAnswer(inv -> {
            Reminder r = inv.getArgument(0);
            if (r.getId() == null) r.setId(10L);
            return r;
        });

        Reminder created = service.create(Reminder.builder()
                .title("API Integration")
                .type("task")
                .status("BACKLOG")
                .priority("URGENT")
                .sortOrder(3)
                .build());

        assertEquals("BACKLOG", created.getStatus());
        assertEquals("URGENT", created.getPriority());
        assertEquals(3, created.getSortOrder());
        assertFalse(created.isCompleted());

        when(reminderRepository.findByIdAndFirmId(10L, 1L)).thenReturn(Optional.of(created));

        Reminder toDo = service.moveTask(10L, "TODO", 1);
        assertEquals("TO_DO", toDo.getStatus());
        assertEquals(1, toDo.getSortOrder());

        Reminder inProg = service.moveTask(10L, "IN_PROGRESS", 0);
        assertEquals("IN_PROGRESS", inProg.getStatus());
        assertEquals(50, inProg.getProgress());

        Reminder done = service.moveTask(10L, "DONE", 0);
        assertEquals("DONE", done.getStatus());
        assertTrue(done.isCompleted());
        assertNotNull(done.getCompletedAt());

        Reminder archived = service.setArchived(10L, true);
        assertTrue(archived.isArchived());
    }
}
