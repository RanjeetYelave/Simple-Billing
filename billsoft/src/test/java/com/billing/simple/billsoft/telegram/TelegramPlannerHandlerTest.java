package com.billing.simple.billsoft.telegram;

import com.billing.simple.billsoft.entities.Goal;
import com.billing.simple.billsoft.entities.GoalType;
import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerRecurringRule;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.entities.Reminder;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.service.GoalService;
import com.billing.simple.billsoft.service.NoteService;
import com.billing.simple.billsoft.service.PlannerMoneyService;
import com.billing.simple.billsoft.service.ReminderService;
import com.billing.simple.billsoft.telegram.client.TelegramApiClient;
import com.billing.simple.billsoft.telegram.service.TelegramPlannerHandler;
import com.billing.simple.billsoft.telegram.service.TelegramPlannerNlpParser;
import com.billing.simple.billsoft.telegram.service.TelegramSecurityManager;
import com.billing.simple.billsoft.telegram.service.TelegramSessionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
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

    @Test
    void nlpParser_recognizesPlannerIntents() {
        TelegramPlannerNlpParser parser = new TelegramPlannerNlpParser();

        var exp = parser.parse("spent 450 from Cash on Lunch");
        assertNotNull(exp);
        assertEquals(TelegramPlannerNlpParser.Intent.EXPENSE, exp.intent);
        assertEquals(new BigDecimal("450"), exp.amount);
        assertEquals("Cash", exp.accountHint);
        assertEquals("Lunch", exp.category);
        assertTrue(exp.needsConfirmation);

        var inc = parser.parse("received 25000 Salary into HDFC");
        assertNotNull(inc);
        assertEquals(TelegramPlannerNlpParser.Intent.INCOME, inc.intent);
        assertEquals(new BigDecimal("25000"), inc.amount);
        assertEquals("HDFC", inc.accountHint);
        assertTrue(inc.needsConfirmation);

        var trf = parser.parse("transfer 5000 from HDFC to Cash");
        assertNotNull(trf);
        assertEquals(TelegramPlannerNlpParser.Intent.TRANSFER, trf.intent);
        assertEquals("HDFC", trf.accountHint);
        assertEquals("Cash", trf.toAccountHint);
        assertTrue(trf.needsConfirmation);

        var bal = parser.parse("what is my HDFC balance?");
        assertNotNull(bal);
        assertEquals(TelegramPlannerNlpParser.Intent.BALANCE_QUERY, bal.intent);
        assertFalse(bal.needsConfirmation);

        var task = parser.parse("create task to file GST return tomorrow");
        assertNotNull(task);
        assertEquals(TelegramPlannerNlpParser.Intent.CREATE_TASK, task.intent);
        assertEquals("file GST return", task.title);
        assertEquals(LocalDate.now().plusDays(1), task.dueDate);
        assertFalse(task.needsConfirmation);
    }

    @Test
    void callback_monthlySummaryAndRecurringActionsWork() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 1L)).thenReturn(true);
        when(moneyService.getMoneySummary(eq(1L), any(LocalDate.class), any(LocalDate.class))).thenReturn(Map.of(
                "from", LocalDate.now().withDayOfMonth(1),
                "to", LocalDate.now(),
                "totalBalance", new BigDecimal("50000.00"),
                "moneyIn", new BigDecimal("80000.00"),
                "moneyOut", new BigDecimal("30000.00"),
                "netCashflow", new BigDecimal("50000.00"),
                "transactionCount", 12,
                "expenseByCategory", Map.of("Rent", new BigDecimal("15000.00"))
        ));

        assertTrue(handler.handleCallback(500L, 101L, 1L, "PL_MON_SUM", "tok"));
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Monthly Money Summary"), eq("Markdown"), isNull());

        PlannerRecurringRule paused = new PlannerRecurringRule();
        paused.setId(44L);
        paused.setTitle("Office Rent");
        paused.setPaused(true);
        when(moneyService.setRecurringPaused(44L, true)).thenReturn(paused);
        assertTrue(handler.handleCallback(500L, 101L, 1L, "PL_MON_REC_PAUSE|44|true", "tok"));
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Paused"), eq("Markdown"), isNull());
    }

    @Test
    void stateInput_invalidInputPreservesStateForRetry() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 1L)).thenReturn(true);

        boolean handled = handler.handleStateInput(500L, 101L, 1L, "PL_AWAITING_INCOME", "not-a-number", "tok");

        assertTrue(handled);
        verify(sessionManager, never()).clearSessionState(500L);
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Invalid input"), eq("Markdown"), isNull());
    }

    @Test
    @SuppressWarnings("unchecked")
    void naturalLanguage_financialWriteRequiresConfirmationAndExecutesOnConfirm() throws Exception {
        when(securityManager.isFirmAuthorized(101L, 1L)).thenReturn(true);
        PlannerAccount cash = new PlannerAccount();
        cash.setId(5L);
        cash.setName("Cash");
        when(moneyService.listAccounts(1L, false)).thenReturn(List.of(cash));
        PlannerTransaction saved = new PlannerTransaction();
        saved.setId(88L);
        saved.setTitle("Lunch");
        saved.setAmount(new BigDecimal("450"));
        when(moneyService.createTransaction(any(PlannerTransaction.class))).thenReturn(saved);

        boolean handled = handler.tryHandleNaturalLanguage(500L, 101L, 1L, "spent 450 from Cash on Lunch", "tok");
        assertTrue(handled);
        verifyNoInteractions(moneyService);

        ArgumentCaptor<Map<String, Object>> kbCaptor = ArgumentCaptor.forClass(Map.class);
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Confirm Action"), eq("Markdown"), kbCaptor.capture());
        List<List<Map<String, Object>>> rows = (List<List<Map<String, Object>>>) kbCaptor.getValue().get("inline_keyboard");
        String confirmCallback = (String) rows.get(0).get(0).get("callback_data");

        assertTrue(handler.handleCallback(500L, 101L, 1L, confirmCallback, "tok"));
        verify(moneyService).createTransaction(any(PlannerTransaction.class));
        verify(apiClient).sendMessage(eq("tok"), eq(500L), contains("Expense recorded"), eq("Markdown"), isNull());
    }
}
