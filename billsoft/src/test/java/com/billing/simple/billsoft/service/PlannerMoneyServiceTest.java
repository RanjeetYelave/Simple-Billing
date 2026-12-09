package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.BillsoftApplication;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerAccountValuation;
import com.billing.simple.billsoft.entities.PlannerRecurringRule;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.repo.PlannerAccountRepository;
import com.billing.simple.billsoft.repo.PlannerTransactionRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = BillsoftApplication.class)
@ActiveProfiles("test")
@Transactional
class PlannerMoneyServiceTest {

    @Autowired private PlannerMoneyService moneyService;
    @Autowired private FirmDetailsRepository firmRepo;
    @Autowired private PlannerAccountRepository accountRepo;
    @Autowired private PlannerTransactionRepository txnRepo;

    private Long firm1Id;
    private Long firm2Id;

    @BeforeEach
    void setUp() {
        FirmDetails f1 = new FirmDetails();
        f1.setFirmName("Money Test Firm 1");
        firm1Id = firmRepo.save(f1).getId();

        FirmDetails f2 = new FirmDetails();
        f2.setFirmName("Money Test Firm 2");
        firm2Id = firmRepo.save(f2).getId();

        TenantContext.setCurrentFirmId(firm1Id);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void incomeExpenseTransferAndValuationBalancesAreExact() {
        PlannerAccount hdfc = moneyService.createAccount(PlannerAccount.builder()
                .name("HDFC Bank").accountType("BANK").openingBalance(new BigDecimal("10000.00")).build());
        PlannerAccount cash = moneyService.createAccount(PlannerAccount.builder()
                .name("Cash Wallet").accountType("CASH").openingBalance(new BigDecimal("1000.00")).build());
        PlannerAccount sip = moneyService.createAccount(PlannerAccount.builder()
                .name("Nifty SIP").accountType("SIP_MF").openingBalance(BigDecimal.ZERO).build());

        // Income +25000 into HDFC
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("INCOME").title("Salary").amount(new BigDecimal("25000.00"))
                .category("Salary").transactionDate(LocalDate.now()).accountId(hdfc.getId()).build());

        // Expense -500 from Cash
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("EXPENSE").title("Groceries").amount(new BigDecimal("500.00"))
                .category("Food").transactionDate(LocalDate.now()).accountId(cash.getId()).build());

