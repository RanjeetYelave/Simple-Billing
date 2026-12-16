package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerCategory;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.repo.PlannerAccountRepository;
import com.billing.simple.billsoft.repo.PlannerAccountValuationRepository;
import com.billing.simple.billsoft.repo.PlannerCategoryRepository;
import com.billing.simple.billsoft.repo.PlannerRecurringRuleRepository;
import com.billing.simple.billsoft.repo.PlannerTransactionRepository;
import com.billing.simple.billsoft.security.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class PlannerMoneyTransferAndCategoryTest {

    @Autowired private PlannerMoneyService moneyService;
    @Autowired private PlannerAccountRepository accountRepo;
    @Autowired private PlannerTransactionRepository txnRepo;
    @Autowired private PlannerCategoryRepository categoryRepo;

    private Long firmId;

    @BeforeEach
    void setUp() {
        firmId = System.nanoTime() % 1_000_000L + 900_000L;
        TenantContext.setCurrentFirmId(firmId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private PlannerAccount createAcct(String name, String type, String opening) {
        return moneyService.createAccount(PlannerAccount.builder()
                .firmId(firmId)
                .name(name)
                .accountType(type)
                .openingBalance(new BigDecimal(opening))
                .build());
    }

    @Test
    void transferBalanceEdgeCases_enforcedAcrossAllAccountTypes() {
        PlannerAccount bank = createAcct("HDFC", "BANK", "1000.00");
        PlannerAccount cash = createAcct("Cash", "CASH", "0.00");
        PlannerAccount inv = createAcct("SIP", "INVESTMENT", "500.00");

        // 1. Transfer equal to available balance -> allowed
        PlannerTransaction t1 = moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("Exact transfer")
                .amount(new BigDecimal("1000.00"))
                .accountId(bank.getId()).transferAccountId(cash.getId())
                .transactionDate(LocalDate.now()).build());
        assertNotNull(t1.getId());
        assertEquals(new BigDecimal("0.00"), moneyService.getAccount(bank.getId()).getCalculatedBalance());
        assertEquals(new BigDecimal("1000.00"), moneyService.getAccount(cash.getId()).getCalculatedBalance());

        // 2. Transfer greater than available balance -> rejected
        assertThrows(IllegalArgumentException.class, () -> moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("Overdraw")
                .amount(new BigDecimal("500.01"))
                .accountId(inv.getId()).transferAccountId(cash.getId())
                .transactionDate(LocalDate.now()).build()));

        // 3. Transfer from zero-balance account -> rejected
        assertThrows(IllegalArgumentException.class, () -> moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("Zero source")
                .amount(new BigDecimal("1.00"))
                .accountId(bank.getId()).transferAccountId(cash.getId())
                .transactionDate(LocalDate.now()).build()));

        // 4. Transfer to same account -> rejected
        assertThrows(IllegalArgumentException.class, () -> moneyService.createTransaction(PlannerTransaction.builder()
                .type("TRANSFER").title("Same account")
                .amount(new BigDecimal("10.00"))
                .accountId(cash.getId()).transferAccountId(cash.getId())
                .transactionDate(LocalDate.now()).build()));

        // 5. Editing existing transfer to exceed available balance -> rejected
        assertThrows(IllegalArgumentException.class, () -> moneyService.updateTransaction(t1.getId(), PlannerTransaction.builder()
                .type("TRANSFER").title("Exact transfer")
                .amount(new BigDecimal("1000.01"))
                .accountId(bank.getId()).transferAccountId(cash.getId())
                .transactionDate(LocalDate.now()).build()));

        // 6. Editing destination account -> both balances remain correct
        moneyService.updateTransaction(t1.getId(), PlannerTransaction.builder()
                .type("TRANSFER").title("Rerouted transfer")
                .amount(new BigDecimal("400.00"))
                .accountId(bank.getId()).transferAccountId(inv.getId())
                .transactionDate(LocalDate.now()).build());
        assertEquals(new BigDecimal("600.00"), moneyService.getAccount(bank.getId()).getCalculatedBalance());
        assertEquals(new BigDecimal("0.00"), moneyService.getAccount(cash.getId()).getCalculatedBalance());
        assertEquals(new BigDecimal("900.00"), moneyService.getAccount(inv.getId()).getCalculatedBalance());

        // 7. Deleting transfer -> restores both account balances
        assertTrue(moneyService.deleteTransaction(t1.getId()));
        assertEquals(new BigDecimal("1000.00"), moneyService.getAccount(bank.getId()).getCalculatedBalance());
        assertEquals(new BigDecimal("500.00"), moneyService.getAccount(inv.getId()).getCalculatedBalance());
    }

    @Test
    void categories_separateIncomeAndExpense_preventDuplicates_renameAndArchive() {
        PlannerAccount bank = createAcct("Main Bank", "BANK", "5000.00");

        PlannerCategory incCat = moneyService.createCategory(firmId, "INCOME", "Dividends");
        assertEquals("INCOME", incCat.getType());

        // Case-insensitive duplicate rejected
        assertThrows(IllegalArgumentException.class, () -> moneyService.createCategory(firmId, "INCOME", "dividends"));

        // Cross-type usage rejected
        assertThrows(IllegalArgumentException.class, () -> moneyService.createTransaction(PlannerTransaction.builder()
                .type("EXPENSE").title("Invalid cat").category("Dividends")
                .amount(new BigDecimal("100.00")).accountId(bank.getId())
                .transactionDate(LocalDate.now()).build()));

        // Valid income with new category
        PlannerTransaction txn = moneyService.createTransaction(PlannerTransaction.builder()
                .type("INCOME").title("Q4 Dividend").category("Dividends")
                .amount(new BigDecimal("250.00")).accountId(bank.getId())
                .transactionDate(LocalDate.now()).build());

        // Rename updates existing transactions
        moneyService.renameCategory(incCat.getId(), "Equity Dividends");
        PlannerTransaction reloaded = txnRepo.findByIdAndFirmId(txn.getId(), firmId).orElseThrow();
        assertEquals("Equity Dividends", reloaded.getCategory());

        // Archive prevents new selection while retaining historical record
        moneyService.setCategoryArchived(incCat.getId(), true);
        List<PlannerCategory> activeIncome = moneyService.listCategories(firmId, "INCOME", false);
        assertFalse(activeIncome.stream().anyMatch(c -> "Equity Dividends".equalsIgnoreCase(c.getName())));

        assertThrows(IllegalArgumentException.class, () -> moneyService.createTransaction(PlannerTransaction.builder()
                .type("INCOME").title("Blocked archived").category("Equity Dividends")
                .amount(new BigDecimal("50.00")).accountId(bank.getId())
                .transactionDate(LocalDate.now()).build()));
    }
}
