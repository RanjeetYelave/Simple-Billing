package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerAccountValuation;
import com.billing.simple.billsoft.entities.PlannerCategory;
import com.billing.simple.billsoft.entities.PlannerRecurringRule;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.repo.PlannerAccountRepository;
import com.billing.simple.billsoft.repo.PlannerAccountValuationRepository;
import com.billing.simple.billsoft.repo.PlannerCategoryRepository;
import com.billing.simple.billsoft.repo.PlannerRecurringRuleRepository;
import com.billing.simple.billsoft.repo.PlannerTransactionRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

@Service
public class PlannerMoneyService {

    public static final Set<String> ACCOUNT_TYPES = Set.of(
            "BANK", "CASH", "INVESTMENT", "SIP_MF", "FD_RD", "CRYPTO", "CUSTOM"
    );
    public static final Set<String> INVESTMENT_TYPES = Set.of(
            "INVESTMENT", "SIP_MF", "FD_RD", "CRYPTO"
    );
    public static final Set<String> TXN_TYPES = Set.of("INCOME", "EXPENSE", "TRANSFER");
    public static final Set<String> FREQUENCIES = Set.of("DAILY", "WEEKLY", "MONTHLY", "YEARLY");
    public static final List<String> DEFAULT_INCOME_CATEGORIES = List.of("Salary", "Business", "Freelance", "Interest", "Other Income");
    public static final List<String> DEFAULT_EXPENSE_CATEGORIES = List.of("General", "Food", "Rent", "Travel", "Utilities", "Shopping", "Office");

    private final PlannerAccountRepository accountRepo;
    private final PlannerTransactionRepository txnRepo;
    private final PlannerRecurringRuleRepository recurringRepo;
    private final PlannerAccountValuationRepository valuationRepo;

    @Autowired(required = false)
    private PlannerCategoryRepository categoryRepo;

    public PlannerMoneyService(
            PlannerAccountRepository accountRepo,
            PlannerTransactionRepository txnRepo,
            PlannerRecurringRuleRepository recurringRepo,
            PlannerAccountValuationRepository valuationRepo) {
        this.accountRepo = accountRepo;
        this.txnRepo = txnRepo;
        this.recurringRepo = recurringRepo;
        this.valuationRepo = valuationRepo;
    }

    private Long requireFirmId(Long explicitFirmId) {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId != null && explicitFirmId != null && !authFirmId.equals(explicitFirmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long target = authFirmId != null ? authFirmId : explicitFirmId;
        if (target == null || target <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return target;
    }

    private Long requireHttpFirmId() {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId == null || authFirmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return authFirmId;
    }

    // ════════════════════════════════════════════════════════════════
    // ACCOUNTS & BALANCE RECOMPUTATION
    // ════════════════════════════════════════════════════════════════

    public List<PlannerAccount> listAccounts(Long firmId, boolean includeArchived) {
        Long target = requireFirmId(firmId);
        return includeArchived
                ? accountRepo.findByFirmIdOrderByArchivedAscIdAsc(target)
                : accountRepo.findByFirmIdAndArchivedFalseOrderByIdAsc(target);
    }

    public PlannerAccount getAccount(Long id) {
        Long firmId = requireHttpFirmId();
        return accountRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));
    }

    @Transactional
    public PlannerAccount createAccount(PlannerAccount account) {
        Long firmId = requireHttpFirmId();
        if (account.getFirmId() != null && !firmId.equals(account.getFirmId())) {
            throw new TenantSecurityException("Cross-firm account creation prohibited");
        }
        if (account.getName() == null || account.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("Account name is required");
        }
        String type = account.getAccountType() != null ? account.getAccountType().trim().toUpperCase() : "BANK";
        if (!ACCOUNT_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unsupported account type: " + type);
        }
        BigDecimal opening = account.getOpeningBalance() != null
                ? account.getOpeningBalance().setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        PlannerAccount entity = PlannerAccount.builder()
                .firmId(firmId)
                .name(account.getName().trim())
                .accountType(type)
                .openingBalance(opening)
                .calculatedBalance(opening)
                .description(account.getDescription() != null ? account.getDescription().trim() : null)
                .archived(false)
                .build();
        return accountRepo.save(entity);
    }

