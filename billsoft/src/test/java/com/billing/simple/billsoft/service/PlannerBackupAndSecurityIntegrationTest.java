package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.BillsoftApplication;
import com.billing.simple.billsoft.controllers.FeatureLockController;
import com.billing.simple.billsoft.dto.BackupDTO;
import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.repo.*;
import com.billing.simple.billsoft.security.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = BillsoftApplication.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
class PlannerBackupAndSecurityIntegrationTest {

    @Autowired private BackupService backupService;
    @Autowired private PlannerMoneyService moneyService;
    @Autowired private GoalService goalService;
    @Autowired private ReminderService reminderService;
    @Autowired private NoteService noteService;
    @Autowired private FirmDetailsRepository firmRepo;
    @Autowired private CustomerRepository customerRepo;
    @Autowired private PlannerAccountRepository accountRepo;
    @Autowired private PlannerTransactionRepository txnRepo;
    @Autowired private PlannerRecurringRuleRepository recurringRepo;
    @Autowired private PlannerAccountValuationRepository valRepo;
    @Autowired private GoalRepository goalRepo;
    @Autowired private GoalLogRepository goalLogRepo;
    @Autowired private ReminderRepository reminderRepo;
    @Autowired private NoteRepository noteRepo;
    @Autowired private AppConfigRepository appConfigRepo;
    @Autowired private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        backupService.factoryReset();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void fullPlannerAndBusinessBackupRestoreAndFactoryReset() {
        FirmDetails firm = new FirmDetails();
        firm.setFirmName("Backup Acceptance Firm");
        firm.setGstin("27TESTF1234A1Z5");
        firm = firmRepo.save(firm);
        Long fid = firm.getId();
        TenantContext.setCurrentFirmId(fid);

        Customer cust = new Customer();
        cust.setFirmId(fid);
        cust.setName("Ramesh Traders");
        cust.setPhone("9876543210");
        cust = customerRepo.save(cust);

        // 1. Accounts
        PlannerAccount bank = moneyService.createAccount(PlannerAccount.builder()
                .name("HDFC").accountType("BANK").openingBalance(new BigDecimal("10000.00")).build());
        PlannerAccount cash = moneyService.createAccount(PlannerAccount.builder()
                .name("Cash").accountType("CASH").openingBalance(new BigDecimal("2000.00")).build());

        // 2. Income, Expense, Transfer + Valuation
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("INCOME").title("Consulting").amount(new BigDecimal("5000.00"))
                .category("Fees").transactionDate(LocalDate.now()).accountId(bank.getId()).build());
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("EXPENSE").title("Lunch").amount(new BigDecimal("250.00"))
                .category("Food").transactionDate(LocalDate.now()).accountId(cash.getId()).build());
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("ATM").amount(new BigDecimal("1000.00"))
                .transactionDate(LocalDate.now()).accountId(bank.getId()).transferAccountId(cash.getId()).build());
        moneyService.recordValuation(bank.getId(), new BigDecimal("14000.00"), LocalDate.now(), "Bank stmt");

        // 3. Recurring rule (generates 1 occurrence today)
        moneyService.createRecurringRule(PlannerRecurringRule.builder()
                .title("Internet").type("EXPENSE").amount(new BigDecimal("800.00"))
                .category("Utilities").accountId(bank.getId())
                .startDate(LocalDate.now()).frequency("MONTHLY").build());

        // 4. Goals, Habits & Check-in History
        Goal habit = goalService.createGoal(Goal.builder()
                .title("Exercise").goalType(GoalType.HABIT).frequency("WEEKDAYS").build());
        goalService.checkInHabit(habit.getId(), LocalDate.now(), "Done");

        // 5. Tasks with status, priority, ordering + Notes
        reminderService.create(Reminder.builder()
                .title("Deploy v2").type("task").status("IN_PROGRESS").priority("HIGH").sortOrder(2)
                .customerId(cust.getId()).build());
        noteService.create(Note.builder()
                .title("SOP").content("# Checklist\n- [x] Verify").tags("ops").customerId(cust.getId()).build());

        // Expected balances: HDFC = 10000 + 5000 - 1000 - 800 = 13200; Cash = 2000 - 250 + 1000 = 2750
        assertEquals(new BigDecimal("13200.00"), accountRepo.findById(bank.getId()).orElseThrow().getCalculatedBalance());
        assertEquals(new BigDecimal("2750.00"), accountRepo.findById(cash.getId()).orElseThrow().getCalculatedBalance());

        // Export & Wipe
        BackupDTO backup = backupService.exportData(fid);
        assertEquals("3.0", backup.getMetadata().get("version"));
        assertEquals(2, backup.getPlannerAccounts().size());
        assertEquals(4, backup.getPlannerTransactions().size());
        assertEquals(1, backup.getPlannerRecurringRules().size());
        assertEquals(1, backup.getPlannerAccountValuations().size());

        backupService.factoryReset();
        assertEquals(0, accountRepo.count());
        assertEquals(0, txnRepo.count());
        assertEquals(0, recurringRepo.count());
        assertEquals(0, valRepo.count());
        assertEquals(0, customerRepo.count());

        // Restore into clean DB
        backupService.importData(backup, null, true);

        assertEquals(1, firmRepo.count());
        assertEquals(1, customerRepo.count());
        List<PlannerAccount> restoredAccounts = accountRepo.findAll();
        assertEquals(2, restoredAccounts.size());
        assertEquals(4, txnRepo.count());
        assertEquals(1, recurringRepo.count());
        assertEquals(1, valRepo.count());
        assertEquals(1, goalRepo.count());
        assertTrue(goalLogRepo.count() >= 2);
        List<Reminder> restoredTasks = reminderRepo.findAll();
        assertEquals(1, restoredTasks.size());
        assertEquals("IN_PROGRESS", restoredTasks.get(0).getStatus());
        assertEquals("HIGH", restoredTasks.get(0).getPriority());
        assertEquals(2, restoredTasks.get(0).getSortOrder());
        assertEquals(1, noteRepo.count());
        assertEquals("ops", noteRepo.findAll().get(0).getTags());

        // Verify recomputed balances & no duplicate recurring generation after restore
        PlannerAccount restoredHdfc = restoredAccounts.stream().filter(a -> "HDFC".equals(a.getName())).findFirst().orElseThrow();
        PlannerAccount restoredCash = restoredAccounts.stream().filter(a -> "Cash".equals(a.getName())).findFirst().orElseThrow();
        assertEquals(new BigDecimal("13200.00"), restoredHdfc.getCalculatedBalance());
        assertEquals(new BigDecimal("2750.00"), restoredCash.getCalculatedBalance());
        assertEquals(0, moneyService.processDueRecurringRules(LocalDate.now()));
    }

    @Test
    void featureLockBlocksPlannerApisWhenLocked() throws Exception {
        FirmDetails firm = new FirmDetails();
        firm.setFirmName("Lock Test Firm");
        firm = firmRepo.save(firm);

        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "planner"));

        try {
            mockMvc.perform(get("/api/planner/money/accounts").header("X-Firm-Id", firm.getId()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/reminders").header("X-Firm-Id", firm.getId()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/notes").header("X-Firm-Id", firm.getId()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/goals").header("X-Firm-Id", firm.getId()))
                    .andExpect(status().isForbidden());
        } finally {
            appConfigRepo.deleteById(FeatureLockController.KEY_SETUP_STATE);
            appConfigRepo.deleteById(FeatureLockController.KEY_ENABLED);
            appConfigRepo.deleteById(FeatureLockController.KEY_FEATURES);
        }
    }

    @Test
    void noteServiceRejectsNullFirmContext() {
        TenantContext.clear();
        assertThrows(com.billing.simple.billsoft.security.TenantSecurityException.class, () -> noteService.getAll());
        assertThrows(com.billing.simple.billsoft.security.TenantSecurityException.class, () -> noteService.delete(1L));
    }
}
