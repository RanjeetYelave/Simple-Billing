package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerAccountValuation;
import com.billing.simple.billsoft.entities.PlannerCategory;
import com.billing.simple.billsoft.entities.PlannerRecurringRule;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.service.PlannerMoneyService;
import com.billing.simple.billsoft.service.PlannerPdfService;
import com.billing.simple.billsoft.service.UowTrackingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/planner/money")
public class PlannerMoneyController {

    private final PlannerMoneyService moneyService;
    private final PlannerPdfService pdfService;
    private final FirmDetailsRepository firmRepo;

    @Autowired(required = false)
    private UowTrackingService uowTrackingService;

    public PlannerMoneyController(
            PlannerMoneyService moneyService,
            PlannerPdfService pdfService,
            FirmDetailsRepository firmRepo) {
        this.moneyService = moneyService;
        this.pdfService = pdfService;
        this.firmRepo = firmRepo;
    }

    // ── Accounts ──

    @GetMapping("/accounts")
    public List<PlannerAccount> listAccounts(@RequestParam(defaultValue = "false") boolean includeArchived) {
        return moneyService.listAccounts(TenantContext.getCurrentFirmId(), includeArchived);
    }

    @PostMapping("/accounts")
    public PlannerAccount createAccount(@RequestBody PlannerAccount account) {
        return moneyService.createAccount(account);
    }

    @PutMapping("/accounts/{id}")
    public PlannerAccount updateAccount(@PathVariable Long id, @RequestBody PlannerAccount account) {
        return moneyService.updateAccount(id, account);
    }

    @PostMapping("/accounts/{id}/archive")
    public PlannerAccount archiveAccount(@PathVariable Long id, @RequestParam(defaultValue = "true") boolean archived) {
        return moneyService.setAccountArchived(id, archived);
    }

    @GetMapping("/accounts/{id}/valuations")
    public List<PlannerAccountValuation> listValuations(@PathVariable Long id) {
        return moneyService.listValuations(id);
    }

    @PostMapping("/accounts/{id}/valuations")
    public PlannerAccountValuation recordValuation(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        BigDecimal marketValue = payload.get("marketValue") != null
                ? new BigDecimal(payload.get("marketValue").toString())
                : null;
        LocalDate valDate = (payload.get("valuationDate") != null && !payload.get("valuationDate").toString().isBlank())
                ? LocalDate.parse(payload.get("valuationDate").toString())
                : LocalDate.now();
        String notes = payload.get("notes") != null ? payload.get("notes").toString() : null;
        return moneyService.recordValuation(id, marketValue, valDate, notes);
    }

    // ── Transactions ──

    @GetMapping("/transactions")
    public List<PlannerTransaction> listTransactions(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long accountId,
            @RequestParam(required = false) String type) {
        return moneyService.listTransactions(TenantContext.getCurrentFirmId(), from, to, accountId, type);
    }

    @PostMapping("/transactions")
    public PlannerTransaction createTransaction(@RequestBody PlannerTransaction txn) {
        PlannerTransaction saved = moneyService.createTransaction(txn);
        if (uowTrackingService != null && saved != null) {
            uowTrackingService.recordCompletedOperation("EXPENSE_RECORD", saved.getFirmId(),
                    TenantContext.getCurrentEmployeeId(), "PLANNER_TXN", String.valueOf(saved.getId()), null);
        }
        return saved;
    }

    @PutMapping("/transactions/{id}")
    public PlannerTransaction updateTransaction(@PathVariable Long id, @RequestBody PlannerTransaction txn) {
        return moneyService.updateTransaction(id, txn);
    }