    @Transactional
    public PlannerAccount updateAccount(Long id, PlannerAccount updated) {
        Long firmId = requireHttpFirmId();
        PlannerAccount existing = accountRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));

        if (updated.getName() == null || updated.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("Account name is required");
        }
        String type = updated.getAccountType() != null ? updated.getAccountType().trim().toUpperCase() : existing.getAccountType();
        if (!ACCOUNT_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unsupported account type: " + type);
        }

        existing.setName(updated.getName().trim());
        existing.setAccountType(type);
        existing.setDescription(updated.getDescription() != null ? updated.getDescription().trim() : null);
        existing.setArchived(updated.isArchived());
        if (updated.getOpeningBalance() != null) {
            existing.setOpeningBalance(updated.getOpeningBalance().setScale(2, RoundingMode.HALF_UP));
        }
        accountRepo.save(existing);
        return recomputeAccountBalanceInternal(firmId, existing.getId());
    }

    @Transactional
    public PlannerAccount setAccountArchived(Long id, boolean archived) {
        Long firmId = requireHttpFirmId();
        PlannerAccount existing = accountRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));
        existing.setArchived(archived);
        return accountRepo.save(existing);
    }

    @Transactional
    public PlannerAccount recomputeAccountBalanceInternal(Long firmId, Long accountId) {
        PlannerAccount account = accountRepo.findByIdAndFirmId(accountId, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));
        BigDecimal balance = account.getOpeningBalance() != null
                ? account.getOpeningBalance()
                : BigDecimal.ZERO;

        List<PlannerTransaction> txns = txnRepo.findAllForAccount(firmId, accountId);
        for (PlannerTransaction t : txns) {
            BigDecimal amt = t.getAmount() != null ? t.getAmount() : BigDecimal.ZERO;
            if ("INCOME".equalsIgnoreCase(t.getType()) && accountId.equals(t.getAccountId())) {
                balance = balance.add(amt);
            } else if ("EXPENSE".equalsIgnoreCase(t.getType()) && accountId.equals(t.getAccountId())) {
                balance = balance.subtract(amt);
            } else if ("TRANSFER".equalsIgnoreCase(t.getType())) {
                if (accountId.equals(t.getAccountId())) {
                    balance = balance.subtract(amt);
                }
                if (accountId.equals(t.getTransferAccountId())) {
                    balance = balance.add(amt);
                }
            }
        }
        account.setCalculatedBalance(balance.setScale(2, RoundingMode.HALF_UP));
        return accountRepo.save(account);
    }

    @Transactional
    public void recomputeAllAccountBalancesForFirm(Long firmId) {
        if (firmId == null) return;
        for (PlannerAccount acc : accountRepo.findByFirmIdOrderByArchivedAscIdAsc(firmId)) {
            recomputeAccountBalanceInternal(firmId, acc.getId());
        }
    }

    // ════════════════════════════════════════════════════════════════
    // INVESTMENT VALUATIONS (SEPARATE FROM TRANSACTIONS)
    // ════════════════════════════════════════════════════════════════

    @Transactional
    public PlannerAccountValuation recordValuation(Long accountId, BigDecimal marketValue, LocalDate valuationDate, String notes) {
        Long firmId = requireHttpFirmId();
        accountRepo.findByIdAndFirmId(accountId, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));
        if (marketValue == null || marketValue.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Valid non-negative market value is required");
        }
        PlannerAccountValuation val = PlannerAccountValuation.builder()
                .firmId(firmId)
                .accountId(accountId)
                .valuationDate(valuationDate != null ? valuationDate : LocalDate.now())
                .marketValue(marketValue.setScale(2, RoundingMode.HALF_UP))
                .notes(notes != null ? notes.trim() : null)
                .build();
        return valuationRepo.save(val);
    }

    public List<PlannerAccountValuation> listValuations(Long accountId) {
        Long firmId = requireHttpFirmId();
        accountRepo.findByIdAndFirmId(accountId, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));
        return valuationRepo.findByFirmIdAndAccountIdOrderByValuationDateDescIdDesc(firmId, accountId);
    }

    // ════════════════════════════════════════════════════════════════
    // TRANSACTIONS & ATOMIC TRANSFERS
    // ════════════════════════════════════════════════════════════════

    public List<PlannerTransaction> listTransactions(Long firmId, LocalDate from, LocalDate to, Long accountId, String type) {
        Long target = requireFirmId(firmId);
        List<PlannerTransaction> base = (from != null && to != null)
                ? txnRepo.findByFirmIdAndTransactionDateBetweenOrderByTransactionDateDescIdDesc(target, from, to)
                : txnRepo.findByFirmIdOrderByTransactionDateDescIdDesc(target);

        return base.stream().filter(t -> {
            if (accountId != null && !accountId.equals(t.getAccountId()) && !accountId.equals(t.getTransferAccountId())) {
                return false;
            }
            if (type != null && !type.isBlank() && !type.equalsIgnoreCase(t.getType())) {
                return false;
            }
            return true;
        }).toList();
    }

    @Transactional
    public PlannerTransaction createTransaction(PlannerTransaction txn) {
        Long firmId = requireHttpFirmId();
        if (txn.getFirmId() != null && !firmId.equals(txn.getFirmId())) {
            throw new TenantSecurityException("Cross-firm transaction creation prohibited");
        }
        return createTransactionInternal(firmId, txn);
    }

    private Map<Long, PlannerAccount> lockAccountsInOrder(Long firmId, Long... ids) {
        List<Long> sorted = Arrays.stream(ids)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        Map<Long, PlannerAccount> locked = new LinkedHashMap<>();
        for (Long id : sorted) {
            PlannerAccount acc = accountRepo.findByIdAndFirmIdForUpdate(id, firmId)
                    .or(() -> accountRepo.findByIdAndFirmId(id, firmId))
                    .orElseThrow(() -> new TenantSecurityException("Account does not belong to current firm"));
            locked.put(id, acc);
        }
        return locked;
    }

    private BigDecimal computeAccountBalanceFromLedger(Long firmId, PlannerAccount account, Long excludeTxnId) {
        BigDecimal balance = account.getOpeningBalance() != null
                ? account.getOpeningBalance()
                : BigDecimal.ZERO;
        List<PlannerTransaction> txns = txnRepo.findAllForAccount(firmId, account.getId());
        for (PlannerTransaction t : txns) {
            if (excludeTxnId != null && excludeTxnId.equals(t.getId())) continue;
            BigDecimal amt = t.getAmount() != null ? t.getAmount() : BigDecimal.ZERO;
            if ("INCOME".equalsIgnoreCase(t.getType()) && account.getId().equals(t.getAccountId())) {
                balance = balance.add(amt);
            } else if ("EXPENSE".equalsIgnoreCase(t.getType()) && account.getId().equals(t.getAccountId())) {
                balance = balance.subtract(amt);
            } else if ("TRANSFER".equalsIgnoreCase(t.getType())) {
                if (account.getId().equals(t.getAccountId())) {
                    balance = balance.subtract(amt);
                }
                if (account.getId().equals(t.getTransferAccountId())) {
                    balance = balance.add(amt);
                }
            }
        }
        return balance.setScale(2, RoundingMode.HALF_UP);
    }

    @Transactional
    public PlannerTransaction createTransactionInternal(Long firmId, PlannerTransaction txn) {
        String type = txn.getType() != null ? txn.getType().trim().toUpperCase() : "";
        if (!TXN_TYPES.contains(type)) {
            throw new IllegalArgumentException("Transaction type must be INCOME, EXPENSE, or TRANSFER");
        }
        if (txn.getTitle() == null || txn.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Transaction title/description is required");
        }
        if (txn.getAmount() == null || txn.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Transaction amount must be positive");
        }
        if (txn.getAccountId() == null) {
            throw new IllegalArgumentException("Account is required");
        }
        BigDecimal normalizedAmount = txn.getAmount().setScale(2, RoundingMode.HALF_UP);

        Long destAccountId = null;
        if ("TRANSFER".equals(type)) {
            destAccountId = txn.getTransferAccountId();
            if (destAccountId == null) {
                throw new IllegalArgumentException("Destination account is required for transfer");
            }
            if (destAccountId.equals(txn.getAccountId())) {
                throw new IllegalArgumentException("Source and destination accounts must be different");
            }
        }

        Map<Long, PlannerAccount> locked = lockAccountsInOrder(firmId, txn.getAccountId(), destAccountId);
        PlannerAccount sourceAccount = locked.get(txn.getAccountId());

        if ("TRANSFER".equals(type)) {
            BigDecimal available = computeAccountBalanceFromLedger(firmId, sourceAccount, null);
            if (available.compareTo(normalizedAmount) < 0) {
                throw new IllegalArgumentException(
                        "Insufficient balance in " + sourceAccount.getName()
                                + ". Available: ₹" + available + ", Requested: ₹" + normalizedAmount);
            }
        }

        String resolvedCategory = "TRANSFER".equals(type)
                ? "Transfer"
                : resolveAndValidateCategory(firmId, type, txn.getCategory(), null);

        PlannerTransaction entity = PlannerTransaction.builder()
                .firmId(firmId)
                .type(type)
                .title(txn.getTitle().trim())
                .amount(normalizedAmount)
                .category(resolvedCategory)
                .transactionDate(txn.getTransactionDate() != null ? txn.getTransactionDate() : LocalDate.now())
                .accountId(txn.getAccountId())
                .transferAccountId(destAccountId)
                .recurringRuleId(txn.getRecurringRuleId())
                .scheduledDate(txn.getScheduledDate())
                .notes(txn.getNotes() != null ? txn.getNotes().trim() : null)
                .build();

        PlannerTransaction saved = txnRepo.save(entity);
        recomputeAccountBalanceInternal(firmId, saved.getAccountId());
        if (saved.getTransferAccountId() != null) {
            recomputeAccountBalanceInternal(firmId, saved.getTransferAccountId());
        }
        return saved;
    }

    @Transactional
    public PlannerTransaction updateTransaction(Long id, PlannerTransaction updated) {
        Long firmId = requireHttpFirmId();
        PlannerTransaction existing = txnRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Transaction not found"));

        Long oldAccountId = existing.getAccountId();
        Long oldTransferAccountId = existing.getTransferAccountId();

        String type = updated.getType() != null ? updated.getType().trim().toUpperCase() : existing.getType();
        if (!TXN_TYPES.contains(type)) {
            throw new IllegalArgumentException("Transaction type must be INCOME, EXPENSE, or TRANSFER");
        }
        if (updated.getTitle() == null || updated.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Transaction title/description is required");
        }
        if (updated.getAmount() == null || updated.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Transaction amount must be positive");
        }
        BigDecimal normalizedAmount = updated.getAmount().setScale(2, RoundingMode.HALF_UP);
        Long newAccountId = updated.getAccountId() != null ? updated.getAccountId() : existing.getAccountId();

        Long newDestId = null;
        if ("TRANSFER".equals(type)) {
            newDestId = updated.getTransferAccountId();
            if (newDestId == null || newDestId.equals(newAccountId)) {
                throw new IllegalArgumentException("Valid distinct destination account is required for transfer");
            }
        }

        Map<Long, PlannerAccount> locked = lockAccountsInOrder(firmId, oldAccountId, oldTransferAccountId, newAccountId, newDestId);
        PlannerAccount newSourceAccount = locked.get(newAccountId);

        if ("TRANSFER".equals(type)) {
            BigDecimal available = computeAccountBalanceFromLedger(firmId, newSourceAccount, existing.getId());
            if (available.compareTo(normalizedAmount) < 0) {
                throw new IllegalArgumentException(
                        "Insufficient balance in " + newSourceAccount.getName()
                                + ". Available: ₹" + available + ", Requested: ₹" + normalizedAmount);
            }
        }

        String requestedCategory = updated.getCategory() != null ? updated.getCategory() : existing.getCategory();
        String resolvedCategory = "TRANSFER".equals(type)
                ? "Transfer"
                : resolveAndValidateCategory(firmId, type, requestedCategory, existing.getCategory());

        existing.setType(type);
        existing.setTitle(updated.getTitle().trim());
        existing.setAmount(normalizedAmount);
        existing.setCategory(resolvedCategory);
        if (updated.getTransactionDate() != null) {
            existing.setTransactionDate(updated.getTransactionDate());
        }
        existing.setAccountId(newAccountId);
        existing.setTransferAccountId(newDestId);
        existing.setNotes(updated.getNotes() != null ? updated.getNotes().trim() : null);

        PlannerTransaction saved = txnRepo.save(existing);

        Set<Long> affected = new LinkedHashSet<>();
        affected.add(oldAccountId);
        if (oldTransferAccountId != null) affected.add(oldTransferAccountId);
        affected.add(saved.getAccountId());
        if (saved.getTransferAccountId() != null) affected.add(saved.getTransferAccountId());
        for (Long accId : affected) {
            recomputeAccountBalanceInternal(firmId, accId);
        }
        return saved;
    }

    @Transactional
    public boolean deleteTransaction(Long id) {
        Long firmId = requireHttpFirmId();
        Optional<PlannerTransaction> opt = txnRepo.findByIdAndFirmId(id, firmId);
        if (opt.isEmpty()) return false;
        PlannerTransaction existing = opt.get();
        lockAccountsInOrder(firmId, existing.getAccountId(), existing.getTransferAccountId());
        txnRepo.deleteByIdAndFirmId(id, firmId);
        recomputeAccountBalanceInternal(firmId, existing.getAccountId());
        if (existing.getTransferAccountId() != null) {
            recomputeAccountBalanceInternal(firmId, existing.getTransferAccountId());
        }
        return true;
    }

    // ════════════════════════════════════════════════════════════════
    // CATEGORIES (SEPARATE INCOME & EXPENSE)
    // ════════════════════════════════════════════════════════════════

    private String normalizeCategoryType(String type) {
        String up = type != null ? type.trim().toUpperCase() : "";
        if (!"INCOME".equals(up) && !"EXPENSE".equals(up)) {
            throw new IllegalArgumentException("Category type must be INCOME or EXPENSE");
        }
        return up;
    }

    @Transactional
    public void ensureDefaultCategories(Long firmId, String type) {
        if (categoryRepo == null) return;
        String normType = normalizeCategoryType(type);
        if (categoryRepo.countByFirmIdAndType(firmId, normType) > 0) return;

        List<String> defaults = "INCOME".equals(normType) ? DEFAULT_INCOME_CATEGORIES : DEFAULT_EXPENSE_CATEGORIES;
        Set<String> seenLower = new HashSet<>();
        for (String name : defaults) {
            if (seenLower.add(name.toLowerCase(Locale.ROOT))) {
                categoryRepo.save(PlannerCategory.builder()
                        .firmId(firmId).type(normType).name(name).archived(false).build());
            }
        }
        for (PlannerTransaction t : txnRepo.findByFirmIdOrderByTransactionDateDescIdDesc(firmId)) {
            if (normType.equalsIgnoreCase(t.getType()) && t.getCategory() != null && !t.getCategory().isBlank()) {
                String cName = t.getCategory().trim();
                if (seenLower.add(cName.toLowerCase(Locale.ROOT))) {
                    categoryRepo.save(PlannerCategory.builder()
                            .firmId(firmId).type(normType).name(cName).archived(false).build());
                }
            }
        }
    }

    @Transactional
    public List<PlannerCategory> listCategories(Long firmId, String type, boolean includeArchived) {
        Long target = requireFirmId(firmId);
        if (categoryRepo == null) return List.of();
        if (type != null && !type.isBlank()) {
            String normType = normalizeCategoryType(type);
            ensureDefaultCategories(target, normType);
            return includeArchived
                    ? categoryRepo.findByFirmIdAndTypeOrderByArchivedAscNameAsc(target, normType)
                    : categoryRepo.findByFirmIdAndTypeAndArchivedFalseOrderByNameAsc(target, normType);
        }
        ensureDefaultCategories(target, "INCOME");
        ensureDefaultCategories(target, "EXPENSE");
        List<PlannerCategory> all = categoryRepo.findByFirmIdOrderByTypeAscArchivedAscNameAsc(target);
        return includeArchived ? all : all.stream().filter(c -> !c.isArchived()).toList();
    }

    @Transactional
    public PlannerCategory createCategory(Long firmId, String type, String rawName) {
        Long target = requireFirmId(firmId);
        if (categoryRepo == null) throw new IllegalStateException("Category repository unavailable");
        String normType = normalizeCategoryType(type);
        String name = rawName != null ? rawName.trim() : "";
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Category name is required");
        }
        ensureDefaultCategories(target, normType);
        Optional<PlannerCategory> dup = categoryRepo.findFirstByFirmIdAndTypeAndNameIgnoreCase(target, normType, name);
        if (dup.isPresent()) {
            throw new IllegalArgumentException("A " + normType.toLowerCase(Locale.ROOT) + " category named '" + dup.get().getName() + "' already exists");
        }
        return categoryRepo.save(PlannerCategory.builder()
                .firmId(target).type(normType).name(name).archived(false).build());
    }

    @Transactional
    public PlannerCategory renameCategory(Long id, String rawNewName) {
        Long firmId = requireHttpFirmId();
        if (categoryRepo == null) throw new IllegalStateException("Category repository unavailable");
        PlannerCategory existing = categoryRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Category not found"));
        String newName = rawNewName != null ? rawNewName.trim() : "";
        if (newName.isEmpty()) {
            throw new IllegalArgumentException("Category name is required");
        }
        Optional<PlannerCategory> dup = categoryRepo.findFirstByFirmIdAndTypeAndNameIgnoreCase(firmId, existing.getType(), newName);
        if (dup.isPresent() && !dup.get().getId().equals(existing.getId())) {
            throw new IllegalArgumentException("A " + existing.getType().toLowerCase(Locale.ROOT) + " category named '" + dup.get().getName() + "' already exists");
        }
        String oldName = existing.getName();
        existing.setName(newName);
        PlannerCategory saved = categoryRepo.save(existing);

        if (!oldName.equals(newName)) {
            for (PlannerTransaction t : txnRepo.findByFirmIdOrderByTransactionDateDescIdDesc(firmId)) {
                if (existing.getType().equalsIgnoreCase(t.getType()) && oldName.equalsIgnoreCase(t.getCategory())) {
                    t.setCategory(newName);
                    txnRepo.save(t);
                }
            }
            for (PlannerRecurringRule r : recurringRepo.findByFirmIdOrderByPausedAscNextRunDateAscIdDesc(firmId)) {
                if (existing.getType().equalsIgnoreCase(r.getType()) && oldName.equalsIgnoreCase(r.getCategory())) {
                    r.setCategory(newName);
                    recurringRepo.save(r);
                }
            }
        }
        return saved;
    }

    @Transactional
    public PlannerCategory setCategoryArchived(Long id, boolean archived) {
        Long firmId = requireHttpFirmId();
        if (categoryRepo == null) throw new IllegalStateException("Category repository unavailable");
        PlannerCategory existing = categoryRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Category not found"));
        existing.setArchived(archived);
        return categoryRepo.save(existing);
    }

    private String resolveAndValidateCategory(Long firmId, String type, String rawCategory, String previousCategory) {
        String defaultName = "INCOME".equals(type) ? "Income" : "General";
        String clean = (rawCategory != null && !rawCategory.trim().isEmpty()) ? rawCategory.trim() : defaultName;
        if (categoryRepo == null) return clean;

        ensureDefaultCategories(firmId, type);
        String otherType = "INCOME".equals(type) ? "EXPENSE" : "INCOME";
        ensureDefaultCategories(firmId, otherType);

        Optional<PlannerCategory> matchSame = categoryRepo.findFirstByFirmIdAndTypeAndNameIgnoreCase(firmId, type, clean);
        if (matchSame.isPresent()) {
            PlannerCategory cat = matchSame.get();
            boolean unchangedHistoric = previousCategory != null && previousCategory.equalsIgnoreCase(cat.getName());
            if (cat.isArchived() && !unchangedHistoric) {
                throw new IllegalArgumentException("Category '" + cat.getName() + "' is archived and cannot be selected for new transactions");
            }
            return cat.getName();
        }

        Optional<PlannerCategory> matchOpposite = categoryRepo.findFirstByFirmIdAndTypeAndNameIgnoreCase(firmId, otherType, clean);
        if (matchOpposite.isPresent()) {
            throw new IllegalArgumentException("Category '" + matchOpposite.get().getName() + "' belongs to " + otherType + " and cannot be used for " + type);
        }
        return clean;
    }

    // ════════════════════════════════════════════════════════════════
    // RECURRING RULES & IDEMPOTENT CATCH-UP SCHEDULER
    // ════════════════════════════════════════════════════════════════

    public List<PlannerRecurringRule> listRecurringRules(Long firmId) {
        Long target = requireFirmId(firmId);
        return recurringRepo.findByFirmIdOrderByPausedAscNextRunDateAscIdDesc(target);
    }

    @Transactional
    public PlannerRecurringRule createRecurringRule(PlannerRecurringRule rule) {
        Long firmId = requireHttpFirmId();
        if (rule.getFirmId() != null && !firmId.equals(rule.getFirmId())) {
            throw new TenantSecurityException("Cross-firm recurring rule creation prohibited");
        }
        validateRecurringRuleInput(firmId, rule);

        LocalDate start = rule.getStartDate() != null ? rule.getStartDate() : LocalDate.now();
        PlannerRecurringRule entity = PlannerRecurringRule.builder()
                .firmId(firmId)
                .title(rule.getTitle().trim())
                .type(rule.getType().trim().toUpperCase())
                .amount(rule.getAmount().setScale(2, RoundingMode.HALF_UP))
                .category(rule.getCategory() != null ? rule.getCategory().trim() : "General")
                .accountId(rule.getAccountId())
                .startDate(start)
                .frequency(rule.getFrequency().trim().toUpperCase())
                .nextRunDate(rule.getNextRunDate() != null ? rule.getNextRunDate() : start)
                .endDate(rule.getEndDate())
                .paused(rule.isPaused())
                .notes(rule.getNotes() != null ? rule.getNotes().trim() : null)
                .build();

        PlannerRecurringRule saved = recurringRepo.save(entity);
        processSingleRuleCatchUp(saved, LocalDate.now());
        return recurringRepo.findByIdAndFirmId(saved.getId(), firmId).orElse(saved);
    }

    @Transactional
    public PlannerRecurringRule updateRecurringRule(Long id, PlannerRecurringRule updated) {
        Long firmId = requireHttpFirmId();
        PlannerRecurringRule existing = recurringRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Recurring rule not found"));
        validateRecurringRuleInput(firmId, updated);

        existing.setTitle(updated.getTitle().trim());
        existing.setType(updated.getType().trim().toUpperCase());
        existing.setAmount(updated.getAmount().setScale(2, RoundingMode.HALF_UP));
        existing.setCategory(updated.getCategory() != null ? updated.getCategory().trim() : existing.getCategory());
        existing.setAccountId(updated.getAccountId());
        if (updated.getStartDate() != null) existing.setStartDate(updated.getStartDate());
        existing.setFrequency(updated.getFrequency().trim().toUpperCase());
        if (updated.getNextRunDate() != null) existing.setNextRunDate(updated.getNextRunDate());
        existing.setEndDate(updated.getEndDate());
        existing.setPaused(updated.isPaused());
        existing.setNotes(updated.getNotes() != null ? updated.getNotes().trim() : null);

        return recurringRepo.save(existing);
    }

    @Transactional
    public PlannerRecurringRule setRecurringPaused(Long id, boolean paused) {
        Long firmId = requireHttpFirmId();
        PlannerRecurringRule existing = recurringRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Recurring rule not found"));
        existing.setPaused(paused);
        return recurringRepo.save(existing);
    }

    @Transactional
    public PlannerRecurringRule skipNextOccurrence(Long id) {
        Long firmId = requireHttpFirmId();
        PlannerRecurringRule existing = recurringRepo.findByIdAndFirmId(id, firmId)
                .orElseThrow(() -> new IllegalArgumentException("Recurring rule not found"));
        LocalDate currentNext = existing.getNextRunDate() != null ? existing.getNextRunDate() : existing.getStartDate();
        LocalDate newNext = computeNextOccurrence(existing.getStartDate(), currentNext, existing.getFrequency());
        existing.setNextRunDate(newNext);
        if (existing.getEndDate() != null && newNext.isAfter(existing.getEndDate())) {
            existing.setPaused(true);
        }
        return recurringRepo.save(existing);
    }

    @Transactional
    public boolean deleteRecurringRule(Long id) {
        Long firmId = requireHttpFirmId();
        if (recurringRepo.findByIdAndFirmId(id, firmId).isEmpty()) return false;
        recurringRepo.deleteByIdAndFirmId(id, firmId);
        return true;
    }

    private void validateRecurringRuleInput(Long firmId, PlannerRecurringRule rule) {
        if (rule.getTitle() == null || rule.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Recurring rule title is required");
        }
        String type = rule.getType() != null ? rule.getType().trim().toUpperCase() : "";
        if (!"INCOME".equals(type) && !"EXPENSE".equals(type)) {
            throw new IllegalArgumentException("Recurring rule type must be INCOME or EXPENSE");
        }
        String freq = rule.getFrequency() != null ? rule.getFrequency().trim().toUpperCase() : "";
        if (!FREQUENCIES.contains(freq)) {
            throw new IllegalArgumentException("Frequency must be DAILY, WEEKLY, MONTHLY, or YEARLY");
        }
        if (rule.getAmount() == null || rule.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Recurring amount must be positive");
        }
        if (rule.getAccountId() == null) {
            throw new IllegalArgumentException("Account is required");
        }
        accountRepo.findByIdAndFirmId(rule.getAccountId(), firmId)
                .orElseThrow(() -> new TenantSecurityException("Account does not belong to current firm"));
    }

    public static LocalDate computeNextOccurrence(LocalDate anchorStartDate, LocalDate currentOccurrence, String frequency) {
        int anchorDay = anchorStartDate != null ? anchorStartDate.getDayOfMonth() : currentOccurrence.getDayOfMonth();
        switch (frequency.toUpperCase()) {
            case "DAILY":
                return currentOccurrence.plusDays(1);
            case "WEEKLY":
                return currentOccurrence.plusWeeks(1);
            case "MONTHLY": {
                YearMonth nextYm = YearMonth.from(currentOccurrence).plusMonths(1);
                int clampedDay = Math.min(anchorDay, nextYm.lengthOfMonth());
                return nextYm.atDay(clampedDay);
            }
            case "YEARLY": {
                int nextYear = currentOccurrence.getYear() + 1;
                int month = anchorStartDate != null ? anchorStartDate.getMonthValue() : currentOccurrence.getMonthValue();
                YearMonth nextYm = YearMonth.of(nextYear, month);
                int clampedDay = Math.min(anchorDay, nextYm.lengthOfMonth());
                return nextYm.atDay(clampedDay);
            }
            default:
                throw new IllegalArgumentException("Unsupported frequency: " + frequency);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void runRecurringCatchUpOnStartup() {
        try {
            processDueRecurringRules(LocalDate.now());
        } catch (Exception ignored) {
        }
    }

    @Scheduled(fixedDelayString = "${app.planner.schedule.recurring-ms:60000}", initialDelayString = "${app.planner.schedule.initial-delay-ms:15000}")
    public void scheduledRecurringCheck() {
        processDueRecurringRules(LocalDate.now());
    }

    @Transactional
    public int processDueRecurringRules(LocalDate upToDate) {
        LocalDate targetDate = upToDate != null ? upToDate : LocalDate.now();
        List<PlannerRecurringRule> dueRules = recurringRepo.findByPausedFalseAndNextRunDateLessThanEqual(targetDate);
        int generated = 0;
        for (PlannerRecurringRule rule : dueRules) {
            generated += processSingleRuleCatchUp(rule, targetDate);
        }
        return generated;
    }

    @Transactional
    public int processDueRecurringRulesForFirm(Long firmId, LocalDate upToDate) {
        LocalDate targetDate = upToDate != null ? upToDate : LocalDate.now();
        List<PlannerRecurringRule> dueRules = recurringRepo.findByFirmIdAndPausedFalseAndNextRunDateLessThanEqual(firmId, targetDate);
        int generated = 0;
        for (PlannerRecurringRule rule : dueRules) {
            generated += processSingleRuleCatchUp(rule, targetDate);
        }
        return generated;
    }

    private int processSingleRuleCatchUp(PlannerRecurringRule rule, LocalDate upToDate) {
        if (rule.isPaused() || rule.getNextRunDate() == null) return 0;
        int createdCount = 0;
        LocalDate cursor = rule.getNextRunDate();
        int safetyCap = 400; // Guard against malformed ancient start dates

        while (!cursor.isAfter(upToDate) && safetyCap-- > 0) {
            if (rule.getEndDate() != null && cursor.isAfter(rule.getEndDate())) {
                rule.setPaused(true);
                break;
            }
            boolean exists = txnRepo.existsByFirmIdAndRecurringRuleIdAndScheduledDate(
                    rule.getFirmId(), rule.getId(), cursor);
            if (!exists) {
                try {
                    PlannerTransaction txn = PlannerTransaction.builder()
                            .firmId(rule.getFirmId())
                            .type(rule.getType())
                            .title(rule.getTitle())
                            .amount(rule.getAmount())
                            .category(rule.getCategory())
                            .transactionDate(cursor)
                            .accountId(rule.getAccountId())
                            .recurringRuleId(rule.getId())
                            .scheduledDate(cursor)
                            .notes(rule.getNotes())
                            .build();
                    createTransactionInternal(rule.getFirmId(), txn);
                    createdCount++;
                } catch (DataIntegrityViolationException duplicate) {
                    // Concurrent execution idempotency guard
                }
            }
            rule.setLastGeneratedDate(cursor);
            cursor = computeNextOccurrence(rule.getStartDate(), cursor, rule.getFrequency());
            rule.setNextRunDate(cursor);
            if (rule.getEndDate() != null && cursor.isAfter(rule.getEndDate())) {
                rule.setPaused(true);
                break;
            }
        }
        recurringRepo.save(rule);
        return createdCount;
    }

    // ════════════════════════════════════════════════════════════════
    // OVERVIEW SUMMARY
    // ════════════════════════════════════════════════════════════════

    public Map<String, Object> getMoneySummary(Long firmId, LocalDate from, LocalDate to) {
        Long target = requireFirmId(firmId);
        LocalDate now = LocalDate.now();
        LocalDate effFrom = from != null ? from : now.withDayOfMonth(1);
        LocalDate effTo = to != null ? to : now;

        List<PlannerAccount> allAccounts = accountRepo.findByFirmIdOrderByArchivedAscIdAsc(target);
        List<PlannerTransaction> periodTxns = txnRepo.findByFirmIdAndTransactionDateBetweenOrderByTransactionDateDescIdDesc(target, effFrom, effTo);

        BigDecimal totalBalance = BigDecimal.ZERO;
        Set<Long> investmentAccountIds = new HashSet<>();
        List<Map<String, Object>> accountViews = new ArrayList<>();

        for (PlannerAccount acc : allAccounts) {
            if (!acc.isArchived()) {
                totalBalance = totalBalance.add(acc.getCalculatedBalance() != null ? acc.getCalculatedBalance() : BigDecimal.ZERO);
            }
            if (INVESTMENT_TYPES.contains(acc.getAccountType())) {
                investmentAccountIds.add(acc.getId());
            }
            Optional<PlannerAccountValuation> latestVal = valuationRepo
                    .findFirstByFirmIdAndAccountIdOrderByValuationDateDescIdDesc(target, acc.getId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", acc.getId());
            row.put("name", acc.getName());
            row.put("accountType", acc.getAccountType());
            row.put("openingBalance", acc.getOpeningBalance());
            row.put("calculatedBalance", acc.getCalculatedBalance());
            row.put("archived", acc.isArchived());
            row.put("latestMarketValue", latestVal.map(PlannerAccountValuation::getMarketValue).orElse(null));
            row.put("latestValuationDate", latestVal.map(PlannerAccountValuation::getValuationDate).orElse(null));
            accountViews.add(row);
        }

        BigDecimal moneyIn = BigDecimal.ZERO;
        BigDecimal moneyOut = BigDecimal.ZERO;
        BigDecimal investmentContributions = BigDecimal.ZERO;
        BigDecimal investmentWithdrawals = BigDecimal.ZERO;
        Map<String, BigDecimal> expenseByCategory = new LinkedHashMap<>();

        for (PlannerTransaction t : periodTxns) {
            BigDecimal amt = t.getAmount() != null ? t.getAmount() : BigDecimal.ZERO;
            if ("INCOME".equalsIgnoreCase(t.getType())) {
                moneyIn = moneyIn.add(amt);
                if (investmentAccountIds.contains(t.getAccountId())) {
                    investmentContributions = investmentContributions.add(amt);
                }
            } else if ("EXPENSE".equalsIgnoreCase(t.getType())) {
                moneyOut = moneyOut.add(amt);
                String cat = (t.getCategory() != null && !t.getCategory().isBlank()) ? t.getCategory() : "General";
                expenseByCategory.put(cat, expenseByCategory.getOrDefault(cat, BigDecimal.ZERO).add(amt).setScale(2, RoundingMode.HALF_UP));
                if (investmentAccountIds.contains(t.getAccountId())) {
                    investmentWithdrawals = investmentWithdrawals.add(amt);
                }
            } else if ("TRANSFER".equalsIgnoreCase(t.getType())) {
                if (t.getTransferAccountId() != null && investmentAccountIds.contains(t.getTransferAccountId())) {
                    investmentContributions = investmentContributions.add(amt);
                }
                if (investmentAccountIds.contains(t.getAccountId())) {
                    investmentWithdrawals = investmentWithdrawals.add(amt);
                }
            }
        }

        BigDecimal netCashflow = moneyIn.subtract(moneyOut).setScale(2, RoundingMode.HALF_UP);
        LocalDate upcomingCutoff = now.plusDays(30);
        List<PlannerRecurringRule> upcoming = recurringRepo.findByFirmIdOrderByPausedAscNextRunDateAscIdDesc(target)
                .stream()
                .filter(r -> !r.isPaused() && r.getNextRunDate() != null && !r.getNextRunDate().isAfter(upcomingCutoff))
                .toList();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("from", effFrom);
        summary.put("to", effTo);
        summary.put("totalBalance", totalBalance.setScale(2, RoundingMode.HALF_UP));
        summary.put("moneyIn", moneyIn.setScale(2, RoundingMode.HALF_UP));
        summary.put("moneyOut", moneyOut.setScale(2, RoundingMode.HALF_UP));
        summary.put("netCashflow", netCashflow);
        summary.put("investmentContributions", investmentContributions.setScale(2, RoundingMode.HALF_UP));
        summary.put("investmentWithdrawals", investmentWithdrawals.setScale(2, RoundingMode.HALF_UP));
        summary.put("expenseByCategory", expenseByCategory);
        summary.put("accounts", accountViews);
        summary.put("upcomingRecurring", upcoming);
        summary.put("transactionCount", periodTxns.size());
        return summary;
    }
}