        // Transfer 5000 from HDFC -> SIP
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("Monthly SIP").amount(new BigDecimal("5000.00"))
                .transactionDate(LocalDate.now()).accountId(hdfc.getId()).transferAccountId(sip.getId()).build());

        // Manual market valuation on SIP must stay separate from subsequent contribution
        moneyService.recordValuation(sip.getId(), new BigDecimal("5400.00"), LocalDate.now(), "NAV growth");
        moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("Extra SIP").amount(new BigDecimal("1000.00"))
                .transactionDate(LocalDate.now()).accountId(hdfc.getId()).transferAccountId(sip.getId()).build());

        PlannerAccount hdfcAfter = accountRepo.findById(hdfc.getId()).orElseThrow();
        PlannerAccount cashAfter = accountRepo.findById(cash.getId()).orElseThrow();
        PlannerAccount sipAfter = accountRepo.findById(sip.getId()).orElseThrow();

        // 10000 + 25000 - 5000 - 1000 = 29000
        assertEquals(new BigDecimal("29000.00"), hdfcAfter.getCalculatedBalance());
        // 1000 - 500 = 500
        assertEquals(new BigDecimal("500.00"), cashAfter.getCalculatedBalance());
        // 0 + 5000 + 1000 = 6000
        assertEquals(new BigDecimal("6000.00"), sipAfter.getCalculatedBalance());

        Map<String, Object> summary = moneyService.getMoneySummary(firm1Id, LocalDate.now().withDayOfMonth(1), LocalDate.now());
        assertEquals(new BigDecimal("25000.00"), summary.get("moneyIn"));
        assertEquals(new BigDecimal("500.00"), summary.get("moneyOut"));
        assertEquals(new BigDecimal("24500.00"), summary.get("netCashflow")); // Transfers excluded
        assertEquals(new BigDecimal("35500.00"), summary.get("totalBalance"));
        assertEquals(new BigDecimal("6000.00"), summary.get("investmentContributions"));

        List<PlannerAccountValuation> vals = moneyService.listValuations(sip.getId());
        assertEquals(1, vals.size());
        assertEquals(new BigDecimal("5400.00"), vals.get(0).getMarketValue());
    }

    @Test
    void transferRejectsCrossFirmOrSameAccountWithoutMutatingBalances() {
        PlannerAccount hdfc = moneyService.createAccount(PlannerAccount.builder()
                .name("HDFC").accountType("BANK").openingBalance(new BigDecimal("5000.00")).build());

        TenantContext.setCurrentFirmId(firm2Id);
        PlannerAccount firm2Acc = moneyService.createAccount(PlannerAccount.builder()
                .name("Firm2 Bank").accountType("BANK").openingBalance(new BigDecimal("1000.00")).build());

        TenantContext.setCurrentFirmId(firm1Id);
        assertThrows(TenantSecurityException.class, () -> moneyService.createTransaction(
                PlannerTransaction.builder()
                        .type("TRANSFER").title("Cross-firm attack")
                        .amount(new BigDecimal("1000.00"))
                        .accountId(hdfc.getId())
                        .transferAccountId(firm2Acc.getId())
                        .build()));

        assertThrows(IllegalArgumentException.class, () -> moneyService.createTransaction(
                PlannerTransaction.builder()
                        .type("TRANSFER").title("Self transfer")
                        .amount(new BigDecimal("100.00"))
                        .accountId(hdfc.getId())
                        .transferAccountId(hdfc.getId())
                        .build()));

        assertEquals(new BigDecimal("5000.00"), accountRepo.findById(hdfc.getId()).orElseThrow().getCalculatedBalance());
    }

    @Test
    void recurringSchedulesCatchUpIdempotentlyHandleMonthEndPauseAndSkip() {
        PlannerAccount bank = moneyService.createAccount(PlannerAccount.builder()
                .name("Salary Bank").accountType("BANK").openingBalance(BigDecimal.ZERO).build());

        // Month-end 31st check: Jan 31 -> Feb 28 (2026) -> Mar 31
        assertEquals(LocalDate.of(2026, 2, 28),
                PlannerMoneyService.computeNextOccurrence(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 1, 31), "MONTHLY"));
        assertEquals(LocalDate.of(2026, 3, 31),
                PlannerMoneyService.computeNextOccurrence(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28), "MONTHLY"));

        // Offline catch-up for 3 daily occurrences
        LocalDate twoDaysAgo = LocalDate.now().minusDays(2);
        PlannerRecurringRule rule = moneyService.createRecurringRule(PlannerRecurringRule.builder()
                .title("Daily Allowance").type("INCOME").amount(new BigDecimal("100.00"))
                .category("Allowance").accountId(bank.getId())
                .startDate(twoDaysAgo).frequency("DAILY").build());

        List<PlannerTransaction> txns = txnRepo.findByFirmIdAndAccountIdOrderByTransactionDateDescIdDesc(firm1Id, bank.getId());
        assertEquals(3, txns.size());
        assertEquals(new BigDecimal("300.00"), accountRepo.findById(bank.getId()).orElseThrow().getCalculatedBalance());

        // Re-running catch-up must NOT create duplicates
        int extra = moneyService.processDueRecurringRulesForFirm(firm1Id, LocalDate.now());
        assertEquals(0, extra);
        assertEquals(3, txnRepo.findByFirmIdAndAccountIdOrderByTransactionDateDescIdDesc(firm1Id, bank.getId()).size());

        // Pause & skip next occurrence
        moneyService.setRecurringPaused(rule.getId(), true);
        LocalDate beforeSkip = rule.getNextRunDate();
        PlannerRecurringRule skipped = moneyService.skipNextOccurrence(rule.getId());
        assertEquals(beforeSkip.plusDays(1), skipped.getNextRunDate());
        assertEquals(0, moneyService.processDueRecurringRulesForFirm(firm1Id, skipped.getNextRunDate()));
    }
}
