package com.billing.simple.billsoft.telegram;

import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.entities.Reminder;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.service.GoalService;
import com.billing.simple.billsoft.service.NoteService;
import com.billing.simple.billsoft.service.PlannerMoneyService;
import com.billing.simple.billsoft.service.ReminderService;
import com.billing.simple.billsoft.telegram.client.TelegramApiClient;
import com.billing.simple.billsoft.telegram.service.TelegramPlannerHandler;
import com.billing.simple.billsoft.telegram.service.TelegramSecurityManager;
import com.billing.simple.billsoft.telegram.service.TelegramSessionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TelegramPlannerHandlerTest {

    @Mock private TelegramApiClient apiClient;
    @Mock private TelegramSecurityManager securityManager;
    @Mock private TelegramSessionManager sessionManager;
    @Mock private ReminderService reminderService;
    @Mock private PlannerMoneyService moneyService;
    @Mock private GoalService goalService;
    @Mock private NoteService noteService;

    @InjectMocks
    private TelegramPlannerHandler handler;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void callback_deniesUnauthorizedFirmAccess() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 2L)).thenReturn(false);

        boolean handled = handler.handleCallback(500L, 101L, 2L, "PL_MONEY", "tok");

        assertTrue(handled);
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Firm Financial Access Denied"), eq("Markdown"), isNull());
        verifyNoInteractions(reminderService, moneyService, goalService, noteService);
    }

    @Test
    void callback_listsTasksWhenAuthorized() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 1L)).thenReturn(true);
        Reminder r = new Reminder();
        r.setId(11L);
        r.setTitle("Call Vendor");
        r.setStatus("TO_DO");
        r.setPriority("HIGH");
        when(reminderService.getActiveByFirm(1L)).thenReturn(List.of(r));

        boolean handled = handler.handleCallback(500L, 101L, 1L, "PL_TASK_LIST", "tok");

        assertTrue(handled);
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Call Vendor"), eq("Markdown"), any(Map.class));
        assertNull(TenantContext.getCurrentFirmId());
    }

    @Test
    void stateInput_createsIncomeAndClearsTenantContext() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 3L)).thenReturn(true);
        PlannerAccount cash = new PlannerAccount();
        cash.setId(7L);
        cash.setName("Cash");
        when(moneyService.listAccounts(3L, false)).thenReturn(List.of(cash));
        PlannerTransaction created = new PlannerTransaction();
        created.setId(99L);
        created.setTitle("Client Payment");
        created.setAmount(new BigDecimal("2500"));
        when(moneyService.createTransaction(any(PlannerTransaction.class))).thenReturn(created);

        boolean handled = handler.handleStateInput(500L, 101L, 3L, "PL_AWAITING_INCOME", "2500 Client Payment", "tok");

        assertTrue(handled);
        verify(sessionManager).clearSessionState(500L);
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Income recorded"), eq("Markdown"), isNull());
        assertNull(TenantContext.getCurrentFirmId());
    }

    @Test
    void callback_deniesUnauthorizedFirmAccessForTasksAndNotes() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 2L)).thenReturn(false);

        assertTrue(handler.handleCallback(500L, 101L, 2L, "PL_TASK_LIST", "tok"));
        assertTrue(handler.handleCallback(500L, 101L, 2L, "PL_NOTE_LIST", "tok"));
        assertTrue(handler.handleCallback(500L, 101L, 2L, "PL_GOALS", "tok"));
        verify(apiClient, times(3)).sendMessage(eq("tok"), eq(500L), contains("Firm Financial Access Denied"), eq("Markdown"), isNull());
        verifyNoInteractions(reminderService, moneyService, goalService, noteService);
    }

    @Test
    void callback_togglesPlannerAlerts() throws Exception {
        when(securityManager.togglePlannerNotifications(101L)).thenReturn(true);

        boolean handled = handler.handleCallback(500L, 101L, 1L, "PL_ALERTS_TOGGLE", "tok");

        assertTrue(handled);
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("alerts enabled"), isNull(), isNull());
    }
}