    @DeleteMapping("/transactions/{id}")
    public ResponseEntity<Void> deleteTransaction(@PathVariable Long id) {
        return moneyService.deleteTransaction(id) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    // ── Recurring Rules ──

    @GetMapping("/recurring")
    public List<PlannerRecurringRule> listRecurring() {
        return moneyService.listRecurringRules(TenantContext.getCurrentFirmId());
    }

    @PostMapping("/recurring")
    public PlannerRecurringRule createRecurring(@RequestBody PlannerRecurringRule rule) {
        return moneyService.createRecurringRule(rule);
    }

    @PutMapping("/recurring/{id}")
    public PlannerRecurringRule updateRecurring(@PathVariable Long id, @RequestBody PlannerRecurringRule rule) {
        return moneyService.updateRecurringRule(id, rule);
    }

    @PostMapping("/recurring/{id}/pause")
    public PlannerRecurringRule pauseRecurring(@PathVariable Long id, @RequestParam(defaultValue = "true") boolean paused) {
        return moneyService.setRecurringPaused(id, paused);
    }

    @PostMapping("/recurring/{id}/skip")
    public PlannerRecurringRule skipRecurring(@PathVariable Long id) {
        return moneyService.skipNextOccurrence(id);
    }

    @DeleteMapping("/recurring/{id}")
    public ResponseEntity<Void> deleteRecurring(@PathVariable Long id) {
        return moneyService.deleteRecurringRule(id) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    // ── Overview & PDF Statement ──

    @GetMapping("/summary")
    public Map<String, Object> summary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return moneyService.getMoneySummary(TenantContext.getCurrentFirmId(), from, to);
    }

    // ── Categories ──

    @GetMapping("/categories")
    public List<PlannerCategory> listCategories(
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "false") boolean includeArchived) {
        return moneyService.listCategories(TenantContext.getCurrentFirmId(), type, includeArchived);
    }

    @PostMapping("/categories")
    public PlannerCategory createCategory(@RequestBody Map<String, Object> payload) {
        String type = payload.get("type") != null ? payload.get("type").toString() : null;
        String name = payload.get("name") != null ? payload.get("name").toString() : null;
        return moneyService.createCategory(TenantContext.getCurrentFirmId(), type, name);
    }

    @PutMapping("/categories/{id}")
    public PlannerCategory renameCategory(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        String name = payload.get("name") != null ? payload.get("name").toString() : null;
        return moneyService.renameCategory(id, name);
    }

    @PostMapping("/categories/{id}/archive")
    public PlannerCategory archiveCategory(@PathVariable Long id, @RequestParam(defaultValue = "true") boolean archived) {
        return moneyService.setCategoryArchived(id, archived);
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String, String>> handleValidationError(RuntimeException ex) {
        String msg = ex.getMessage() != null ? ex.getMessage() : "Invalid request";
        return ResponseEntity.badRequest().body(Map.of("message", msg, "error", msg));
    }

    @GetMapping("/statement/pdf")
    public ResponseEntity<byte[]> statementPdf(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long accountId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String size,
            @RequestParam(required = false) String format,
            @RequestParam(required = false) String theme,
            @RequestParam(required = false) String color) throws Exception {
        Long firmId = TenantContext.getCurrentFirmId();
        FirmDetails firm = firmId != null ? firmRepo.findById(firmId).orElse(null) : null;
        List<PlannerAccount> accounts = moneyService.listAccounts(firmId, true);
        List<PlannerTransaction> txns = moneyService.listTransactions(firmId, from, to, accountId, type);
        java.math.BigDecimal histOpening = null;
        java.math.BigDecimal histClosing = null;
        if (accountId != null) {
            PlannerAccount filtered = accounts.stream().filter(a -> accountId.equals(a.getId())).findFirst().orElse(null);
            if (filtered != null) {
                java.math.BigDecimal base = filtered.getOpeningBalance() != null ? filtered.getOpeningBalance() : java.math.BigDecimal.ZERO;
                histOpening = base;
                histClosing = base;
                List<PlannerTransaction> allAcctTxns = moneyService.listTransactions(firmId, null, null, accountId, null);
                for (PlannerTransaction t : allAcctTxns) {
                    java.math.BigDecimal amt = t.getAmount() != null ? t.getAmount() : java.math.BigDecimal.ZERO;
                    java.math.BigDecimal delta = java.math.BigDecimal.ZERO;
                    if ("INCOME".equalsIgnoreCase(t.getType())) {
                        delta = amt;
                    } else if ("EXPENSE".equalsIgnoreCase(t.getType())) {
                        delta = amt.negate();
                    } else if ("TRANSFER".equalsIgnoreCase(t.getType())) {
                        if (accountId.equals(t.getAccountId())) delta = delta.subtract(amt);
                        if (accountId.equals(t.getTransferAccountId())) delta = delta.add(amt);
                    }
                    LocalDate d = t.getTransactionDate();
                    if (from != null && d != null && d.isBefore(from)) {
                        histOpening = histOpening.add(delta);
                    }
                    if (to == null || (d != null && !d.isAfter(to))) {
                        histClosing = histClosing.add(delta);
                    }
                }
            }
        }
        byte[] pdf = pdfService.generateMoneyStatementPdf(txns, accounts, from, to, accountId, type,
                histOpening, histClosing, firm, size, format, theme, color);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"money-statement.pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }
}
