package com.billing.simple.billsoft.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.billing.simple.billsoft.dtos.CustomerAnalyticsResponse;
import com.billing.simple.billsoft.dtos.CustomerInvoiceSummary;
import com.billing.simple.billsoft.dtos.FirmAnalyticsResponse;
import com.billing.simple.billsoft.dtos.InvoiceRequest;
import com.billing.simple.billsoft.dtos.InvoiceRequest.Discount;
import com.billing.simple.billsoft.dtos.InvoiceRequestItem;
import com.billing.simple.billsoft.dtos.InvoiceUpdateRequest;
import com.billing.simple.billsoft.engine.InvoiceCalculationEngine;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.entities.Customer;
import com.billing.simple.billsoft.entities.Invoice;
import com.billing.simple.billsoft.entities.InvoiceItem;
import com.billing.simple.billsoft.entities.InvoicePayment;
import com.billing.simple.billsoft.entities.InvoiceStatus;
import com.billing.simple.billsoft.entities.Product;
import com.billing.simple.billsoft.entities.SavedItem;
import com.billing.simple.billsoft.entities.SalesReturn;
import com.billing.simple.billsoft.entities.SalesReturnItem;
import com.billing.simple.billsoft.dtos.SalesReturnRequest;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.CustomerRepository;
import com.billing.simple.billsoft.repo.InvoiceItemRepository;
import com.billing.simple.billsoft.repo.InvoicePaymentRepository;
import com.billing.simple.billsoft.repo.InvoiceRepository;
import com.billing.simple.billsoft.repo.ProductRepository;
import com.billing.simple.billsoft.repo.SalesReturnItemRepository;
import com.billing.simple.billsoft.repo.SalesReturnRepository;
import com.billing.simple.billsoft.repo.StockMovementRepository;

import com.billing.simple.billsoft.entities.NotificationStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

@Slf4j
@Service
public class InvoiceService {

    private final InvoiceRepository invoiceRepo;
    private final InvoiceItemRepository invoiceItemRepo;
    private final CustomerRepository customerRepo;
    private final ProductRepository productRepo;
    private final ProductService productService;
    private final InvoicePaymentRepository invoicePaymentRepo;
    private final AppConfigRepository appConfigRepo;
    private final SalesReturnRepository salesReturnRepo;
    private final SalesReturnItemRepository salesReturnItemRepo;
    private final StockMovementRepository stockMovementRepo;
    private final InvoiceCalculationEngine engine;
    private final Map<String, Invoice> idempotencyCache = new java.util.concurrent.ConcurrentHashMap<>();
    private SavedItemService savedItemService;

    @Autowired(required = false)
    @Lazy
    private NotificationService notificationService;

    @Autowired(required = false)
    private com.billing.simple.billsoft.repo.FirmDetailsRepository firmDetailsRepo;

    @Autowired(required = false)
    private CustomerBalanceService customerBalanceService;

    @Autowired(required = false)
    private DocumentSequenceService sequenceService;

    @Autowired(required = false)
    private com.billing.simple.billsoft.activity.ActivityRecorderService activityRecorder;

    @Autowired(required = false)
    private com.billing.simple.billsoft.repo.InvoiceMigrationRecordRepository migrationRecordRepo;

    @Autowired(required = false)
    private com.billing.simple.billsoft.repo.CustomerPromiseToPayRepository customerPromiseRepo;

    @Autowired(required = false)
    private com.billing.simple.billsoft.repo.PromisePaymentAllocationRepository promiseAllocationRepo;

    @Autowired(required = false)
    private com.billing.simple.billsoft.repo.CustomerPromiseHistoryRepository customerPromiseHistoryRepo;

    @Autowired(required = false)
    @Lazy
    private com.billing.simple.billsoft.forecast.service.ForecastIngestionService forecastIngestionService;

    @Autowired(required = false)
    private UowTrackingService uowTrackingService;

    public void setForecastIngestionService(
            com.billing.simple.billsoft.forecast.service.ForecastIngestionService forecastIngestionService) {
        this.forecastIngestionService = forecastIngestionService;
    }

    public void setCustomerBalanceService(CustomerBalanceService customerBalanceService) {
        this.customerBalanceService = customerBalanceService;
    }

    public void setDocumentSequenceService(DocumentSequenceService sequenceService) {
        this.sequenceService = sequenceService;
    }

    public com.billing.simple.billsoft.entities.FirmDetails resolveFirm(Long firmId) {
        if (firmDetailsRepo == null || firmId == null)
            return null;
        return firmDetailsRepo.findById(firmId).orElse(null);
    }

    // scales
    private static final int SCALE = 2;
    private static final int CALC_SCALE = 10;

    // zero convenience
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE);

    public InvoiceService(
            InvoiceRepository invoiceRepo,
            InvoiceItemRepository invoiceItemRepo,
            CustomerRepository customerRepo,
            ProductRepository productRepo,
            ProductService productService,
            InvoicePaymentRepository invoicePaymentRepo,
            AppConfigRepository appConfigRepo,
            SalesReturnRepository salesReturnRepo,
            SalesReturnItemRepository salesReturnItemRepo,
            StockMovementRepository stockMovementRepo,
            @org.springframework.beans.factory.annotation.Autowired(required = false) SavedItemService savedItemService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) ProductPricingService pricingService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) CustomerBalanceService customerBalanceService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) DocumentSequenceService sequenceService) {
        this.invoiceRepo = invoiceRepo;
        this.invoiceItemRepo = invoiceItemRepo;
        this.customerRepo = customerRepo;
        this.productRepo = productRepo;
        this.productService = productService;
        this.invoicePaymentRepo = invoicePaymentRepo;
        this.appConfigRepo = appConfigRepo;
        this.salesReturnRepo = salesReturnRepo;
        this.salesReturnItemRepo = salesReturnItemRepo;
        this.stockMovementRepo = stockMovementRepo;
        this.savedItemService = savedItemService;
        this.customerBalanceService = customerBalanceService;
        this.sequenceService = sequenceService;
        this.engine = new InvoiceCalculationEngine(pricingService);
    }

    // -------------------------
    // Number generators (atomic monotonic max sequence & read-only peek)
    // -------------------------
    public String peekNextInvoiceNumber(Long firmId) {
        if (sequenceService != null) {
            return sequenceService.peekNextNumber(com.billing.simple.billsoft.service.DocumentType.INVOICE, firmId);
        }
        String configKey = "LAST_INVOICE_SEQ_" + (firmId != null ? firmId : 0);
        long lastSeq = appConfigRepo.findById(configKey)
                .map(AppConfig::getConfigValue)
                .map(v -> {
                    try {
                        return Long.parseLong(v);
                    } catch (Exception e) {
                        return 0L;
                    }
                })
                .orElse(0L);

        if (lastSeq == 0 && firmId != null) {
            long dbMax = 0;
            List<String> numbers = invoiceRepo.findInvoiceNumbersByFirmId(firmId);
            if (numbers != null) {
                for (String num : numbers) {
                    if (num != null && num.trim().startsWith("INV-")) {
                        try {
                            long seq = Long.parseLong(num.trim().substring(4).trim());
                            if (seq > dbMax)
                                dbMax = seq;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            lastSeq = dbMax;
            if (lastSeq > 0) {
                try {
                    AppConfig cfg = appConfigRepo.findById(configKey).orElse(new AppConfig());
                    cfg.setConfigKey(configKey);
                    cfg.setConfigValue(String.valueOf(lastSeq));
                    appConfigRepo.save(cfg);
                } catch (Exception ignored) {
                }
            }
        }

        long nextVal = lastSeq + 1;
        return String.format("INV-%04d", nextVal);
    }

    public synchronized String generateInvoiceNumber(Long firmId) {
        if (sequenceService != null) {
            return sequenceService.generateNextNumber(com.billing.simple.billsoft.service.DocumentType.INVOICE, firmId);
        }
        Long safeFirmId = (firmId != null && firmId > 0) ? firmId : 1L;
        String configKey = "LAST_INVOICE_SEQ_" + safeFirmId;
        long lastSeq = appConfigRepo.findById(configKey)
                .map(AppConfig::getConfigValue)
                .map(v -> {
                    try {
                        return Long.parseLong(v);
                    } catch (Exception e) {
                        return 0L;
                    }
                })
                .orElse(0L);

        if (lastSeq == 0) {
            long dbMax = 0;
            List<String> numbers = invoiceRepo.findInvoiceNumbersByFirmId(safeFirmId);
            if (numbers != null) {
                for (String num : numbers) {
                    if (num != null && num.trim().startsWith("INV-")) {
                        try {
                            long seq = Long.parseLong(num.trim().substring(4).trim());
                            if (seq > dbMax)
                                dbMax = seq;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            lastSeq = dbMax;
        }

        long nextVal = lastSeq + 1;
        String candidate = String.format("INV-%04d", nextVal);
        while (invoiceRepo.existsByInvoiceNumberAndFirmId(candidate, safeFirmId)) {
            nextVal++;
            candidate = String.format("INV-%04d", nextVal);
        }

        try {
            AppConfig cfg = appConfigRepo.findById(configKey).orElse(new AppConfig());
            cfg.setConfigKey(configKey);
            cfg.setConfigValue(String.valueOf(nextVal));
            appConfigRepo.save(cfg);
        } catch (Exception ignored) {
        }
        return candidate;
    }

    public String peekNextEstimateNumber(Long firmId) {
        if (sequenceService != null) {
            return sequenceService.peekNextNumber(com.billing.simple.billsoft.service.DocumentType.ESTIMATE, firmId);
        }
        String configKey = "LAST_ESTIMATE_SEQ_" + (firmId != null ? firmId : 0);
        long lastSeq = appConfigRepo.findById(configKey)
                .map(AppConfig::getConfigValue)
                .map(v -> {
                    try {
                        return Long.parseLong(v);
                    } catch (Exception e) {
                        return 0L;
                    }
                })
                .orElse(0L);

        if (lastSeq == 0 && firmId != null) {
            long dbMax = 0;
            List<String> numbers = invoiceRepo.findEstimateNumbersByFirmId(firmId);
            if (numbers != null) {
                for (String num : numbers) {
                    if (num != null && num.trim().startsWith("EST-")) {
                        try {
                            long seq = Long.parseLong(num.trim().substring(4).trim());
                            if (seq > dbMax)
                                dbMax = seq;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            lastSeq = dbMax;
            if (lastSeq > 0) {
                try {
                    AppConfig cfg = appConfigRepo.findById(configKey).orElse(new AppConfig());
                    cfg.setConfigKey(configKey);
                    cfg.setConfigValue(String.valueOf(lastSeq));
                    appConfigRepo.save(cfg);
                } catch (Exception ignored) {
                }
            }
        }

        long nextVal = lastSeq + 1;
        return String.format("EST-%04d", nextVal);
    }

    public synchronized String generateEstimateNumber(Long firmId) {
        if (sequenceService != null) {
            return sequenceService.generateNextNumber(com.billing.simple.billsoft.service.DocumentType.ESTIMATE,
                    firmId);
        }
        Long safeFirmId = (firmId != null && firmId > 0) ? firmId : 1L;
        String configKey = "LAST_ESTIMATE_SEQ_" + safeFirmId;
        long lastSeq = appConfigRepo.findById(configKey)
                .map(AppConfig::getConfigValue)
                .map(v -> {
                    try {
                        return Long.parseLong(v);
                    } catch (Exception e) {
                        return 0L;
                    }
                })
                .orElse(0L);

        if (lastSeq == 0) {
            long dbMax = 0;
            List<String> numbers = invoiceRepo.findEstimateNumbersByFirmId(safeFirmId);
            if (numbers != null) {
                for (String num : numbers) {
                    if (num != null && num.trim().startsWith("EST-")) {
                        try {
                            long seq = Long.parseLong(num.trim().substring(4).trim());
                            if (seq > dbMax)
                                dbMax = seq;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            lastSeq = dbMax;
        }

        long nextVal = lastSeq + 1;
        String candidate = String.format("EST-%04d", nextVal);
        while (invoiceRepo.existsByEstimateNumberAndFirmId(candidate, safeFirmId)) {
            nextVal++;
            candidate = String.format("EST-%04d", nextVal);
        }

        try {
            AppConfig cfg = appConfigRepo.findById(configKey).orElse(new AppConfig());
            cfg.setConfigKey(configKey);
            cfg.setConfigValue(String.valueOf(nextVal));
            appConfigRepo.save(cfg);
        } catch (Exception ignored) {
        }
        return candidate;
    }

    public void syncSequenceIfApplicable(Long firmId, String number, String prefix, String configKeyPrefix) {
        if (sequenceService != null && number != null) {
            String trimmed = number.trim();
            if (trimmed.startsWith("INV-")) {
                sequenceService.syncSequenceIfApplicable(com.billing.simple.billsoft.service.DocumentType.INVOICE,
                        firmId, trimmed);
                return;
            } else if (trimmed.startsWith("EST-")) {
                sequenceService.syncSequenceIfApplicable(com.billing.simple.billsoft.service.DocumentType.ESTIMATE,
                        firmId, trimmed);
                return;
            } else if (trimmed.startsWith("CN-")) {
                sequenceService.syncSequenceIfApplicable(com.billing.simple.billsoft.service.DocumentType.SALES_RETURN,
                        firmId, trimmed);
                return;
            }
        }
        if (number != null && number.trim().startsWith(prefix)) {
            try {
                long seq = Long.parseLong(number.trim().substring(prefix.length()).trim());
                String configKey = configKeyPrefix + (firmId != null ? firmId : 0);
                long currentSeq = appConfigRepo.findById(configKey)
                        .map(AppConfig::getConfigValue)
                        .map(v -> {
                            try {
                                return Long.parseLong(v);
                            } catch (Exception e) {
                                return 0L;
                            }
                        }).orElse(0L);
                if (seq > currentSeq) {
                    AppConfig cfg = appConfigRepo.findById(configKey).orElse(new AppConfig());
                    cfg.setConfigKey(configKey);
                    cfg.setConfigValue(String.valueOf(seq));
                    appConfigRepo.save(cfg);
                }
            } catch (Exception ignored) {
            }
        }
    }

    // -------------------------
    // Date parser (lenient)
    // -------------------------
    private LocalDateTime parseDateLenient(String s) {
        if (s == null)
            return null;
        try {
            return LocalDateTime.parse(s);
        } catch (Exception e1) {
            try {
                return LocalDateTime.parse(s + ":00");
            } catch (Exception e2) {
                try {
                    LocalDate ld = LocalDate.parse(s);
                    return ld.atStartOfDay();
                } catch (Exception e3) {
                    return null;
                }
            }
        }
    }

    // -------------------------
    // Helpers
    // -------------------------
    private void normalizeStatus(Invoice inv) {
        if (inv.getStatus() == null) {
            inv.setStatus(Boolean.TRUE.equals(inv.getPaid()) ? InvoiceStatus.PAID : InvoiceStatus.UNPAID);
        }
        if (Boolean.TRUE.equals(inv.getPaid()) && (inv.getStatus() == InvoiceStatus.UNPAID
                || inv.getStatus() == InvoiceStatus.OVERDUE || inv.getStatus() == InvoiceStatus.SENT)) {
            inv.setStatus(InvoiceStatus.PAID);
        }
    }

    private BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    @Transactional(readOnly = true)
    public FirmAnalyticsResponse getFirmAnalytics() {
        return getFirmAnalytics(com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId());
    }

    @Transactional(readOnly = true)
    public FirmAnalyticsResponse getFirmAnalytics(Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException("Cross-firm access prohibited");
        }
        Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        if (targetFirmId == null) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Active firm ID is required to generate firm analytics.");
        }
        List<InvoiceStatus> activeStatuses = List.of(InvoiceStatus.FINAL, InvoiceStatus.UNPAID,
                InvoiceStatus.PAID, InvoiceStatus.OVERDUE, InvoiceStatus.SENT);
        List<Invoice> all = invoiceRepo.findInvoicesWithCustomerForAnalytics(targetFirmId, activeStatuses);
        List<Invoice> estimates = invoiceRepo.findAllByFirmIdAndStatusOrderByInvoiceDateAsc(targetFirmId,
                InvoiceStatus.ESTIMATE);
        if (estimates != null) {
            all.addAll(estimates);
        }
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate fyStart = (today.getMonthValue() >= 4)
                ? LocalDate.of(today.getYear(), 4, 1)
                : LocalDate.of(today.getYear() - 1, 4, 1);

        BigDecimal totalBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal totalPaid = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal totalPending = BigDecimal.ZERO.setScale(SCALE);

        BigDecimal todayBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal weekBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal monthBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal yearBusiness = BigDecimal.ZERO.setScale(SCALE);

        Map<Long, FirmAnalyticsResponse.TopCustomer> customerMap = new HashMap<>();

        LocalDate weekStart = today.minusDays(6);

        List<InvoicePayment> allFirmPayments = invoicePaymentRepo
                .findByFirmIdOrderByPaymentDateDescIdDesc(targetFirmId);
        Map<Long, BigDecimal> invoicePaymentMap = new HashMap<>();
        for (InvoicePayment ip : allFirmPayments) {
            if (ip.getInvoiceId() != null && ip.getAmount() != null) {
                invoicePaymentMap.merge(ip.getInvoiceId(), ip.getAmount(), BigDecimal::add);
            }
        }

        List<Object[]> returnAggs = salesReturnRepo.sumRefundTotalsByInvoiceForFirm(targetFirmId);
        Map<Long, BigDecimal> invoiceReturnMap = new HashMap<>();
        if (returnAggs != null) {
            for (Object[] row : returnAggs) {
                if (row[0] != null && row[1] != null) {
                    invoiceReturnMap.put(((Number) row[0]).longValue(), (BigDecimal) row[1]);
                }
            }
        }

        long totalInvoiceCount = 0;
        long paidInvoiceCount = 0;
        long unpaidCount = 0;
        long overdueCount = 0;
        double quotePipelineVal = 0.0;
        long quoteCnt = 0;

        populateConversionStatus(all);
        for (Invoice inv : all) {
            normalizeStatus(inv);

            BigDecimal rawAmt = nz(inv.getTotalAmount());
            if (inv.getStatus() == InvoiceStatus.ESTIMATE) {
                if (!"CONVERTED".equals(inv.getConversionStatus())) {
                    quoteCnt++;
                    quotePipelineVal += rawAmt.doubleValue();
                }
                continue;
            }

            totalInvoiceCount++;

            BigDecimal returnedAmt = invoiceReturnMap.getOrDefault(inv.getId(), BigDecimal.ZERO);
            BigDecimal effectiveAmt = rawAmt.subtract(returnedAmt);
            if (effectiveAmt.compareTo(BigDecimal.ZERO) < 0)
                effectiveAmt = BigDecimal.ZERO;

            totalBusiness = totalBusiness.add(effectiveAmt);

            BigDecimal paidForInv = invoicePaymentMap.getOrDefault(inv.getId(), BigDecimal.ZERO);
            if (paidForInv.compareTo(BigDecimal.ZERO) == 0 && Boolean.TRUE.equals(inv.getPaid())) {
                paidForInv = effectiveAmt;
            }
            if (paidForInv.compareTo(effectiveAmt) > 0) {
                paidForInv = effectiveAmt;
            }

            BigDecimal pendingForInv = effectiveAmt.subtract(paidForInv);
            if (pendingForInv.compareTo(BigDecimal.ZERO) < 0) {
                pendingForInv = BigDecimal.ZERO;
            }

            totalPaid = totalPaid.add(paidForInv);
            totalPending = totalPending.add(pendingForInv);

            boolean isFullyPaid = Boolean.TRUE.equals(inv.getPaid())
                    || inv.getStatus() == InvoiceStatus.PAID
                    || (effectiveAmt.compareTo(BigDecimal.ZERO) > 0 && paidForInv.compareTo(effectiveAmt) >= 0);
            if (isFullyPaid) {
                paidInvoiceCount++;
            }

            InvoiceStatus st = inv.getStatus();
            if (st == InvoiceStatus.UNPAID || st == InvoiceStatus.OVERDUE || st == InvoiceStatus.SENT
                    || st == InvoiceStatus.DRAFT) {
                unpaidCount++;
            }
            if (st == InvoiceStatus.OVERDUE || (inv.getDueDate() != null && inv.getDueDate().isBefore(today)
                    && !Boolean.TRUE.equals(inv.getPaid()) && st != InvoiceStatus.CANCELLED)) {
                overdueCount++;
            }

            LocalDate invDate = inv.getInvoiceDate() != null ? inv.getInvoiceDate().toLocalDate() : null;

            if (invDate != null) {
                if (invDate.isEqual(today))
                    todayBusiness = todayBusiness.add(effectiveAmt);
                if (!invDate.isBefore(weekStart))
                    weekBusiness = weekBusiness.add(effectiveAmt);
                if (invDate.getMonth() == today.getMonth() && invDate.getYear() == today.getYear())
                    monthBusiness = monthBusiness.add(effectiveAmt);
                if (!invDate.isBefore(fyStart) && !invDate.isAfter(today))
                    yearBusiness = yearBusiness.add(effectiveAmt);
            }

            Customer c = inv.getCustomer();
            if (c != null) {
                FirmAnalyticsResponse.TopCustomer agg = customerMap.computeIfAbsent(c.getId(), id -> {
                    FirmAnalyticsResponse.TopCustomer t = new FirmAnalyticsResponse.TopCustomer();
                    t.setCustomerId(c.getId());
                    t.setCustomerName(c.getName());
                    t.setTotalAmount(0.0);
                    t.setPendingAmount(0.0);
                    t.setInvoiceCount(0L);
                    return t;
                });

                agg.setTotalAmount(agg.getTotalAmount() + effectiveAmt.doubleValue());
                agg.setPendingAmount(agg.getPendingAmount() + pendingForInv.doubleValue());
                agg.setInvoiceCount(agg.getInvoiceCount() + 1);
            }
        }

        List<FirmAnalyticsResponse.TopCustomer> topCustomers = new ArrayList<>(customerMap.values());
        topCustomers.sort((a, b) -> Double.compare(
                b.getTotalAmount() != null ? b.getTotalAmount() : 0.0,
                a.getTotalAmount() != null ? a.getTotalAmount() : 0.0));
        if (topCustomers.size() > 5)
            topCustomers = topCustomers.subList(0, 5);

        // Fetch top products directly via aggregate SQL query
        List<Object[]> productAggs = (firmId != null)
                ? invoiceItemRepo.findTopProductsByFirmId(firmId, activeStatuses, PageRequest.of(0, 5))
                : invoiceItemRepo.findTopProductsAll(activeStatuses, PageRequest.of(0, 5));

        List<FirmAnalyticsResponse.TopProduct> topProducts = new ArrayList<>();
        if (productAggs != null) {
            for (Object[] row : productAggs) {
                if (row != null && row.length >= 4 && row[0] != null) {
                    FirmAnalyticsResponse.TopProduct p = new FirmAnalyticsResponse.TopProduct();
                    p.setProductId(((Number) row[0]).longValue());
                    p.setProductName(row[1] != null ? row[1].toString() : "Product");
                    p.setTotalQty(row[2] != null ? ((Number) row[2]).longValue() : 0L);
                    p.setTotalAmount(row[3] != null ? ((Number) row[3]).doubleValue() : 0.0);
                    topProducts.add(p);
                }
            }
        }

        FirmAnalyticsResponse resp = new FirmAnalyticsResponse();
        resp.setTotalBusiness(totalBusiness.doubleValue());
        resp.setTotalPaid(totalPaid.doubleValue());
        resp.setTotalPending(totalPending.doubleValue());

        resp.setTotalInvoiceCount(totalInvoiceCount);
        resp.setPaidInvoiceCount(paidInvoiceCount);
        resp.setUnpaidInvoiceCount(unpaidCount);
        resp.setOverdueInvoiceCount(overdueCount);
        resp.setQuotePipelineValue(quotePipelineVal);
        resp.setQuoteCount(quoteCnt);

        resp.setBusinessToday(todayBusiness.doubleValue());
        resp.setBusinessThisWeek(weekBusiness.doubleValue());
        resp.setBusinessThisMonth(monthBusiness.doubleValue());
        resp.setBusinessThisYear(yearBusiness.doubleValue());

        resp.setTopCustomers(topCustomers);
        resp.setTopProducts(topProducts);

        return resp;
    }

    private void resolveOrCreateProductsForItems(List<InvoiceRequestItem> items, Long firmId) {
        if (items == null || items.isEmpty() || firmId == null) {
            return;
        }

        // Check if any item needs resolution (either productId is null or productId
        // does not belong to firmId)
        boolean anyNeedsResolution = false;
        for (InvoiceRequestItem item : items) {
            if (item == null) {
                continue;
            }
            if (item.getProductId() == null) {
                anyNeedsResolution = true;
                break;
            }
            if (!productRepo.existsByIdAndFirmId(item.getProductId(), firmId)) {
                anyNeedsResolution = true;
                break;
            }
        }

        if (!anyNeedsResolution) {
            return;
        }

        List<Product> firmProducts = new ArrayList<>(productRepo.findByFirmId(firmId));

        for (InvoiceRequestItem item : items) {
            if (item == null) {
                continue;
            }

            // If product already validly belongs to this firm, skip
            if (item.getProductId() != null && productRepo.existsByIdAndFirmId(item.getProductId(), firmId)) {
                continue;
            }

            String rawName = item.getProductName();
            String cleanName = rawName != null ? rawName.trim() : "";
            String normalized = SavedItem.normalizeText(cleanName);

            // If item has a foreign productId
            if (item.getProductId() != null) {
                // If there is no name to reconcile against, leave the foreign productId intact
                // so TenantSecurityException will be thrown by fetchProductsReferencedBy
                if (cleanName.isEmpty() || normalized.isEmpty()) {
                    continue;
                }

                Optional<Product> existingMatch = firmProducts.stream()
                        .filter(p -> !Boolean.TRUE.equals(p.getIsArchived()))
                        .filter(p -> p.getName() != null && SavedItem.normalizeText(p.getName()).equals(normalized))
                        .findFirst();

                if (existingMatch.isPresent()) {
                    item.setProductId(existingMatch.get().getId());
                }
                // If no match found by name in this firm, leave foreign productId intact
                // to trigger TenantSecurityException fail-closed
                continue;
            }

            // item.getProductId() == null: resolve or create by normalized name
            if (cleanName.isEmpty()) {
                continue;
            }

            Optional<Product> existingMatch = firmProducts.stream()
                    .filter(p -> !Boolean.TRUE.equals(p.getIsArchived()))
                    .filter(p -> p.getName() != null && SavedItem.normalizeText(p.getName()).equals(normalized))
                    .findFirst();

            Product effectiveProduct;
            if (existingMatch.isPresent()) {
                effectiveProduct = existingMatch.get();
            } else {
                BigDecimal price = item.getPricePerUnit() != null ? item.getPricePerUnit() : BigDecimal.ZERO;
                String unit = (item.getUnit() != null && !item.getUnit().trim().isEmpty()) ? item.getUnit().trim()
                        : "pcs";
                String hsn = (item.getHsnCode() != null && !item.getHsnCode().trim().isEmpty())
                        ? item.getHsnCode().trim()
                        : null;

                Product newProd = Product.builder()
                        .firmId(firmId)
                        .name(cleanName)
                        .category("UNCATEGORIZED")
                        .itemType("GOODS")
                        .price(price)
                        .costPrice(null)
                        .unit(unit)
                        .hsnCode(hsn)
                        .gstPercentage(item.getGstPercent())
                        .stockQuantity(BigDecimal.ZERO)
                        .minStockLevel(new BigDecimal("5.000"))
                        .inInventory(false)
                        .isArchived(false)
                        .build();

                effectiveProduct = productRepo.save(newProd);
                firmProducts.add(effectiveProduct);
            }

            item.setProductId(effectiveProduct.getId());
        }
    }

    private List<Product> fetchProductsReferencedBy(InvoiceRequest req, InvoiceUpdateRequest uReq) {
        return fetchProductsReferencedBy(req, uReq, false, null);
    }

    private List<Product> fetchProductsReferencedBy(InvoiceRequest req, InvoiceUpdateRequest uReq, boolean forUpdate,
            Long firmId) {
        Set<Long> ids = new HashSet<>();
        if (req != null && req.getItems() != null) {
            req.getItems().stream()
                    .map(InvoiceRequestItem::getProductId)
                    .filter(Objects::nonNull)
                    .forEach(ids::add);
        }
        if (uReq != null && uReq.getItems() != null) {
            uReq.getItems().stream()
                    .map(InvoiceRequestItem::getProductId)
                    .filter(Objects::nonNull)
                    .forEach(ids::add);
        }
        if (ids.isEmpty())
            return Collections.emptyList();
        if (firmId != null) {
            List<Product> found = forUpdate
                    ? productRepo.findByIdInAndFirmIdForUpdate(ids, firmId)
                    : productRepo.findByIdInAndFirmId(ids, firmId);
            if (found.size() < ids.size()) {
                throw new com.billing.simple.billsoft.security.TenantSecurityException(
                        "One or more products referenced do not exist or belong to a different firm.");
            }
            if (req != null) {
                for (Product p : found) {
                    if (Boolean.TRUE.equals(p.getIsArchived())) {
                        throw new IllegalStateException(
                                "Cannot use archived product '" + p.getName()
                                        + "' in a new invoice or quotation. Restore it first.");
                    }
                }
            }
            return found;
        }
        if (forUpdate) {
            return productRepo.findByIdInForUpdate(ids);
        }
        Iterable<Product> found = productRepo.findAllById(ids);
        List<Product> list = new ArrayList<>();
        found.forEach(list::add);
        return list;
    }

    private Customer resolveCustomerForFirm(Long requestedCustomerId, Long effectiveFirmId) {
        if (requestedCustomerId == null) {
            return null;
        }
        Customer customer = (effectiveFirmId != null
                ? customerRepo.findByIdAndFirmId(requestedCustomerId, effectiveFirmId)
                : customerRepo.findById(requestedCustomerId)).orElse(null);
        if (customer != null) {
            return customer;
        }
        throw new com.billing.simple.billsoft.security.TenantSecurityException(
                "Customer not found or does not belong to firm: " + requestedCustomerId);
    }

    private Customer resolveOrCreateCustomerForFirm(InvoiceRequest request, Long effectiveFirmId) {
        if (request == null) {
            return null;
        }
        if (request.getCustomerId() != null) {
            return resolveCustomerForFirm(request.getCustomerId(), effectiveFirmId);
        }
        if (request.getCustomerName() != null && !request.getCustomerName().trim().isEmpty()
                && effectiveFirmId != null) {
            String name = request.getCustomerName().trim();
            String phone = (request.getCustomerPhone() != null && !request.getCustomerPhone().trim().isEmpty())
                    ? request.getCustomerPhone().trim()
                    : null;
            if (phone != null) {
                Optional<Customer> byPhone = customerRepo.findFirstByFirmIdAndPhone(effectiveFirmId, phone);
                if (byPhone.isPresent()) {
                    Customer matched = byPhone.get();
                    if (matched.getName() != null && matched.getName().trim().equalsIgnoreCase(name)) {
                        return matched;
                    }
                }
            }
            Optional<Customer> byName = customerRepo.findFirstByFirmIdAndNameIgnoreCase(effectiveFirmId, name);
            if (byName.isPresent()) {
                return byName.get();
            }
            Customer newCust = new Customer();
            newCust.setFirmId(effectiveFirmId);
            newCust.setName(name);
            newCust.setPhone(phone);
            newCust.setAddress((request.getCustomerAddress() != null && !request.getCustomerAddress().trim().isEmpty())
                    ? request.getCustomerAddress().trim()
                    : null);
            newCust.setEmail((request.getCustomerEmail() != null && !request.getCustomerEmail().trim().isEmpty())
                    ? request.getCustomerEmail().trim()
                    : null);
            newCust.setGstin((request.getCustomerGstin() != null && !request.getCustomerGstin().trim().isEmpty())
                    ? request.getCustomerGstin().trim().toUpperCase()
                    : null);
            return customerRepo.save(newCust);
        }
        return null;
    }

    // -------------------------
    // CREATE (persist)
    // -------------------------
    @Transactional(rollbackFor = Exception.class)
    public Invoice createInvoice(InvoiceRequest request) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (currentFirmId != null && request.getFirmId() != null && !currentFirmId.equals(request.getFirmId())) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Cannot create invoice for a different firm: " + request.getFirmId());
        }
        Long effectiveFirmId = currentFirmId != null ? currentFirmId : request.getFirmId();
        if (effectiveFirmId == null) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "firmId is required to create an invoice");
        }
        request.setFirmId(effectiveFirmId);

        if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank()) {
            String ikey = effectiveFirmId + ":" + request.getIdempotencyKey().trim();
            Invoice cached = idempotencyCache.get(ikey);
            if (cached != null) {
                return cached;
            }
        }

        if (request.getItems() == null) {
            request.setItems(Collections.emptyList());
        }
        boolean compositeStarted = false;
        if (uowTrackingService != null && request.getStatus() != InvoiceStatus.DRAFT
                && request.getStatus() != InvoiceStatus.CANCELLED) {
            String compositeOp = request.getStatus() == InvoiceStatus.ESTIMATE ? "QUOTATION_CREATE"
                    : "INVOICE_FINALIZE";
            uowTrackingService.beginComposite(compositeOp, effectiveFirmId,
                    com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId());
            compositeStarted = true;
        }

        com.billing.simple.billsoft.activity.ActivityContext.registerRollbackHookIfActive(
                activityRecorder, "InvoiceService", "createInvoice");

        // Basic validation: invoice-level discount & items
        validateInvoiceDiscount(request.getInvoiceDiscount());
        validateInvoiceItems(request.getItems());

        // Load customer if provided or resolve/auto-create if customerName provided
        Customer customer = resolveOrCreateCustomerForFirm(request, effectiveFirmId);
        if (customer != null) {
            request.setCustomerId(customer.getId());
        }

        // Determine effective status
        InvoiceStatus status = request.getStatus();
        if (status == null || status == InvoiceStatus.FINAL) {
            if (Boolean.TRUE.equals(request.getPaid())) {
                status = InvoiceStatus.PAID;
            } else {
                status = InvoiceStatus.UNPAID;
            }
            request.setStatus(status);
        } else if (Boolean.TRUE.equals(request.getPaid()) && status != InvoiceStatus.ESTIMATE
                && status != InvoiceStatus.DRAFT) {
            status = InvoiceStatus.PAID;
            request.setStatus(status);
        }

        Invoice invoice = new Invoice();
        invoice.setFirmId(effectiveFirmId);
        invoice.setPaid(status == InvoiceStatus.PAID);

        // Populate customer snapshot fields for finalized documents (DRAFT & ESTIMATE
        // remain mutable without snapshots)
        if (customer != null) {
            invoice.setCustomer(customer);
            if (status != InvoiceStatus.DRAFT && status != InvoiceStatus.ESTIMATE) {
                invoice.setCustomerNameSnapshot(customer.getName());
                invoice.setCustomerPhoneSnapshot(customer.getPhone());
                invoice.setCustomerAddressSnapshot(customer.getAddress());
                invoice.setCustomerGstinSnapshot(customer.getGstin());
            }
        } else if (request.getCustomerName() != null && !request.getCustomerName().isBlank()) {
            if (status != InvoiceStatus.DRAFT && status != InvoiceStatus.ESTIMATE) {
                invoice.setCustomerNameSnapshot(request.getCustomerName().trim());
                invoice.setCustomerPhoneSnapshot(
                        request.getCustomerPhone() != null && !request.getCustomerPhone().isBlank()
                                ? request.getCustomerPhone().trim()
                                : null);
                invoice.setCustomerAddressSnapshot(
                        request.getCustomerAddress() != null && !request.getCustomerAddress().isBlank()
                                ? request.getCustomerAddress().trim()
                                : null);
                invoice.setCustomerGstinSnapshot(
                        request.getCustomerGstin() != null && !request.getCustomerGstin().isBlank()
                                ? request.getCustomerGstin().trim().toUpperCase()
                                : null);
            }
        }

        boolean allocatedInvoiceSeq = false;
        boolean allocatedEstimateSeq = false;

        // identifiers (Option B behaviour)
        if (status == InvoiceStatus.ESTIMATE) {
            // Estimate: ONLY estimateNumber, NO invoiceNumber
            if (request.getEstimateNumber() != null && !request.getEstimateNumber().isBlank()) {
                String estNo = request.getEstimateNumber().trim();
                if (invoiceRepo.existsByEstimateNumberAndFirmId(estNo, effectiveFirmId)) {
                    if (Boolean.FALSE.equals(request.getManualEstimateNumber())) {
                        // Provisional number collided: safely allocate next sequence
                        estNo = generateEstimateNumber(effectiveFirmId);
                        allocatedEstimateSeq = true;
                        request.setEstimateNumber(estNo);
                    } else {
                        throw new IllegalArgumentException(
                                "Estimate number '" + estNo + "' already exists for this firm.");
                    }
                }
                invoice.setEstimateNumber(estNo);
            } else {
                invoice.setEstimateNumber(generateEstimateNumber(effectiveFirmId));
                allocatedEstimateSeq = true;
                request.setEstimateNumber(invoice.getEstimateNumber()); // keep dto consistent
            }
            invoice.setInvoiceNumber(null);
        } else {
            // Final/invoice: MUST have invoiceNumber, estimateNumber optional
            String invNo = request.getInvoiceNumber();
            if (invNo == null || invNo.isBlank()) {
                invNo = generateInvoiceNumber(effectiveFirmId);
                allocatedInvoiceSeq = true;
                request.setInvoiceNumber(invNo);
            } else {
                invNo = invNo.trim();
                if (invoiceRepo.existsByInvoiceNumberAndFirmId(invNo, effectiveFirmId)) {
                    if (Boolean.FALSE.equals(request.getManualInvoiceNumber())) {
                        // Provisional number collided: safely allocate next sequence
                        invNo = generateInvoiceNumber(effectiveFirmId);
                        allocatedInvoiceSeq = true;
                        request.setInvoiceNumber(invNo);
                    } else {
                        throw new IllegalArgumentException(
                                "Invoice number '" + invNo + "' already exists for this firm.");
                    }
                }
            }
            invoice.setInvoiceNumber(invNo);

            // if caller accidentally sent estimateNumber also, keep it but it's not
            // required
            if (request.getEstimateNumber() != null && !request.getEstimateNumber().isBlank()) {
                invoice.setEstimateNumber(request.getEstimateNumber().trim());
            } else {
                invoice.setEstimateNumber(null);
            }
        }

        try {
            // Resolve or create canonical products for unlinked invoice items
            resolveOrCreateProductsForItems(request.getItems(), effectiveFirmId);

            // fetch product data once (lock if stock-affecting)
            boolean lockStock = isStockAffecting(status);
            List<Product> products = fetchProductsReferencedBy(request, null, lockStock, effectiveFirmId);
            for (Product p : products) {
                if (p.getFirmId() != null && !p.getFirmId().equals(effectiveFirmId)) {
                    throw new com.billing.simple.billsoft.security.TenantSecurityException(
                            "Product " + p.getName() + " (ID " + p.getId() + ") belongs to a different firm.");
                }
            }

            // delegate calculations to engine (isUpdateMode=false)
            Invoice calculated = engine.calculate(invoice, customer, products, request, false,
                    resolveFirm(effectiveFirmId));
            if (status == InvoiceStatus.PAID) {
                calculated.setPaid(true);
                calculated.setStatus(InvoiceStatus.PAID);
            } else if (status == InvoiceStatus.UNPAID) {
                calculated.setPaid(false);
                calculated.setStatus(InvoiceStatus.UNPAID);
            }
            Invoice saved = invoiceRepo.save(calculated);
            syncForecastForInvoice(saved);

            if (saved.getInvoiceNumber() != null) {
                syncSequenceIfApplicable(saved.getFirmId(), saved.getInvoiceNumber(), "INV-", "LAST_INVOICE_SEQ_");
            }
            if (saved.getEstimateNumber() != null) {
                syncSequenceIfApplicable(saved.getFirmId(), saved.getEstimateNumber(), "EST-", "LAST_ESTIMATE_SEQ_");
            }

            // If this invoice is converted from a quotation/estimate, link the quotation
            if (request.getConvertedInvoiceId() != null) {
                Invoice linkedEstimate = (effectiveFirmId != null
                        ? invoiceRepo.findByIdAndFirmIdForUpdate(request.getConvertedInvoiceId(), effectiveFirmId)
                        : invoiceRepo.findByIdForUpdate(request.getConvertedInvoiceId()))
                        .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                                "Converted quotation not found for firm: " + request.getConvertedInvoiceId()));
                if (linkedEstimate.getConvertedInvoiceId() != null
                        && !linkedEstimate.getConvertedInvoiceId().equals(saved.getId())) {
                    boolean activeInvoiceExists = (effectiveFirmId != null)
                            ? invoiceRepo.existsByIdAndFirmId(linkedEstimate.getConvertedInvoiceId(), effectiveFirmId)
                            : invoiceRepo.existsById(linkedEstimate.getConvertedInvoiceId());
                    if (activeInvoiceExists) {
                        throw new RuntimeException("This quotation has already been converted to invoice #"
                                + linkedEstimate.getConvertedInvoiceId());
                    }
                }
                linkedEstimate.setConvertedInvoiceId(saved.getId());
                linkedEstimate.setConversionStatus("CONVERTED");
                invoiceRepo.save(linkedEstimate);
            }

            // Deduct inventory stock for finalized sales invoices (skip for DRAFT,
            // ESTIMATE, CANCELLED)
            if (isStockAffecting(saved.getStatus())) {
                deductInventoryStockForInvoice(saved, Boolean.TRUE.equals(request.getAllowOutOfStock()));
            }

            if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank()) {
                idempotencyCache.put(effectiveFirmId + ":" + request.getIdempotencyKey().trim(), saved);
            }

            if (uowTrackingService != null && saved != null
                    && saved.getStatus() != InvoiceStatus.DRAFT && saved.getStatus() != InvoiceStatus.CANCELLED) {
                String opType = saved.getStatus() == InvoiceStatus.ESTIMATE ? "QUOTATION_CREATE" : "INVOICE_FINALIZE";
                String idempKey = (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank())
                        ? opType + ":" + effectiveFirmId + ":IDEMP:" + request.getIdempotencyKey().trim()
                        : null;
                uowTrackingService.recordCompletedOperation(
                        opType,
                        saved.getFirmId(),
                        com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
                        "INVOICE",
                        String.valueOf(saved.getId()),
                        idempKey);
            }

            return saved;
        } catch (Exception e) {
            // Sequence numbers are strictly monotonic and never rolled back (AUDIT-008)
            throw e;
        } finally {
            if (compositeStarted && uowTrackingService != null) {
                uowTrackingService.endComposite();
            }
        }
    }

    // convenience: create estimate
    @Transactional(rollbackFor = Exception.class)
    public Invoice createEstimate(InvoiceRequest request) {
        request.setStatus(InvoiceStatus.ESTIMATE);
        if (request.getEstimateNumber() == null || request.getEstimateNumber().isBlank()) {
            request.setEstimateNumber(generateEstimateNumber(request.getFirmId()));
        }
        // IMPORTANT: do NOT set invoiceNumber here; createInvoice() will treat ESTIMATE
        // correctly
        return createInvoice(request);
    }

    // -------------------------
    // PREVIEW (no persist)
    // -------------------------
    public Invoice previewInvoice(InvoiceRequest request) {
        if (request.getItems() == null)
            request.setItems(Collections.emptyList());

        // Validation for invoice-level discount & items
        validateInvoiceDiscount(request.getInvoiceDiscount());
        validateInvoiceItems(request.getItems());

        Customer customer = null;
        if (request.getCustomerId() != null) {
            customer = customerRepo.findById(request.getCustomerId()).orElse(null);
        } else if (request.getCustomerName() != null && !request.getCustomerName().trim().isEmpty()) {
            customer = new Customer();
            customer.setName(request.getCustomerName().trim());
            customer.setPhone(request.getCustomerPhone());
            customer.setAddress(request.getCustomerAddress());
            customer.setEmail(request.getCustomerEmail());
            customer.setGstin(request.getCustomerGstin());
            customer.setFirmId(request.getFirmId());
        }

        InvoiceStatus status = request.getStatus();
        if (status == null) {
            status = InvoiceStatus.FINAL;
            request.setStatus(status);
        }

        Invoice invoice = new Invoice();
        Long firmId = request.getFirmId();

        if (status == InvoiceStatus.ESTIMATE) {
            String estNo = request.getEstimateNumber();
            if (estNo == null || estNo.isBlank()) {
                estNo = peekNextEstimateNumber(firmId);
                request.setEstimateNumber(estNo);
            }
            invoice.setEstimateNumber(estNo);
            invoice.setInvoiceNumber(null);
        } else {
            String invNo = request.getInvoiceNumber();
            if (invNo == null || invNo.isBlank()) {
                invNo = peekNextInvoiceNumber(firmId);
                request.setInvoiceNumber(invNo);
            }
            invoice.setInvoiceNumber(invNo);
            invoice.setEstimateNumber(request.getEstimateNumber());
        }

        List<Product> products = fetchProductsReferencedBy(request, null, false, firmId);
        for (Product p : products) {
            if (p.getFirmId() != null && !p.getFirmId().equals(firmId)) {
                throw new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Product " + p.getName() + " (ID " + p.getId() + ") belongs to a different firm.");
            }
        }
        Invoice calc = engine.calculate(invoice, customer, products, request, false, resolveFirm(firmId));
        calc.setId(null);
        return calc;
    }

    // -------------------------
    // GET / LIST / DELETE
    // -------------------------
    public List<Invoice> getAll(Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException("Cross-firm access prohibited");
        }
        Long targetFirmId = (authoritativeFirmId != null) ? authoritativeFirmId : firmId;
        List<Invoice> all = (targetFirmId != null)
                ? invoiceRepo.findByFirmIdAndCustomerNameContainingIgnoreCase(targetFirmId, "")
                : Collections.emptyList();
        all.forEach(this::normalizeStatus);
        return all;
    }

    public List<Invoice> getAll() {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        List<Invoice> all = currentFirmId != null ? invoiceRepo.findByFirmId(currentFirmId) : Collections.emptyList();
        all.forEach(this::normalizeStatus);
        return all;
    }

    public Invoice getById(Long id) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Invoice inv = (currentFirmId != null
                ? invoiceRepo.findByIdAndFirmId(id, currentFirmId)
                : invoiceRepo.findById(id)).orElse(null);
        if (inv == null)
            return null;
        normalizeStatus(inv);
        populateConversionStatus(inv);
        return inv;
    }

    public Invoice getByIdUnscoped(Long id) {
        Invoice inv = invoiceRepo.findById(id).orElse(null);
        if (inv == null)
            return null;
        normalizeStatus(inv);
        populateConversionStatus(inv);
        return inv;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean delete(Long id) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Invoice inv = (currentFirmId != null
                ? invoiceRepo.findByIdAndFirmId(id, currentFirmId)
                : invoiceRepo.findById(id)).orElse(null);
        if (inv == null)
            return false;
        // Prevent deleting an estimate that has already been converted to an invoice
        if (inv.getConvertedInvoiceId() != null) {
            boolean activeInvoiceExists = (currentFirmId != null)
                    ? invoiceRepo.existsByIdAndFirmId(inv.getConvertedInvoiceId(), currentFirmId)
                    : invoiceRepo.existsById(inv.getConvertedInvoiceId());
            if (activeInvoiceExists) {
                throw new RuntimeException("Cannot delete this estimate as it has already been converted to invoice #"
                        + inv.getConvertedInvoiceId());
            }
        }

        // AUDIT-029: Reject physical deletion if active sales returns or credit notes
        // exist
        List<SalesReturn> returns = (currentFirmId != null)
                ? salesReturnRepo.findByInvoiceIdAndFirmIdOrderByCreatedAtDesc(id, currentFirmId)
                : salesReturnRepo.findByInvoiceIdOrderByCreatedAtDesc(id);
        if (!returns.isEmpty()) {
            throw new IllegalStateException(
                    "Cannot delete invoice #" + (inv.getInvoiceNumber() != null ? inv.getInvoiceNumber() : id)
                            + " because active credit notes/sales returns exist. Please cancel the invoice instead.");
        }

        List<InvoicePayment> payments = currentFirmId != null
                ? invoicePaymentRepo.findByInvoiceIdAndFirmIdOrderByPaymentDateAscIdAsc(id, currentFirmId)
                : invoicePaymentRepo.findByInvoiceIdOrderByPaymentDateAscIdAsc(id);
        if (!payments.isEmpty()) {
            invoicePaymentRepo.deleteAll(payments);
        }

        // Restore inventory stock if an active invoice is deleted (skip DRAFT,
        // ESTIMATE, CANCELLED)
        if (isStockAffecting(inv.getStatus())) {
            restorePhysicallyDeductedStock(inv, "Invoice deleted - stock restored");
        }

        salesReturnItemRepo.nullifyInvoiceItemReferencesByInvoiceId(id);
        if (migrationRecordRepo != null) {
            List<com.billing.simple.billsoft.entities.InvoiceMigrationRecord> migRecords = migrationRecordRepo
                    .findByInvoiceIdOrderByCreatedAtDesc(id);
            if (migRecords != null && !migRecords.isEmpty()) {
                migrationRecordRepo.deleteAll(migRecords);
            }
        }
        invoiceRepo.delete(inv);
        if (forecastIngestionService != null && inv.getFirmId() != null) {
            try {
                forecastIngestionService.handleInvoiceDeleted(inv.getFirmId(), id);
            } catch (Exception e) {
                log.error("Failed to sync forecast deletion for invoice {}: {}", id, e.getMessage());
            }
        }
        if (notificationService != null && inv.getId() != null) {
            notificationService.resolveByEventKey(inv.getFirmId(), "billing:invoice:overdue:" + inv.getId(),
                    NotificationStatus.DISMISSED);
        }
        return true;
    }

    private void syncForecastForInvoice(Invoice invoice) {
        if (forecastIngestionService != null && invoice != null && invoice.getId() != null) {
            try {
                forecastIngestionService.syncInvoice(invoice);
            } catch (Exception e) {
                log.error("Failed to sync forecast for invoice {}: {}", invoice.getId(), e.getMessage());
            }
        }
    }

    public boolean isStockAffecting(InvoiceStatus status) {
        return status != null && status != InvoiceStatus.ESTIMATE && status != InvoiceStatus.DRAFT
                && status != InvoiceStatus.CANCELLED;
    }

    private void restorePhysicallyDeductedStock(Invoice inv, String reasonNote) {
        if (inv == null || inv.getId() == null)
            return;
        String invNo = inv.getInvoiceNumber();
        String invIdStr = String.valueOf(inv.getId());
        Long firmId = inv.getFirmId();

        Map<Long, BigDecimal> netDeductedByProduct = new HashMap<>();
        List<Object[]> movAggs = stockMovementRepo.sumQuantityChangeByProductIdForInvoice(firmId, invNo, invIdStr);
        if (movAggs != null) {
            for (Object[] row : movAggs) {
                if (row[0] != null && row[1] != null) {
                    Long pId = ((Number) row[0]).longValue();
                    BigDecimal netChange = (BigDecimal) row[1];
                    if (netChange.compareTo(BigDecimal.ZERO) < 0) {
                        netDeductedByProduct.put(pId, netChange.abs());
                    }
                }
            }
        }
        if (netDeductedByProduct.isEmpty() && inv.getItems() != null) {
            for (InvoiceItem it : inv.getItems()) {
                if (it.getProduct() != null && it.getProduct().getId() != null && it.getQty() != null
                        && it.getQty() > 0) {
                    netDeductedByProduct.merge(it.getProduct().getId(), BigDecimal.valueOf(it.getQty()),
                            BigDecimal::add);
                }
            }
        }

        Map<Long, Integer> returnedByProduct = new HashMap<>();
        List<Object[]> returnAggs = salesReturnItemRepo.sumReturnedQtyByProductIdForInvoice(inv.getId());
        if (returnAggs != null) {
            for (Object[] row : returnAggs) {
                if (row[0] != null && row[1] != null) {
                    returnedByProduct.put(((Number) row[0]).longValue(), ((Number) row[1]).intValue());
                }
            }
        }

        for (Map.Entry<Long, BigDecimal> entry : netDeductedByProduct.entrySet()) {
            Long prodId = entry.getKey();
            BigDecimal physicallyDeducted = entry.getValue();
            int alreadyReturned = returnedByProduct.getOrDefault(prodId, 0);
            BigDecimal restorable = physicallyDeducted.subtract(BigDecimal.valueOf(alreadyReturned));
            if (restorable.compareTo(BigDecimal.ZERO) > 0) {
                productService.recordStockMovement(
                        prodId,
                        firmId,
                        "INVOICE_CANCELLED",
                        restorable,
                        "INVOICE",
                        invNo != null ? invNo : invIdStr,
                        reasonNote != null ? reasonNote : "Invoice stock restored");
            }
        }
    }

    // -------------------------
    // UPDATE FULL
    // -------------------------
    @Transactional(rollbackFor = Exception.class)
    public Invoice updateFullInvoice(Long id, InvoiceUpdateRequest req) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Invoice existing = (currentFirmId != null
                ? invoiceRepo.findByIdAndFirmId(id, currentFirmId)
                : invoiceRepo.findById(id))
                .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Invoice not found in firm: " + id));

        if (req != null && req.getIdempotencyKey() != null && !req.getIdempotencyKey().isBlank()) {
            String ikey = existing.getFirmId() + ":" + req.getIdempotencyKey().trim();
            Invoice cached = idempotencyCache.get(ikey);
            if (cached != null) {
                return cached;
            }
        }

        InvoiceStatus oldStatus = existing.getStatus();
        InvoiceStatus targetStatus = req.getStatus() != null ? req.getStatus() : oldStatus;

        // Query sales returns for this invoice
        Map<Long, Integer> returnedByProduct = new HashMap<>();
        List<Object[]> returnAggs = salesReturnItemRepo.sumReturnedQtyByProductIdForInvoice(id);
        if (returnAggs != null) {
            for (Object[] row : returnAggs) {
                if (row[0] != null && row[1] != null) {
                    returnedByProduct.put(((Number) row[0]).longValue(), ((Number) row[1]).intValue());
                }
            }
        }

        // Validate that requested items do not reduce quantity below returned quantity
        if (req.getItems() != null && !returnedByProduct.isEmpty()) {
            Map<Long, Integer> newQtyByProduct = new HashMap<>();
            for (InvoiceRequestItem ri : req.getItems()) {
                if (ri.getProductId() != null && ri.getQty() != null) {
                    newQtyByProduct.merge(ri.getProductId(), ri.getQty(), Integer::sum);
                }
            }
            for (Map.Entry<Long, Integer> entry : returnedByProduct.entrySet()) {
                Long pId = entry.getKey();
                int retQty = entry.getValue();
                int newQty = newQtyByProduct.getOrDefault(pId, 0);
                if (newQty < retQty) {
                    throw new IllegalArgumentException("Cannot reduce quantity of product ID " + pId
                            + " below returned quantity (" + retQty + ")");
                }
            }
        }

        // Snapshot current physically deducted quantities from StockMovement for this
        // invoice
        Map<Long, BigDecimal> netDeductedByProduct = new HashMap<>();
        List<Object[]> movAggs = stockMovementRepo.sumQuantityChangeByProductIdForInvoice(
                existing.getFirmId(), existing.getInvoiceNumber(), String.valueOf(existing.getId()));
        if (movAggs != null) {
            for (Object[] row : movAggs) {
                if (row[0] != null && row[1] != null) {
                    Long pId = ((Number) row[0]).longValue();
                    BigDecimal netChange = (BigDecimal) row[1];
                    if (netChange.compareTo(BigDecimal.ZERO) < 0) {
                        netDeductedByProduct.put(pId, netChange.abs());
                    }
                }
            }
        }

        // Nullify foreign key references in sales_return_items before items are
        // replaced or deleted
        salesReturnItemRepo.nullifyInvoiceItemReferencesByInvoiceId(id);

        InvoiceRequest engineReq = new InvoiceRequest();
        engineReq.setCustomerId(req.getCustomerId());
        engineReq.setInvoiceDate(req.getInvoiceDate());
        engineReq.setCustomerNote(req.getCustomerNote() != null ? req.getCustomerNote() : req.getNotes());
        engineReq.setTermsAndConditions(req.getTermsAndConditions());
        engineReq.setPaymentMethod(req.getPaymentMethod());
        engineReq.setCurrency(req.getCurrency());
        engineReq.setTags(req.getTags());
        engineReq.setStatus(targetStatus);
        engineReq.setEstimateNumber(req.getEstimateNumber());
        engineReq.setDueDate(req.getDueDate());
        engineReq.setPaid(req.getPaid());
        engineReq.setRoundOff(req.getRoundOff());
        engineReq.setInvoiceDiscount(req.getInvoiceDiscount());
        engineReq.setItems(req.getItems());

        Customer cust = null;
        if (Boolean.TRUE.equals(req.getClearCustomer())) {
            existing.setCustomer(null);
            existing.setCustomerNameSnapshot(null);
            existing.setCustomerPhoneSnapshot(null);
            existing.setCustomerAddressSnapshot(null);
            existing.setCustomerGstinSnapshot(null);
        } else {
            cust = (req.getCustomerId() != null)
                    ? resolveCustomerForFirm(req.getCustomerId(), existing.getFirmId())
                    : existing.getCustomer();
            if (cust != null) {
                if (Boolean.TRUE.equals(req.getUpdateCanonicalCustomer())) {
                    if (req.getCustomerName() != null && !req.getCustomerName().isBlank()) {
                        cust.setName(req.getCustomerName().trim());
                    }
                    if (req.getCustomerPhone() != null) {
                        cust.setPhone(req.getCustomerPhone().trim());
                    }
                    if (req.getCustomerAddress() != null) {
                        cust.setAddress(req.getCustomerAddress().trim());
                    }
                    if (req.getCustomerGstin() != null) {
                        cust.setGstin(req.getCustomerGstin().trim().toUpperCase());
                    }
                    if (req.getCustomerEmail() != null) {
                        cust.setEmail(req.getCustomerEmail().trim());
                    }
                    cust = customerRepo.save(cust);
                }
            }
            if (targetStatus != InvoiceStatus.DRAFT && targetStatus != InvoiceStatus.ESTIMATE) {
                if (req.getCustomerName() != null && !req.getCustomerName().isBlank()) {
                    existing.setCustomerNameSnapshot(req.getCustomerName().trim());
                } else if (cust != null && existing.getCustomerNameSnapshot() == null) {
                    existing.setCustomerNameSnapshot(cust.getName());
                }
                if (req.getCustomerPhone() != null) {
                    existing.setCustomerPhoneSnapshot(req.getCustomerPhone().trim());
                } else if (cust != null && existing.getCustomerPhoneSnapshot() == null) {
                    existing.setCustomerPhoneSnapshot(cust.getPhone());
                }
                if (req.getCustomerAddress() != null) {
                    existing.setCustomerAddressSnapshot(req.getCustomerAddress().trim());
                } else if (cust != null && existing.getCustomerAddressSnapshot() == null) {
                    existing.setCustomerAddressSnapshot(cust.getAddress());
                }
                if (req.getCustomerGstin() != null) {
                    existing.setCustomerGstinSnapshot(req.getCustomerGstin().trim().toUpperCase());
                } else if (cust != null && existing.getCustomerGstinSnapshot() == null) {
                    existing.setCustomerGstinSnapshot(cust.getGstin());
                }
            }
        }

        if (req.getEstimateNumber() != null) {
            existing.setEstimateNumber(req.getEstimateNumber().isBlank() ? null : req.getEstimateNumber().trim());
        }

        if (req.getInvoiceDate() != null) {
            LocalDateTime dt = parseDateLenient(req.getInvoiceDate());
            if (dt != null)
                existing.setInvoiceDate(dt);
        }

        if (req.getItems() != null) {
            resolveOrCreateProductsForItems(req.getItems(), existing.getFirmId());
        }

        boolean lockStock = isStockAffecting(existing.getStatus())
                || (req.getStatus() != null && isStockAffecting(req.getStatus()));
        List<Product> products = fetchProductsReferencedBy(null, req, lockStock, existing.getFirmId());
        for (Product p : products) {
            if (p.getFirmId() != null && !p.getFirmId().equals(existing.getFirmId())) {
                throw new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Product " + p.getName() + " (ID " + p.getId() + ") belongs to a different firm.");
            }
        }

        Invoice calculated = engine.calculate(existing, cust, products, engineReq, true,
                resolveFirm(existing.getFirmId()));
        calculated.setStatus(targetStatus);
        if (targetStatus == InvoiceStatus.PAID) {
            calculated.setPaid(true);
        } else if (targetStatus == InvoiceStatus.UNPAID || targetStatus == InvoiceStatus.FINAL
                || targetStatus == InvoiceStatus.DRAFT || targetStatus == InvoiceStatus.CANCELLED) {
            calculated.setPaid(false);
        }

        Invoice saved = invoiceRepo.save(calculated);
        syncForecastForInvoice(saved);

        // Reconcile inventory lifecycle
        boolean wasStockAffecting = isStockAffecting(oldStatus);
        boolean isNowStockAffecting = isStockAffecting(targetStatus);
        String invRef = saved.getInvoiceNumber() != null ? saved.getInvoiceNumber() : String.valueOf(saved.getId());
        boolean allowOutOfStock = req != null && Boolean.TRUE.equals(req.getAllowOutOfStock());

        if (wasStockAffecting && !isNowStockAffecting) {
            // Status changed from active to inactive -> restore all unreturned stock
            restorePhysicallyDeductedStock(saved, "Invoice status changed to " + targetStatus + " - stock restored");
        } else if (!wasStockAffecting && isNowStockAffecting) {
            // Status changed from inactive to active -> deduct stock
            deductInventoryStockForInvoice(saved, allowOutOfStock);
        } else if (wasStockAffecting && isNowStockAffecting) {
            // Active -> Active: reconcile deltas at the product level
            Map<Long, Integer> newQtyByProduct = new HashMap<>();
            if (saved.getItems() != null) {
                for (InvoiceItem it : saved.getItems()) {
                    if (it.getProduct() != null && it.getProduct().getId() != null && it.getQty() != null) {
                        newQtyByProduct.merge(it.getProduct().getId(), it.getQty(), Integer::sum);
                    }
                }
            }

            java.util.Set<Long> allProdIds = new java.util.HashSet<>(netDeductedByProduct.keySet());
            allProdIds.addAll(newQtyByProduct.keySet());

            for (Long prodId : allProdIds) {
                int newQty = newQtyByProduct.getOrDefault(prodId, 0);
                BigDecimal currentPhysicallyDeducted = netDeductedByProduct.getOrDefault(prodId, BigDecimal.ZERO);
                BigDecimal targetDeduction = BigDecimal.valueOf(newQty);

                if (targetDeduction.compareTo(currentPhysicallyDeducted) < 0) {
                    BigDecimal toRestore = currentPhysicallyDeducted.subtract(targetDeduction);
                    productService.recordStockMovement(
                            prodId,
                            saved.getFirmId(),
                            "INVOICE_CANCELLED",
                            toRestore,
                            "INVOICE",
                            invRef,
                            "Invoice " + invRef + " updated - quantity reduced");
                } else if (targetDeduction.compareTo(currentPhysicallyDeducted) > 0) {
                    BigDecimal toDeduct = targetDeduction.subtract(currentPhysicallyDeducted);
                    productService.recordStockMovement(
                            prodId,
                            saved.getFirmId(),
                            "INVOICE_SALE",
                            toDeduct.negate(),
                            "INVOICE",
                            invRef,
                            "Invoice " + invRef + " updated - quantity increased",
                            allowOutOfStock);
                }
            }
        }

        if (req != null && req.getIdempotencyKey() != null && !req.getIdempotencyKey().isBlank()) {
            idempotencyCache.put(saved.getFirmId() + ":" + req.getIdempotencyKey().trim(), saved);
        }

        return saved;
    }

    private InvoiceRequest buildInvoiceRequestFromExistingInvoice(Invoice existing) {
        InvoiceRequest r = new InvoiceRequest();
        if (existing.getCustomer() != null)
            r.setCustomerId(existing.getCustomer().getId());
        r.setCustomerNote(existing.getCustomerNote());
        r.setTermsAndConditions(existing.getTermsAndConditions());
        r.setPaymentMethod(existing.getPaymentMethod());
        r.setCurrency(existing.getCurrency());
        r.setTags(existing.getTags());
        r.setStatus(existing.getStatus());
        r.setEstimateNumber(existing.getEstimateNumber());
        r.setDueDate(existing.getDueDate());
        r.setPaid(existing.getPaid());
        r.setRoundOff(existing.getRoundOff() != null && existing.getRoundOff().compareTo(BigDecimal.ZERO) != 0);
        r.setPricingProfileId(existing.getPricingProfileId());

        // Rebuild invoice-level discount from entity fields, if present
        if (existing.getInvoiceDiscountType() != null && existing.getInvoiceDiscountValue() != null) {
            InvoiceRequest.Discount d = new InvoiceRequest.Discount();
            d.setType(existing.getInvoiceDiscountType());
            d.setValue(existing.getInvoiceDiscountValue());
            r.setInvoiceDiscount(d);
        }

        if (existing.getItems() != null) {
            List<InvoiceRequestItem> items = existing.getItems().stream().map(it -> {
                InvoiceRequestItem ri = new InvoiceRequestItem();
                ri.setId(it.getId());
                ri.setProductId(it.getProduct() != null ? it.getProduct().getId() : null);
                ri.setProductName(it.getProductName());
                ri.setHsnCode(it.getHsnCode());
                ri.setQty(it.getQty());
                ri.setUnit(it.getUnit());
                ri.setPricePerUnit(it.getPricePerUnit());
                ri.setUnitCostPrice(it.getUnitCostPrice());
                // Item-level discount is VALUE only
                ri.setDiscountValue(it.getDiscountValue());
                ri.setGstPercent(it.getGstPercent());
                return ri;
            }).collect(Collectors.toList());
            r.setItems(items);
        } else {
            r.setItems(Collections.emptyList());
        }
        return r;
    }

    // -------------------------
    // Update paid flag
    // -------------------------
    @Transactional(rollbackFor = Exception.class)
    public Invoice updatePaidFlag(Long id, boolean paid) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Invoice i = (currentFirmId != null
                ? invoiceRepo.findByIdAndFirmId(id, currentFirmId)
                : invoiceRepo.findById(id)).orElse(null);
        if (i == null)
            return null;
        i.setPaid(paid);
        if (paid) {
            i.setStatus(InvoiceStatus.PAID);
            // AUDIT-036: Capture immutable master data snapshots upon transition to PAID
            com.billing.simple.billsoft.service.pdf.InvoiceMasterDataResolver.captureSnapshotsAtIssuance(
                    i, i.getCustomer(), resolveFirm(i.getFirmId()));
        } else {
            // Revert status to UNPAID if it was PAID
            if (i.getStatus() == InvoiceStatus.PAID || i.getStatus() == InvoiceStatus.FINAL) {
                i.setStatus(InvoiceStatus.UNPAID);
                com.billing.simple.billsoft.service.pdf.InvoiceMasterDataResolver.captureSnapshotsAtIssuance(
                        i, i.getCustomer(), resolveFirm(i.getFirmId()));
            }
        }
        return invoiceRepo.save(i);
    }

    @Transactional(rollbackFor = Exception.class)
    public Invoice updateStatus(Long id, InvoiceStatus newStatus) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Invoice i = (currentFirmId != null
                ? invoiceRepo.findByIdAndFirmId(id, currentFirmId)
                : invoiceRepo.findById(id)).orElse(null);
        if (i == null)
            return null;
        InvoiceStatus oldStatus = i.getStatus();
        if (oldStatus == newStatus)
            return i;

        boolean wasStockAffecting = isStockAffecting(oldStatus);
        boolean isNowStockAffecting = isStockAffecting(newStatus);

        if (wasStockAffecting && !isNowStockAffecting) {
            restorePhysicallyDeductedStock(i,
                    "Invoice status changed from " + oldStatus + " to " + newStatus + " - stock restored");
        } else if (!wasStockAffecting && isNowStockAffecting) {
            deductInventoryStockForInvoice(i);
        }

        i.setStatus(newStatus);
        if (newStatus == InvoiceStatus.PAID) {
            i.setPaid(true);
        } else if (newStatus == InvoiceStatus.UNPAID || newStatus == InvoiceStatus.FINAL
                || newStatus == InvoiceStatus.DRAFT || newStatus == InvoiceStatus.CANCELLED) {
            i.setPaid(false);
        }

        // AUDIT-036: Capture immutable master data snapshots if transitioning into an
        // issued status
        if (newStatus != InvoiceStatus.DRAFT && newStatus != InvoiceStatus.ESTIMATE
                && newStatus != InvoiceStatus.CANCELLED) {
            com.billing.simple.billsoft.service.pdf.InvoiceMasterDataResolver.captureSnapshotsAtIssuance(
                    i, i.getCustomer(), resolveFirm(i.getFirmId()));
        }

        Invoice saved = invoiceRepo.save(i);
        syncForecastForInvoice(saved);
        if (notificationService != null && saved != null && saved.getId() != null) {
            if (newStatus == InvoiceStatus.PAID) {
                notificationService.resolveByEventKey(saved.getFirmId(), "billing:invoice:overdue:" + saved.getId(),
                        NotificationStatus.ACTIONED);
            } else if (newStatus == InvoiceStatus.CANCELLED) {
                notificationService.resolveByEventKey(saved.getFirmId(), "billing:invoice:overdue:" + saved.getId(),
                        NotificationStatus.DISMISSED);
            }
        }
        return saved;
    }

    @Transactional(rollbackFor = Exception.class)
    public Invoice convertEstimateToInvoice(Long estimateId, InvoiceRequest overrideRequest) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (currentFirmId == null) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Authoritative tenant context is required to convert quotations.");
        }
        Invoice estimate = invoiceRepo.findByIdAndFirmIdForUpdate(estimateId, currentFirmId)
                .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Estimate #" + estimateId + " not found or unauthorized for current firm"));

        if (!currentFirmId.equals(estimate.getFirmId())) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Cross-firm quotation conversion is strictly prohibited.");
        }

        if (estimate.getStatus() != InvoiceStatus.ESTIMATE && estimate.getStatus() != InvoiceStatus.DRAFT)
            throw new RuntimeException("Only estimates/drafts can be converted");

        if (estimate.getConvertedInvoiceId() != null) {
            Long firmId = estimate.getFirmId();
            boolean activeInvoiceExists = (firmId != null)
                    ? invoiceRepo.existsByIdAndFirmId(estimate.getConvertedInvoiceId(), firmId)
                    : invoiceRepo.existsById(estimate.getConvertedInvoiceId());
            if (activeInvoiceExists) {
                throw new RuntimeException(
                        "This quotation has already been converted to invoice #" + estimate.getConvertedInvoiceId());
            }
        }

        // Validate that customer and items belong to the authorized firm
        Long firmId = estimate.getFirmId();
        if (estimate.getCustomer() != null && estimate.getCustomer().getFirmId() != null) {
            if (!estimate.getCustomer().getFirmId().equals(firmId)) {
                throw new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Quotation customer belongs to a different firm.");
            }
        }
        if (estimate.getItems() != null) {
            for (InvoiceItem it : estimate.getItems()) {
                if (it.getProduct() != null && it.getProduct().getFirmId() != null
                        && !it.getProduct().getFirmId().equals(firmId)) {
                    throw new com.billing.simple.billsoft.security.TenantSecurityException(
                            "Quotation product (ID " + it.getProduct().getId() + ") belongs to a different firm.");
                }
            }
        }

        // Validate invoice-level discount on override request (if present)
        if (overrideRequest != null) {
            validateInvoiceDiscount(overrideRequest.getInvoiceDiscount());
            overrideRequest.setFirmId(firmId);
        }

        // Base clone of estimate → new invoice
        Invoice newInv = new Invoice();
        newInv.setCustomer(estimate.getCustomer());
        newInv.setCustomerNote(estimate.getCustomerNote());
        newInv.setTermsAndConditions(estimate.getTermsAndConditions());
        newInv.setPaymentMethod(estimate.getPaymentMethod());
        newInv.setCurrency(estimate.getCurrency());
        newInv.setTags(estimate.getTags());
        if (overrideRequest != null && overrideRequest.getPricingProfileId() != null) {
            newInv.setPricingProfileId(overrideRequest.getPricingProfileId());
        } else {
            newInv.setPricingProfileId(estimate.getPricingProfileId());
        }

        if (overrideRequest != null && overrideRequest.getInvoiceDiscount() != null) {
            newInv.setInvoiceDiscountType(overrideRequest.getInvoiceDiscount().getType());
            newInv.setInvoiceDiscountValue(overrideRequest.getInvoiceDiscount().getValue());
        } else {
            newInv.setInvoiceDiscountType(estimate.getInvoiceDiscountType());
            newInv.setInvoiceDiscountValue(estimate.getInvoiceDiscountValue());
        }

        boolean isPaid = overrideRequest != null && Boolean.TRUE.equals(overrideRequest.getPaid());
        newInv.setFirmId(firmId);
        newInv.setInvoiceNumber(generateInvoiceNumber(firmId));
        newInv.setStatus(isPaid ? InvoiceStatus.PAID : InvoiceStatus.UNPAID);
        newInv.setInvoiceDate(LocalDateTime.now());
        newInv.setPaid(isPaid);

        if (estimate.getDueDate() != null) {
            newInv.setDueDate(estimate.getDueDate());
        } else if (estimate.getInvoiceDate() != null) {
            newInv.setDueDate(estimate.getInvoiceDate().toLocalDate().plusDays(14));
        }

        // Case 1: overrideRequest has items -> use override completely
        if (overrideRequest != null && overrideRequest.getItems() != null && !overrideRequest.getItems().isEmpty()) {
            overrideRequest.setStatus(isPaid ? InvoiceStatus.PAID : InvoiceStatus.UNPAID);
            overrideRequest.setPaid(isPaid);
            overrideRequest.setInvoiceNumber(newInv.getInvoiceNumber());
            overrideRequest.setEstimateNumber(null);
            overrideRequest.setFirmId(firmId);

            List<Product> products = fetchProductsReferencedBy(overrideRequest, null, true, firmId);
            for (Product p : products) {
                if (p.getFirmId() != null && !p.getFirmId().equals(firmId)) {
                    throw new com.billing.simple.billsoft.security.TenantSecurityException(
                            "Override product " + p.getName() + " belongs to a different firm.");
                }
            }

            Invoice calculated = engine.calculate(newInv, newInv.getCustomer(), products, overrideRequest, false,
                    resolveFirm(firmId));
            calculated.setStatus(isPaid ? InvoiceStatus.PAID : InvoiceStatus.UNPAID);
            calculated.setPaid(isPaid);

            Invoice saved = invoiceRepo.save(calculated);
            syncForecastForInvoice(saved);
            estimate.setConvertedInvoiceId(saved.getId());
            estimate.setConversionStatus("CONVERTED");
            invoiceRepo.save(estimate);

            // Deduct inventory stock for sales invoices
            boolean allowOutOfStock = overrideRequest != null
                    && Boolean.TRUE.equals(overrideRequest.getAllowOutOfStock());
            deductInventoryStockForInvoice(saved, allowOutOfStock);

            return saved;
        }

        // Case 2: NO item override -> keep original items, BUT apply metadata overrides
        if (overrideRequest != null) {
            // Only override fields that are explicitly provided
            if (overrideRequest.getCustomerNote() != null) {
                newInv.setCustomerNote(overrideRequest.getCustomerNote());
            }
            if (overrideRequest.getTermsAndConditions() != null) {
                newInv.setTermsAndConditions(overrideRequest.getTermsAndConditions());
            }
            if (overrideRequest.getPaymentMethod() != null) {
                newInv.setPaymentMethod(overrideRequest.getPaymentMethod());
            }
            if (overrideRequest.getCurrency() != null) {
                newInv.setCurrency(overrideRequest.getCurrency());
            }
            if (overrideRequest.getTags() != null) {
                newInv.setTags(overrideRequest.getTags());
            }
            if (overrideRequest.getDueDate() != null) {
                newInv.setDueDate(overrideRequest.getDueDate());
            }
        }

        // Clone items from estimate as-is
        List<InvoiceItem> cloned = new ArrayList<>();
        if (estimate.getItems() != null) {
            for (InvoiceItem it : estimate.getItems()) {
                InvoiceItem ni = new InvoiceItem();
                ni.setProduct(it.getProduct());
                ni.setProductName(it.getProductName());
                ni.setQty(it.getQty());
                ni.setUnit(it.getUnit());
                ni.setHsnCode(it.getHsnCode());
                ni.setPricePerUnit(it.getPricePerUnit());
                ni.setUnitCostPrice(it.getUnitCostPrice());
                ni.setAmountWithoutTax(it.getAmountWithoutTax());
                ni.setDiscountType(it.getDiscountType());
                ni.setDiscountPercent(it.getDiscountPercent());
                ni.setDiscountValue(it.getDiscountValue());
                ni.setTaxableAmount(it.getTaxableAmount());
                ni.setGstPercent(it.getGstPercent());
                ni.setGstAmount(it.getGstAmount());
                ni.setLineTotal(it.getLineTotal());
                ni.setInvoice(newInv);
                cloned.add(ni);
            }
        }
        newInv.getItems().addAll(cloned);

        // Build a request from the (now overridden) newInv
        InvoiceRequest req = buildInvoiceRequestFromExistingInvoice(newInv);
        req.setStatus(isPaid ? InvoiceStatus.PAID : InvoiceStatus.UNPAID);
        req.setPaid(isPaid);
        req.setInvoiceNumber(newInv.getInvoiceNumber());
        req.setEstimateNumber(null);
        req.setFirmId(firmId);

        List<Product> products = fetchProductsReferencedBy(req, null, true, firmId);
        for (Product p : products) {
            if (p.getFirmId() != null && !p.getFirmId().equals(firmId)) {
                throw new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Product " + p.getName() + " belongs to a different firm.");
            }
        }

        Invoice calculated = engine.calculate(newInv, newInv.getCustomer(), products, req, true, resolveFirm(firmId));

        Invoice saved = invoiceRepo.save(calculated);
        syncForecastForInvoice(saved);
        estimate.setConvertedInvoiceId(saved.getId());
        estimate.setConversionStatus("CONVERTED");
        invoiceRepo.save(estimate);

        // Deduct inventory stock for sales invoices
        boolean allowOutOfStock = req != null && Boolean.TRUE.equals(req.getAllowOutOfStock());
        deductInventoryStockForInvoice(saved, allowOutOfStock);

        return saved;
    }

    private void deductInventoryStockForInvoice(Invoice invoice) {
        deductInventoryStockForInvoice(invoice, false);
    }

    private void deductInventoryStockForInvoice(Invoice invoice, boolean allowNegativeStock) {
        if (invoice != null && invoice.getStatus() != InvoiceStatus.ESTIMATE && invoice.getItems() != null) {
            for (InvoiceItem it : invoice.getItems()) {
                if (it.getProduct() != null && it.getProduct().getId() != null && it.getQty() != null
                        && it.getQty() > 0) {
                    BigDecimal qty = new BigDecimal(it.getQty());
                    productService.recordStockMovement(
                            it.getProduct().getId(),
                            invoice.getFirmId(),
                            "INVOICE_SALE",
                            qty.negate(),
                            "INVOICE",
                            invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber()
                                    : String.valueOf(invoice.getId()),
                            "Invoice sale to "
                                    + (invoice.getCustomer() != null ? invoice.getCustomer().getName() : "Customer"),
                            allowNegativeStock);
                }
            }
        }
    }

    // -------------------------
    // Analytics / helpers
    // -------------------------
    public CustomerAnalyticsResponse getCustomerAnalytics(Long customerId) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Customer customer;
        Long targetFirmId;
        if (currentFirmId != null) {
            customer = customerRepo.findByIdAndFirmId(customerId, currentFirmId)
                    .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                            "Customer #" + customerId + " not found in firm: " + currentFirmId));
            targetFirmId = currentFirmId;
        } else {
            customer = customerRepo.findById(customerId)
                    .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                            "Customer #" + customerId + " not found"));
            if (customer.getFirmId() == null) {
                throw new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Active firm context is required to access customer analytics");
            }
            targetFirmId = customer.getFirmId();
        }

        CustomerAnalyticsResponse resp = new CustomerAnalyticsResponse();
        resp.setCustomerId(customerId);
        resp.setCustomerName(customer.getName());

        List<Invoice> allInvoices = invoiceRepo.findByFirmIdAndCustomer_Id(targetFirmId, customerId);
        List<Invoice> activeInvoices = (allInvoices != null) ? allInvoices.stream()
                .filter(i -> i.getInvoiceDate() != null)
                .filter(i -> i.getStatus() != InvoiceStatus.ESTIMATE)
                .filter(i -> i.getStatus() != InvoiceStatus.DRAFT)
                .filter(i -> i.getStatus() != InvoiceStatus.CANCELLED)
                .collect(Collectors.toList()) : Collections.emptyList();

        com.billing.simple.billsoft.dtos.CustomerBalanceSummary bal;
        if (customerBalanceService != null) {
            bal = customerBalanceService.getCustomerBalance(targetFirmId, customerId);
        } else {
            BigDecimal billed = activeInvoices.stream().map(i -> nz(i.getTotalAmount())).reduce(BigDecimal.ZERO,
                    BigDecimal::add);
            List<InvoicePayment> pmts = invoicePaymentRepo
                    .findByFirmIdAndCustomerIdOrderByPaymentDateAscIdAsc(targetFirmId, customerId);
            List<SalesReturn> rets = salesReturnRepo.findByFirmIdAndCustomerIdOrderByReturnDateAscIdAsc(targetFirmId,
                    customerId);
            Set<Long> withPmts = pmts.stream().map(InvoicePayment::getInvoiceId).filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            BigDecimal pmtSum = pmts.stream().map(p -> nz(p.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal dirSum = activeInvoices.stream()
                    .filter(i -> Boolean.TRUE.equals(i.getPaid()) && !withPmts.contains(i.getId()))
                    .map(i -> nz(i.getTotalAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal totalPaid = pmtSum.add(dirSum);
            BigDecimal totalReturns = (rets != null)
                    ? rets.stream().map(r -> nz(r.getTotalRefundAmount())).reduce(BigDecimal.ZERO, BigDecimal::add)
                    : BigDecimal.ZERO;
            bal = com.billing.simple.billsoft.dtos.CustomerBalanceSummary.builder()
                    .customerId(customerId)
                    .firmId(targetFirmId)
                    .totalBilled(billed)
                    .totalPaid(totalPaid)
                    .totalReturns(totalReturns)
                    .closingBalance(billed.subtract(totalPaid).subtract(totalReturns))
                    .build();
        }

        BigDecimal netBusiness = bal.getTotalBilled().subtract(bal.getTotalReturns());
        resp.setTotalBusiness(netBusiness.setScale(SCALE, RoundingMode.HALF_UP).doubleValue());
        resp.setTotalPaid(bal.getTotalPaid().setScale(SCALE, RoundingMode.HALF_UP).doubleValue());
        resp.setTotalPending(bal.getClosingBalance().setScale(SCALE, RoundingMode.HALF_UP).doubleValue());
        resp.setInvoiceCount((long) activeInvoices.size());

        List<CustomerInvoiceSummary> list = activeInvoices.stream()
                .map(inv -> {
                    CustomerInvoiceSummary s = new CustomerInvoiceSummary();
                    s.setInvoiceId(inv.getId());
                    s.setInvoiceNumber(inv.getInvoiceNumber());
                    s.setInvoiceDate(inv.getInvoiceDate() == null ? null : inv.getInvoiceDate().toString());
                    s.setTotalAmount(inv.getTotalAmount() == null ? null : inv.getTotalAmount().doubleValue());
                    s.setPaid(inv.getPaid());
                    return s;
                }).collect(Collectors.toList());
        resp.setInvoices(list);

        return resp;
    }

    public List<CustomerAnalyticsResponse> getCustomerAnalyticsByName(String namePart) {
        if (namePart == null || namePart.trim().isEmpty())
            return Collections.emptyList();

        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (currentFirmId == null) {
            return Collections.emptyList();
        }
        List<Invoice> invoices = invoiceRepo.findByFirmIdAndCustomerNameContainingIgnoreCase(currentFirmId,
                namePart.trim());

        if (invoices == null || invoices.isEmpty())
            return Collections.emptyList();

        Set<Long> ids = invoices.stream()
                .map(Invoice::getCustomer)
                .filter(Objects::nonNull)
                .map(Customer::getId)
                .collect(Collectors.toSet());

        List<CustomerAnalyticsResponse> list = new ArrayList<>();
        for (Long id : ids) {
            try {
                CustomerAnalyticsResponse ca = getCustomerAnalytics(id);
                if (ca != null) {
                    list.add(ca);
                }
            } catch (com.billing.simple.billsoft.security.TenantSecurityException ignored) {
                // Cross-firm isolation: skip customers from other firms
            }
        }

        return list;
    }

    public Map<String, Double> getFirmStats() {
        Long firmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        List<Invoice> all = (firmId != null) ? invoiceRepo.findByFirmId(firmId) : invoiceRepo.findAll();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate fyStart = (today.getMonthValue() >= 4)
                ? LocalDate.of(today.getYear(), 4, 1)
                : LocalDate.of(today.getYear() - 1, 4, 1);

        BigDecimal totalBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal totalPaid = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal totalPending = BigDecimal.ZERO.setScale(SCALE);

        BigDecimal todayBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal weekBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal monthBusiness = BigDecimal.ZERO.setScale(SCALE);
        BigDecimal yearBusiness = BigDecimal.ZERO.setScale(SCALE);

        List<InvoicePayment> allPayments = (firmId != null)
                ? invoicePaymentRepo.findByFirmIdOrderByPaymentDateDescIdDesc(firmId)
                : invoicePaymentRepo.findAll();
        Map<Long, BigDecimal> invoicePaymentMap = new HashMap<>();
        for (InvoicePayment ip : allPayments) {
            if (ip.getInvoiceId() != null && ip.getAmount() != null) {
                invoicePaymentMap.merge(ip.getInvoiceId(), ip.getAmount(), BigDecimal::add);
            }
        }

        List<Object[]> returnAggs = (firmId != null)
                ? salesReturnRepo.sumRefundTotalsByInvoiceForFirm(firmId)
                : Collections.emptyList();
        Map<Long, BigDecimal> invoiceReturnMap = new HashMap<>();
        if (returnAggs != null) {
            for (Object[] row : returnAggs) {
                if (row[0] != null && row[1] != null) {
                    invoiceReturnMap.put(((Number) row[0]).longValue(), (BigDecimal) row[1]);
                }
            }
        }

        for (Invoice i : all) {
            BigDecimal rawAmt = nz(i.getTotalAmount());
            if (i.getStatus() == InvoiceStatus.ESTIMATE || i.getStatus() == InvoiceStatus.CANCELLED) {
                continue;
            }
            BigDecimal returnedAmt = invoiceReturnMap.getOrDefault(i.getId(), BigDecimal.ZERO);
            BigDecimal effectiveAmt = rawAmt.subtract(returnedAmt);
            if (effectiveAmt.compareTo(BigDecimal.ZERO) < 0)
                effectiveAmt = BigDecimal.ZERO;

            totalBusiness = totalBusiness.add(effectiveAmt);

            BigDecimal paidForInv = invoicePaymentMap.getOrDefault(i.getId(), BigDecimal.ZERO);
            if (paidForInv.compareTo(BigDecimal.ZERO) == 0 && Boolean.TRUE.equals(i.getPaid())) {
                paidForInv = effectiveAmt;
            }
            if (paidForInv.compareTo(effectiveAmt) > 0) {
                paidForInv = effectiveAmt;
            }
            BigDecimal pendingForInv = effectiveAmt.subtract(paidForInv);
            if (pendingForInv.compareTo(BigDecimal.ZERO) < 0) {
                pendingForInv = BigDecimal.ZERO;
            }

            totalPaid = totalPaid.add(paidForInv);
            totalPending = totalPending.add(pendingForInv);

            if (i.getInvoiceDate() != null) {
                LocalDate d = i.getInvoiceDate().toLocalDate();
                if (d.isEqual(today))
                    todayBusiness = todayBusiness.add(effectiveAmt);
                if (!d.isBefore(today.minusDays(6)))
                    weekBusiness = weekBusiness.add(effectiveAmt);
                if (d.getMonth() == today.getMonth() && d.getYear() == today.getYear())
                    monthBusiness = monthBusiness.add(effectiveAmt);
                if (!d.isBefore(fyStart) && !d.isAfter(today))
                    yearBusiness = yearBusiness.add(effectiveAmt);
            }
        }

        Map<String, Double> map = new HashMap<>();
        map.put("totalBusiness", totalBusiness.doubleValue());
        map.put("totalPaid", totalPaid.doubleValue());
        map.put("totalPending", totalPending.doubleValue());
        map.put("businessToday", todayBusiness.doubleValue());
        map.put("businessThisWeek", weekBusiness.doubleValue());
        map.put("businessThisMonth", monthBusiness.doubleValue());
        map.put("businessThisYear", yearBusiness.doubleValue());

        return map;
    }

    // -------------------------
    // Paginated lists
    // -------------------------
    public Page<Invoice> getPaginated(Long firmId, Pageable pageable) {
        Long targetFirmId = (firmId != null) ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (targetFirmId != null) {
            Page<Invoice> p = invoiceRepo.findByFirmId(targetFirmId, pageable);
            populateConversionStatus(p.getContent());
            return p;
        }
        return Page.empty(pageable);
    }

    public Page<Invoice> getPaginatedEstimates(Long firmId, Pageable pageable) {
        Long targetFirmId = (firmId != null) ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (targetFirmId != null) {
            Page<Invoice> p = invoiceRepo.findByFirmIdAndStatus(targetFirmId, InvoiceStatus.ESTIMATE, pageable);
            populateConversionStatus(p.getContent());
            return p;
        }
        return Page.empty(pageable);
    }

    public Page<Invoice> getPaginatedFinalInvoices(Long firmId, Pageable pageable) {
        Long targetFirmId = (firmId != null) ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (targetFirmId != null) {
            return invoiceRepo
                    .findByFirmIdAndStatusIn(targetFirmId,
                            List.of(InvoiceStatus.FINAL, InvoiceStatus.UNPAID, InvoiceStatus.PAID, InvoiceStatus.DRAFT,
                                    InvoiceStatus.CANCELLED, InvoiceStatus.OVERDUE, InvoiceStatus.SENT),
                            pageable);
        }
        return Page.empty(pageable);
    }

    public List<Invoice> getAll(Long firmId, Pageable pageable) {
        return getPaginated(firmId, pageable).getContent();
    }

    public List<Invoice> getAllEstimates(Long firmId, Pageable pageable) {
        return getPaginatedEstimates(firmId, pageable).getContent();
    }

    public List<Invoice> getAllFinalInvoices(Long firmId, Pageable pageable) {
        return getPaginatedFinalInvoices(firmId, pageable).getContent();
    }

    // -------------------------
    // Convenience lists
    // -------------------------
    public List<Invoice> getAllEstimates(Long firmId) {
        Long targetFirmId = (firmId != null) ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        List<Invoice> list;
        if (targetFirmId != null) {
            list = invoiceRepo.findAllByFirmIdAndStatusOrderByInvoiceDateDesc(targetFirmId, InvoiceStatus.ESTIMATE);
        } else {
            list = java.util.Collections.emptyList();
        }
        list.forEach(this::normalizeStatus);
        populateConversionStatus(list);
        return list;
    }

    public void populateConversionStatus(Invoice inv) {
        if (inv == null || inv.getStatus() != InvoiceStatus.ESTIMATE) {
            return;
        }
        if (inv.getConvertedInvoiceId() == null) {
            inv.setConversionStatus("NOT_CONVERTED");
            return;
        }
        boolean exists = (inv.getFirmId() != null)
                ? invoiceRepo.existsByIdAndFirmId(inv.getConvertedInvoiceId(), inv.getFirmId())
                : invoiceRepo.existsById(inv.getConvertedInvoiceId());
        inv.setConversionStatus(exists ? "CONVERTED" : "CONVERTED_INVOICE_DELETED");
    }

    public void populateConversionStatus(Iterable<Invoice> invoices) {
        if (invoices == null)
            return;
        Set<Long> targetIds = new HashSet<>();
        for (Invoice inv : invoices) {
            if (inv != null && inv.getStatus() == InvoiceStatus.ESTIMATE && inv.getConvertedInvoiceId() != null) {
                targetIds.add(inv.getConvertedInvoiceId());
            }
        }
        Set<Long> existingIds = Collections.emptySet();
        if (!targetIds.isEmpty()) {
            existingIds = invoiceRepo.findExistingIds(targetIds);
        }
        for (Invoice inv : invoices) {
            if (inv != null && inv.getStatus() == InvoiceStatus.ESTIMATE) {
                if (inv.getConvertedInvoiceId() == null) {
                    inv.setConversionStatus("NOT_CONVERTED");
                } else if (existingIds.contains(inv.getConvertedInvoiceId())) {
                    inv.setConversionStatus("CONVERTED");
                } else {
                    inv.setConversionStatus("CONVERTED_INVOICE_DELETED");
                }
            }
        }
    }

    public List<Invoice> getAllFinalInvoices(Long firmId) {
        Long targetFirmId = (firmId != null) ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        List<Invoice> list;
        if (targetFirmId != null) {
            list = invoiceRepo.findAllByFirmIdAndStatusInOrderByInvoiceDateDesc(targetFirmId,
                    List.of(InvoiceStatus.FINAL, InvoiceStatus.UNPAID, InvoiceStatus.PAID, InvoiceStatus.DRAFT,
                            InvoiceStatus.CANCELLED, InvoiceStatus.OVERDUE, InvoiceStatus.SENT));
        } else {
            list = java.util.Collections.emptyList();
        }
        list.forEach(this::normalizeStatus);
        return list;
    }

    // -------------------------
    // Validation helpers
    // -------------------------
    private void validateInvoiceDiscount(Discount d) {
        if (d == null)
            return;
        if (d.getType() == null || d.getValue() == null)
            return;

        String type = d.getType().trim().toUpperCase();
        if (!"PERCENT".equals(type) && !"VALUE".equals(type)) {
            throw new IllegalArgumentException("Invalid invoiceDiscount.type: " + d.getType());
        }

        BigDecimal value = d.getValue();
        if (value.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("invoiceDiscount.value cannot be negative");
        }
    }

    private void validateInvoiceItems(List<InvoiceRequestItem> items) {
        if (items == null)
            return;
        for (InvoiceRequestItem it : items) {
            if (it.getQty() != null && it.getQty() <= 0) {
                throw new IllegalArgumentException("Item quantity must be greater than 0");
            }
            if (it.getPricePerUnit() != null && it.getPricePerUnit().compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Item price per unit cannot be negative");
            }
            if (it.getDiscountValue() != null && it.getDiscountValue().compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Item discount cannot be negative");
            }
            if (it.getGstPercent() != null && it.getGstPercent().compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Item GST percentage cannot be negative");
            }
        }
    }

    // -------------------------
    // PARTIAL PAYMENTS
    // -------------------------
    @Transactional(rollbackFor = Exception.class)
    public InvoicePayment recordPayment(Long invoiceId, BigDecimal amount, LocalDate paymentDate, String paymentMode,
            String referenceNumber, String notes) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        // Pessimistic write lock to serialize concurrent payment requests (AUDIT-031
        // Concurrency)
        Invoice invoice = (currentFirmId != null ? invoiceRepo.findByIdAndFirmIdForUpdate(invoiceId, currentFirmId)
                : invoiceRepo.findByIdForUpdate(invoiceId))
                .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Invoice not found" + (currentFirmId != null ? " in firm: " + invoiceId : ": " + invoiceId)));

        // AUDIT-031: Reject payments for non-payable lifecycle states
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new IllegalStateException("Cannot record payment against a CANCELLED invoice #"
                    + (invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber() : invoiceId));
        }
        if (invoice.getStatus() == InvoiceStatus.DRAFT || invoice.getStatus() == InvoiceStatus.ESTIMATE) {
            throw new IllegalStateException("Cannot record payment against an unfinalized "
                    + invoice.getStatus() + " document");
        }

        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Payment amount must be greater than 0");
        }

        Long effectiveFirmId = invoice.getFirmId();

        // Calculate authoritative remaining receivable
        List<InvoicePayment> existingPayments = effectiveFirmId != null
                ? invoicePaymentRepo.findByInvoiceIdAndFirmIdOrderByPaymentDateAscIdAsc(invoiceId, effectiveFirmId)
                : invoicePaymentRepo.findByInvoiceIdOrderByPaymentDateAscIdAsc(invoiceId);
        BigDecimal alreadyPaid = existingPayments.stream()
                .map(InvoicePayment::getAmount)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<SalesReturn> returns = effectiveFirmId != null
                ? salesReturnRepo.findByInvoiceIdAndFirmIdOrderByCreatedAtDesc(invoiceId, effectiveFirmId)
                : salesReturnRepo.findByInvoiceIdOrderByCreatedAtDesc(invoiceId);
        BigDecimal totalReturned = returns.stream()
                .map(SalesReturn::getTotalRefundAmount)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal invoiceTotal = invoice.getTotalAmount() != null ? invoice.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal effectiveReceivable = invoiceTotal.subtract(totalReturned);
        if (effectiveReceivable.compareTo(BigDecimal.ZERO) < 0) {
            effectiveReceivable = BigDecimal.ZERO;
        }

        BigDecimal remainingReceivable = effectiveReceivable.subtract(alreadyPaid);
        if (remainingReceivable.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Invoice #"
                    + (invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber() : invoiceId)
                    + " is already fully paid or settled via returns");
        }

        BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.HALF_UP);
        if (normalizedAmount.compareTo(remainingReceivable) > 0) {
            throw new IllegalArgumentException("Payment amount (" + normalizedAmount
                    + ") exceeds remaining receivable (" + remainingReceivable + ")");
        }

        InvoicePayment payment = InvoicePayment.builder()
                .firmId(invoice.getFirmId())
                .invoiceId(invoice.getId())
                .customerId(invoice.getCustomer() != null ? invoice.getCustomer().getId() : null)
                .amount(normalizedAmount)
                .paymentDate(paymentDate != null ? paymentDate : LocalDate.now())
                .paymentMode(paymentMode != null ? paymentMode : "Cash")
                .referenceNumber(referenceNumber)
                .notes(notes)
                .build();

        InvoicePayment saved = invoicePaymentRepo.save(payment);

        BigDecimal newTotalPaid = alreadyPaid.add(normalizedAmount);
        invoice.setPaid(newTotalPaid.compareTo(effectiveReceivable) >= 0);
        if (Boolean.TRUE.equals(invoice.getPaid())) {
            invoice.setStatus(InvoiceStatus.PAID);
            // AUDIT-036: Capture snapshots upon transition to PAID
            com.billing.simple.billsoft.service.pdf.InvoiceMasterDataResolver.captureSnapshotsAtIssuance(
                    invoice, invoice.getCustomer(), resolveFirm(invoice.getFirmId()));
            if (notificationService != null && invoice.getId() != null) {
                notificationService.resolveByEventKey(invoice.getFirmId(), "billing:invoice:overdue:" + invoice.getId(),
                        NotificationStatus.ACTIONED);
            }
        }
        invoice.setUpdatedAt(LocalDateTime.now());
        invoiceRepo.save(invoice);

        if (uowTrackingService != null && saved != null) {
            uowTrackingService.recordCompletedOperation(
                    "INVOICE_PAYMENT",
                    saved.getFirmId(),
                    com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
                    "INVOICE_PAYMENT",
                    String.valueOf(saved.getId()),
                    null);
        }

        return saved;
    }

    public List<InvoicePayment> getPayments(Long invoiceId) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        return currentFirmId != null
                ? invoicePaymentRepo.findByInvoiceIdAndFirmIdOrderByPaymentDateAscIdAsc(invoiceId, currentFirmId)
                : invoicePaymentRepo.findByInvoiceIdOrderByPaymentDateAscIdAsc(invoiceId);
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean deletePayment(Long paymentId) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (currentFirmId == null) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Active firm context is required to delete payment");
        }
        InvoicePayment payment = invoicePaymentRepo.findByIdAndFirmId(paymentId, currentFirmId).orElse(null);

        if (payment == null) {
            return false;
        }

        Long invoiceId = payment.getInvoiceId();
        Long effectiveFirmId = payment.getFirmId();

        // If payment had promise allocations, reverse them cleanly
        if (promiseAllocationRepo != null && customerPromiseRepo != null) {
            List<com.billing.simple.billsoft.entities.PromisePaymentAllocation> allocations = (effectiveFirmId != null)
                    ? promiseAllocationRepo.findByFirmIdAndPaymentId(effectiveFirmId, paymentId)
                    : promiseAllocationRepo.findByPaymentId(paymentId);
            for (com.billing.simple.billsoft.entities.PromisePaymentAllocation ppa : allocations) {
                Long fid = ppa.getFirmId();
                Optional<com.billing.simple.billsoft.entities.CustomerPromiseToPay> prOpt = (fid != null)
                        ? customerPromiseRepo.findByIdAndFirmId(ppa.getPromiseId(), fid)
                        : customerPromiseRepo.findById(ppa.getPromiseId());
                if (prOpt.isPresent()) {
                    com.billing.simple.billsoft.entities.CustomerPromiseToPay pr = prOpt.get();
                    BigDecimal prevFulfilled = pr.getFulfilledAmount() != null ? pr.getFulfilledAmount()
                            : BigDecimal.ZERO;
                    BigDecimal newFulfilled = prevFulfilled.subtract(ppa.getAllocatedAmount());
                    if (newFulfilled.compareTo(BigDecimal.ZERO) < 0)
                        newFulfilled = BigDecimal.ZERO;
                    pr.setFulfilledAmount(newFulfilled);
                    BigDecimal newRemaining = pr.getPromisedAmount().subtract(newFulfilled);
                    pr.setRemainingAmount(newRemaining);

                    com.billing.simple.billsoft.entities.PromiseStatus prevStatus = pr.getStatus();
                    com.billing.simple.billsoft.entities.PromiseStatus newStatus;
                    if (newFulfilled.compareTo(BigDecimal.ZERO) == 0) {
                        newStatus = com.billing.simple.billsoft.entities.PromiseStatus.PROMISED;
                    } else if (newRemaining.compareTo(BigDecimal.ZERO) > 0) {
                        newStatus = com.billing.simple.billsoft.entities.PromiseStatus.PARTIALLY_FULFILLED;
                    } else {
                        newStatus = com.billing.simple.billsoft.entities.PromiseStatus.FULFILLED;
                    }
                    pr.setStatus(newStatus);
                    pr.setUpdatedAt(LocalDateTime.now());
                    customerPromiseRepo.save(pr);

                    if (customerPromiseHistoryRepo != null) {
                        customerPromiseHistoryRepo
                                .save(com.billing.simple.billsoft.entities.CustomerPromiseHistory.builder()
                                        .firmId(fid != null ? fid : 0L)
                                        .promiseId(pr.getId())
                                        .actionType("ALLOCATION_REVERSED")
                                        .previousAmount(pr.getPromisedAmount())
                                        .newAmount(pr.getPromisedAmount())
                                        .previousDate(pr.getPromisedDate())
                                        .newDate(pr.getPromisedDate())
                                        .previousStatus(prevStatus != null ? prevStatus.name() : null)
                                        .newStatus(newStatus.name())
                                        .allocatedAmount(ppa.getAllocatedAmount().negate())
                                        .paymentId(paymentId)
                                        .notes("Payment #" + paymentId + " reversed/deleted; allocation ₹"
                                                + ppa.getAllocatedAmount() + " revoked")
                                        .performedBy("User")
                                        .createdAt(LocalDateTime.now())
                                        .build());
                    }
                }
            }
            if (effectiveFirmId != null) {
                promiseAllocationRepo.deleteByFirmIdAndPaymentId(effectiveFirmId, paymentId);
            } else {
                promiseAllocationRepo.deleteByPaymentId(paymentId);
            }
        }

        invoicePaymentRepo.delete(payment);

        if (invoiceId != null) {
            Invoice invoice = (effectiveFirmId != null
                    ? invoiceRepo.findByIdAndFirmId(invoiceId, effectiveFirmId).orElse(null)
                    : null);

            if (invoice != null) {
                List<InvoicePayment> allPayments = effectiveFirmId != null
                        ? invoicePaymentRepo.findByInvoiceIdAndFirmIdOrderByPaymentDateAscIdAsc(invoiceId,
                                effectiveFirmId)
                        : invoicePaymentRepo.findByInvoiceIdOrderByPaymentDateAscIdAsc(invoiceId);
                BigDecimal totalPaid = allPayments.stream()
                        .map(InvoicePayment::getAmount)
                        .filter(Objects::nonNull)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);

                List<SalesReturn> returns = effectiveFirmId != null
                        ? salesReturnRepo.findByInvoiceIdAndFirmIdOrderByCreatedAtDesc(invoiceId, effectiveFirmId)
                        : salesReturnRepo.findByInvoiceIdOrderByCreatedAtDesc(invoiceId);
                BigDecimal totalReturned = returns.stream()
                        .map(SalesReturn::getTotalRefundAmount)
                        .filter(Objects::nonNull)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);

                BigDecimal invoiceTotal = invoice.getTotalAmount() != null ? invoice.getTotalAmount() : BigDecimal.ZERO;
                BigDecimal effectiveReceivable = invoiceTotal.subtract(totalReturned);
                if (effectiveReceivable.compareTo(BigDecimal.ZERO) < 0) {
                    effectiveReceivable = BigDecimal.ZERO;
                }

                boolean isFullyPaid = (totalPaid.compareTo(effectiveReceivable) >= 0
                        && effectiveReceivable.compareTo(BigDecimal.ZERO) > 0)
                        || (effectiveReceivable.compareTo(BigDecimal.ZERO) == 0
                                && invoiceTotal.compareTo(BigDecimal.ZERO) > 0);

                invoice.setPaid(isFullyPaid);
                if (isFullyPaid) {
                    invoice.setStatus(InvoiceStatus.PAID);
                    if (notificationService != null && invoice.getId() != null) {
                        notificationService.resolveByEventKey(invoice.getFirmId(),
                                "billing:invoice:overdue:" + invoice.getId(), NotificationStatus.ACTIONED);
                    }
                } else if (invoice.getStatus() == InvoiceStatus.PAID) {
                    invoice.setStatus(InvoiceStatus.UNPAID);
                }
                invoiceRepo.save(invoice);
            }
        }

        return true;
    }

    // -------------------------
    // SALES RETURNS / CREDIT NOTES
    // -------------------------
    @Transactional(rollbackFor = Exception.class)
    public SalesReturn createSalesReturn(Long invoiceId, SalesReturnRequest request) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Invoice invoice = (currentFirmId != null
                ? invoiceRepo.findWithLockByIdAndFirmId(invoiceId, currentFirmId)
                : invoiceRepo.findWithLockById(invoiceId))
                .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Invoice not found in firm: " + invoiceId));

        if (invoice.getStatus() == InvoiceStatus.CANCELLED || invoice.getStatus() == InvoiceStatus.DRAFT
                || invoice.getStatus() == InvoiceStatus.ESTIMATE) {
            throw new IllegalStateException("Cannot return items for cancelled, draft or estimate documents");
        }

        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new IllegalArgumentException("At least one item must be returned");
        }

        Long firmId = invoice.getFirmId() != null
                ? invoice.getFirmId()
                : (request.getFirmId() != null ? request.getFirmId() : currentFirmId);

        String idempotencyKey = (request.getIdempotencyKey() != null && !request.getIdempotencyKey().trim().isEmpty())
                ? request.getIdempotencyKey().trim()
                : null;
        if (idempotencyKey != null && idempotencyKey.length() > 128) {
            throw new IllegalArgumentException("Idempotency key exceeds maximum length of 128 characters");
        }
        String requestFingerprint = computeSalesReturnFingerprint(invoiceId, request);

        // FIN-06: Transactional idempotency-key guard (prevents duplicate credit note,
        // stock restoration, and balance updates even if returnNumber differs)
        if (idempotencyKey != null && firmId != null) {
            Optional<SalesReturn> byKey = salesReturnRepo.findFirstByFirmIdAndIdempotencyKey(firmId, idempotencyKey);
            if (byKey.isPresent()) {
                SalesReturn existing = byKey.get();
                if (existing.getRequestFingerprint() != null
                        && !existing.getRequestFingerprint().equals(requestFingerprint)) {
                    throw new IllegalArgumentException(
                            "Idempotency key has already been used with different sales return data");
                }
                if (existing.getInvoice() != null && !invoiceId.equals(existing.getInvoice().getId())) {
                    throw new IllegalArgumentException("Idempotency key has already been used for another invoice");
                }
                return existing;
            }
        }

        // FIN-06: Backward-compatible duplicate-submission guard when explicit
        // returnNumber matches an existing return for this invoice
        if (request.getReturnNumber() != null && !request.getReturnNumber().trim().isEmpty() && firmId != null) {
            String requestedNo = request.getReturnNumber().trim();
            Optional<SalesReturn> existingReturn = salesReturnRepo.findFirstByFirmIdAndReturnNumber(firmId,
                    requestedNo);
            if (existingReturn.isPresent()) {
                SalesReturn existing = existingReturn.get();
                if (existing.getInvoice() != null && invoiceId.equals(existing.getInvoice().getId())) {
                    return existing;
                }
            }
        }

        String returnNumber = (request.getReturnNumber() != null && !request.getReturnNumber().trim().isEmpty())
                ? request.getReturnNumber().trim()
                : generateReturnNumber(firmId);

        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal taxTotal = BigDecimal.ZERO;
        BigDecimal returnCgstTotal = BigDecimal.ZERO;
        BigDecimal returnSgstTotal = BigDecimal.ZERO;
        BigDecimal returnIgstTotal = BigDecimal.ZERO;
        BigDecimal excludedTaxTotal = BigDecimal.ZERO;
        BigDecimal grandTotal = BigDecimal.ZERO;

        String custSnapshot = null;
        if (invoice.getCustomer() != null && invoice.getCustomer().getName() != null) {
            custSnapshot = invoice.getCustomer().getName();
        } else if (invoice.getCustomerNameSnapshot() != null) {
            custSnapshot = invoice.getCustomerNameSnapshot();
        }

        SalesReturn salesReturn = SalesReturn.builder()
                .firmId(firmId)
                .invoice(invoice)
                .customer(invoice.getCustomer())
                .customerNameSnapshot(custSnapshot)
                .returnNumber(returnNumber)
                .idempotencyKey(idempotencyKey)
                .requestFingerprint(requestFingerprint)
                .returnDate(request.getReturnDate() != null ? request.getReturnDate() : LocalDate.now())
                .reason(request.getReason() != null ? request.getReason().trim() : "Customer Return")
                .refundMode(request.getRefundMode() != null ? request.getRefundMode().trim() : "CASH")
                .notes(request.getNotes())
                .items(new ArrayList<>())
                .build();

        boolean excludeTax = Boolean.TRUE.equals(request.getExcludeTax());
        BigDecimal penaltyAmount = (request.getPenaltyAmount() != null
                && request.getPenaltyAmount().compareTo(BigDecimal.ZERO) > 0)
                        ? request.getPenaltyAmount().setScale(2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
        String penaltyReason = (request.getPenaltyReason() != null && !request.getPenaltyReason().trim().isEmpty())
                ? request.getPenaltyReason().trim()
                : null;

        // Query already-returned quantities for this invoice to enforce: returned <=
        // sold - previously returned
        Map<Long, Integer> previouslyReturnedByItemId = new HashMap<>();
        List<Object[]> itemReturnAggs = salesReturnItemRepo.sumReturnedQtyByInvoiceItemIdForInvoice(invoiceId);
        if (itemReturnAggs != null) {
            for (Object[] row : itemReturnAggs) {
                if (row[0] != null && row[1] != null) {
                    previouslyReturnedByItemId.put(((Number) row[0]).longValue(), ((Number) row[1]).intValue());
                }
            }
        }

        Map<Long, Integer> previouslyReturnedByProductId = new HashMap<>();
        List<Object[]> prodReturnAggs = salesReturnItemRepo.sumReturnedQtyByProductIdForInvoice(invoiceId);
        if (prodReturnAggs != null) {
            for (Object[] row : prodReturnAggs) {
                if (row[0] != null && row[1] != null) {
                    previouslyReturnedByProductId.put(((Number) row[0]).longValue(), ((Number) row[1]).intValue());
                }
            }
        }

        Map<Long, Integer> totalSoldByProductId = new HashMap<>();
        if (invoice.getItems() != null) {
            for (InvoiceItem it : invoice.getItems()) {
                if (it.getProduct() != null && it.getProduct().getId() != null && it.getQty() != null) {
                    totalSoldByProductId.merge(it.getProduct().getId(), it.getQty(), Integer::sum);
                }
            }
        }

        Map<Long, Integer> batchReturnedByItemId = new HashMap<>();
        Map<Long, Integer> batchReturnedByProductId = new HashMap<>();

        boolean isDiscountAware = Boolean.TRUE.equals(request.getIncludeOriginalDiscounts());
        BigDecimal returnGrossTotal = BigDecimal.ZERO;
        BigDecimal returnProdDiscTotal = BigDecimal.ZERO;
        BigDecimal returnInvDiscTotal = BigDecimal.ZERO;

        Map<Long, BigDecimal> priorGrossByItemId = new HashMap<>();
        Map<Long, BigDecimal> priorProdDiscByItemId = new HashMap<>();
        Map<Long, BigDecimal> priorInvDiscByItemId = new HashMap<>();
        Map<Long, BigDecimal> priorGstByItemId = new HashMap<>();

        if (isDiscountAware) {
            List<Object[]> allocatedAggs = salesReturnItemRepo.sumAllocatedAmountsByInvoiceItemIdForInvoice(invoiceId);
            if (allocatedAggs != null) {
                for (Object[] row : allocatedAggs) {
                    if (row[0] != null) {
                        Long itemId = ((Number) row[0]).longValue();
                        priorGrossByItemId.put(itemId, row[1] != null ? (BigDecimal) row[1] : BigDecimal.ZERO);
                        priorProdDiscByItemId.put(itemId, row[2] != null ? (BigDecimal) row[2] : BigDecimal.ZERO);
                        priorInvDiscByItemId.put(itemId, row[3] != null ? (BigDecimal) row[3] : BigDecimal.ZERO);
                        priorGstByItemId.put(itemId, row[4] != null ? (BigDecimal) row[4] : BigDecimal.ZERO);
                    }
                }
            }
        }

        for (SalesReturnRequest.SalesReturnItemRequest reqItem : request.getItems()) {
            int retQty = reqItem.getReturnQty() != null ? reqItem.getReturnQty() : 0;
            if (retQty <= 0)
                continue;

            // Find matching InvoiceItem
            InvoiceItem invItem = null;
            if (reqItem.getInvoiceItemId() != null && invoice.getItems() != null) {
                invItem = invoice.getItems().stream()
                        .filter(it -> it.getId() != null && it.getId().equals(reqItem.getInvoiceItemId()))
                        .findFirst()
                        .orElse(null);
            }

            BigDecimal unitPrice = reqItem.getUnitPrice() != null ? reqItem.getUnitPrice()
                    : (invItem != null && invItem.getPricePerUnit() != null ? invItem.getPricePerUnit()
                            : BigDecimal.ZERO);

            Product prod = invItem != null ? invItem.getProduct() : null;
            if (prod == null && reqItem.getProductId() != null) {
                prod = productRepo.findByIdAndFirmId(reqItem.getProductId(), firmId).orElse(null);
            }

            // Enforce returned quantity <= sold quantity - previously returned quantity
            int alreadyReturned = 0;
            if (invItem != null && invItem.getId() != null) {
                alreadyReturned = previouslyReturnedByItemId.getOrDefault(invItem.getId(), 0)
                        + batchReturnedByItemId.getOrDefault(invItem.getId(), 0);
                int soldQty = invItem.getQty() != null ? invItem.getQty() : 0;
                int maxAllowed = Math.max(0, soldQty - alreadyReturned);
                if (retQty > maxAllowed) {
                    throw new IllegalArgumentException("Cannot return " + retQty + " units of "
                            + invItem.getProductName() + ". Return quantity exceeds remaining returnable quantity ("
                            + maxAllowed + ")");
                }
                batchReturnedByItemId.merge(invItem.getId(), retQty, Integer::sum);
            }

            if (prod != null && prod.getId() != null) {
                int prodAlreadyReturned = previouslyReturnedByProductId.getOrDefault(prod.getId(), 0)
                        + batchReturnedByProductId.getOrDefault(prod.getId(), 0);
                int totalSold = totalSoldByProductId.getOrDefault(prod.getId(), 0);
                int maxAllowed = Math.max(0, totalSold - prodAlreadyReturned);
                if (retQty > maxAllowed) {
                    throw new IllegalArgumentException("Cannot return " + retQty + " units of product ID "
                            + prod.getId() + ". Return quantity exceeds remaining returnable quantity (" + maxAllowed
                            + ")");
                }
                batchReturnedByProductId.merge(prod.getId(), retQty, Integer::sum);
            }

            BigDecimal originalGstPct = (reqItem.getGstPercent() != null
                    && reqItem.getGstPercent().compareTo(BigDecimal.ZERO) >= 0)
                            ? reqItem.getGstPercent()
                            : (invItem != null && invItem.getGstPercent() != null ? invItem.getGstPercent()
                                    : (prod != null && prod.getGstPercentage() != null ? prod.getGstPercentage()
                                            : BigDecimal.ZERO));

            BigDecimal gstPct = excludeTax ? BigDecimal.ZERO : originalGstPct;

            BigDecimal itemGross = null;
            BigDecimal itemProductDiscount = null;
            BigDecimal itemInvoiceDiscount = null;
            BigDecimal itemLineSubtotal;
            BigDecimal itemTax;
            BigDecimal itemDiscount;

            if (isDiscountAware && invItem != null && invItem.getQty() != null && invItem.getQty() > 0) {
                int Q = invItem.getQty();
                BigDecimal P = invItem.getPricePerUnit() != null ? invItem.getPricePerUnit() : unitPrice;
                BigDecimal G_total = invItem.getAmountWithoutTax() != null ? invItem.getAmountWithoutTax()
                        : P.multiply(BigDecimal.valueOf(Q)).setScale(2, RoundingMode.HALF_UP);
                BigDecimal D_prod_total = invItem.getDiscountValue() != null ? invItem.getDiscountValue()
                        : BigDecimal.ZERO;
                if (D_prod_total.compareTo(G_total) > 0) {
                    D_prod_total = G_total;
                }
                if (D_prod_total.compareTo(BigDecimal.ZERO) < 0) {
                    D_prod_total = BigDecimal.ZERO;
                }

                BigDecimal T_total = invItem.getTaxableAmount() != null ? invItem.getTaxableAmount()
                        : G_total.subtract(D_prod_total);
                if (T_total.compareTo(BigDecimal.ZERO) < 0) {
                    T_total = BigDecimal.ZERO;
                }

                BigDecimal D_inv_total = G_total.subtract(D_prod_total).subtract(T_total);
                if (D_inv_total.compareTo(BigDecimal.ZERO) < 0) {
                    D_inv_total = BigDecimal.ZERO;
                }

                BigDecimal GST_total = invItem.getGstAmount() != null ? invItem.getGstAmount()
                        : T_total.multiply(originalGstPct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);

                int R = alreadyReturned;
                int R_prime = R + retQty;

                // Cumulative at R_prime:
                BigDecimal cumG;
                BigDecimal cumD_prod;
                BigDecimal cumD_inv;
                BigDecimal cumT;
                BigDecimal cumGST;

                if (R_prime == Q) {
                    cumG = G_total;
                    cumD_prod = D_prod_total;
                    cumD_inv = D_inv_total;
                    cumT = T_total;
                    cumGST = excludeTax ? BigDecimal.ZERO : GST_total;
                } else {
                    cumG = P.multiply(BigDecimal.valueOf(R_prime)).setScale(2, RoundingMode.HALF_UP);
                    cumD_prod = D_prod_total.multiply(BigDecimal.valueOf(R_prime))
                            .divide(BigDecimal.valueOf(Q), 2, RoundingMode.HALF_UP);
                    cumD_inv = D_inv_total.multiply(BigDecimal.valueOf(R_prime))
                            .divide(BigDecimal.valueOf(Q), 2, RoundingMode.HALF_UP);
                    cumT = cumG.subtract(cumD_prod).subtract(cumD_inv);
                    if (cumT.compareTo(BigDecimal.ZERO) < 0) {
                        cumT = BigDecimal.ZERO;
                    }
                    cumGST = excludeTax ? BigDecimal.ZERO
                            : cumT.multiply(gstPct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                }

                // Prior amounts at R:
                BigDecimal priorG;
                BigDecimal priorD_prod;
                BigDecimal priorD_inv;
                BigDecimal priorT;
                BigDecimal priorGST;

                BigDecimal recordedPriorGross = priorGrossByItemId.get(invItem.getId());
                if (recordedPriorGross != null && recordedPriorGross.compareTo(BigDecimal.ZERO) > 0) {
                    priorG = recordedPriorGross;
                    priorD_prod = priorProdDiscByItemId.getOrDefault(invItem.getId(), BigDecimal.ZERO);
                    priorD_inv = priorInvDiscByItemId.getOrDefault(invItem.getId(), BigDecimal.ZERO);
                    priorT = priorG.subtract(priorD_prod).subtract(priorD_inv);
                    priorGST = priorGstByItemId.getOrDefault(invItem.getId(), BigDecimal.ZERO);
                } else if (R > 0) {
                    priorG = P.multiply(BigDecimal.valueOf(R)).setScale(2, RoundingMode.HALF_UP);
                    priorD_prod = D_prod_total.multiply(BigDecimal.valueOf(R))
                            .divide(BigDecimal.valueOf(Q), 2, RoundingMode.HALF_UP);
                    priorD_inv = D_inv_total.multiply(BigDecimal.valueOf(R))
                            .divide(BigDecimal.valueOf(Q), 2, RoundingMode.HALF_UP);
                    priorT = priorG.subtract(priorD_prod).subtract(priorD_inv);
                    if (priorT.compareTo(BigDecimal.ZERO) < 0) {
                        priorT = BigDecimal.ZERO;
                    }
                    priorGST = excludeTax ? BigDecimal.ZERO
                            : priorT.multiply(gstPct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                } else {
                    priorG = BigDecimal.ZERO;
                    priorD_prod = BigDecimal.ZERO;
                    priorD_inv = BigDecimal.ZERO;
                    priorT = BigDecimal.ZERO;
                    priorGST = BigDecimal.ZERO;
                }

                itemGross = cumG.subtract(priorG);
                itemProductDiscount = cumD_prod.subtract(priorD_prod);
                itemInvoiceDiscount = cumD_inv.subtract(priorD_inv);
                itemLineSubtotal = cumT.subtract(priorT);
                itemTax = cumGST.subtract(priorGST);
                itemDiscount = itemProductDiscount.add(itemInvoiceDiscount);

                // Update running tracking for subsequent items in the same batch
                priorGrossByItemId.put(invItem.getId(), cumG);
                priorProdDiscByItemId.put(invItem.getId(), cumD_prod);
                priorInvDiscByItemId.put(invItem.getId(), cumD_inv);
                priorGstByItemId.put(invItem.getId(), cumGST);

                returnGrossTotal = returnGrossTotal.add(itemGross);
                returnProdDiscTotal = returnProdDiscTotal.add(itemProductDiscount);
                returnInvDiscTotal = returnInvDiscTotal.add(itemInvoiceDiscount);
            } else {
                // Preserved legacy return calculation when checkbox is unchecked or not
                // discount-aware
                BigDecimal effectiveUnitPrice;
                BigDecimal effectiveUnitDiscount = BigDecimal.ZERO;
                if (invItem != null && invItem.getQty() != null && invItem.getQty() > 0
                        && invItem.getTaxableAmount() != null) {
                    effectiveUnitPrice = invItem.getTaxableAmount().divide(BigDecimal.valueOf(invItem.getQty()), 4,
                            RoundingMode.HALF_UP);
                    BigDecimal listPrice = invItem.getPricePerUnit() != null ? invItem.getPricePerUnit() : unitPrice;
                    if (listPrice.compareTo(effectiveUnitPrice) > 0) {
                        effectiveUnitDiscount = listPrice.subtract(effectiveUnitPrice);
                    }
                } else {
                    effectiveUnitPrice = unitPrice;
                }

                if (invItem != null && invItem.getQty() != null && retQty == invItem.getQty()
                        && invItem.getTaxableAmount() != null) {
                    // Exact full line item return: use exact stored figures to prevent cumulative
                    // rounding drift
                    itemLineSubtotal = invItem.getTaxableAmount();
                    itemTax = excludeTax ? BigDecimal.ZERO
                            : (invItem.getGstAmount() != null ? invItem.getGstAmount() : BigDecimal.ZERO);
                    itemDiscount = invItem.getDiscountValue() != null ? invItem.getDiscountValue() : BigDecimal.ZERO;
                } else {
                    itemLineSubtotal = effectiveUnitPrice.multiply(BigDecimal.valueOf(retQty)).setScale(2,
                            RoundingMode.HALF_UP);
                    itemTax = itemLineSubtotal.multiply(gstPct).divide(BigDecimal.valueOf(100), 2,
                            RoundingMode.HALF_UP);
                    itemDiscount = effectiveUnitDiscount.multiply(BigDecimal.valueOf(retQty)).setScale(2,
                            RoundingMode.HALF_UP);
                }
            }

            BigDecimal itemTotal = itemLineSubtotal.add(itemTax);

            // AUDIT-032: GST Place of Supply decomposition for credit notes
            boolean isInterStateReturn = invoice.getIgstAmount() != null
                    && invoice.getIgstAmount().compareTo(BigDecimal.ZERO) > 0;
            BigDecimal itemCgst;
            BigDecimal itemSgst;
            BigDecimal itemIgst;

            if (isInterStateReturn) {
                itemIgst = itemTax;
                itemCgst = BigDecimal.ZERO.setScale(2);
                itemSgst = BigDecimal.ZERO.setScale(2);
            } else {
                BigDecimal half = itemTax.divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
                itemCgst = half;
                itemSgst = itemTax.subtract(half);
                itemIgst = BigDecimal.ZERO.setScale(2);
            }

            returnCgstTotal = returnCgstTotal.add(itemCgst);
            returnSgstTotal = returnSgstTotal.add(itemSgst);
            returnIgstTotal = returnIgstTotal.add(itemIgst);

            if (excludeTax && originalGstPct.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal itemExcludedTax = itemLineSubtotal.multiply(originalGstPct).divide(BigDecimal.valueOf(100),
                        2,
                        RoundingMode.HALF_UP);
                excludedTaxTotal = excludedTaxTotal.add(itemExcludedTax);
            }

            subtotal = subtotal.add(itemLineSubtotal);
            taxTotal = taxTotal.add(itemTax);
            grandTotal = grandTotal.add(itemTotal);

            SalesReturnItem returnItem = SalesReturnItem.builder()
                    .salesReturn(salesReturn)
                    .invoiceItem(invItem)
                    .product(prod)
                    .productName(reqItem.getProductName() != null ? reqItem.getProductName()
                            : (invItem != null && invItem.getProductName() != null ? invItem.getProductName()
                                    : "Returned Item"))
                    .hsnCode(invItem != null ? invItem.getHsnCode() : null)
                    .unit(invItem != null ? invItem.getUnit() : "pcs")
                    .returnQty(retQty)
                    .unitPrice(invItem != null && invItem.getPricePerUnit() != null ? invItem.getPricePerUnit()
                            : unitPrice)
                    .grossAmount(itemGross)
                    .productDiscount(itemProductDiscount)
                    .invoiceDiscount(itemInvoiceDiscount)
                    .discountValue(itemDiscount)
                    .gstPercent(originalGstPct)
                    .gstAmount(itemTax)
                    .cgstAmount(itemCgst)
                    .sgstAmount(itemSgst)
                    .igstAmount(itemIgst)
                    .refundTotal(itemTotal)
                    .build();

            salesReturn.getItems().add(returnItem);

            // Restore inventory to stock
            if (prod != null && prod.getId() != null) {
                productService.recordStockMovement(
                        prod.getId(),
                        firmId,
                        "SALE_RETURN",
                        BigDecimal.valueOf(retQty),
                        "SALES_RETURN",
                        returnNumber,
                        "Sales return for invoice "
                                + (invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber() : invoice.getId())
                                + " (" + returnItem.getProductName() + ")");
            }
        }

        if (salesReturn.getItems().isEmpty()) {
            throw new IllegalArgumentException("At least one item must have return quantity > 0");
        }

        // FIN-02: Reconcile original invoice round-off exactly once on the final (or
        // single full) return
        boolean allItemsFullyReturned = invoice.getItems() != null && !invoice.getItems().isEmpty();
        if (allItemsFullyReturned) {
            for (InvoiceItem origIt : invoice.getItems()) {
                int soldQty = origIt.getQty() != null ? origIt.getQty() : 0;
                if (soldQty <= 0)
                    continue;
                int totalReturnedForLine = origIt.getId() != null
                        ? (previouslyReturnedByItemId.getOrDefault(origIt.getId(), 0)
                                + batchReturnedByItemId.getOrDefault(origIt.getId(), 0))
                        : 0;
                if (totalReturnedForLine < soldQty) {
                    allItemsFullyReturned = false;
                    break;
                }
            }
        }
        if (allItemsFullyReturned && invoice.getRoundOff() != null
                && invoice.getRoundOff().compareTo(BigDecimal.ZERO) != 0) {
            grandTotal = grandTotal.add(invoice.getRoundOff());
        }

        BigDecimal netRefund = grandTotal.subtract(penaltyAmount);
        if (netRefund.compareTo(BigDecimal.ZERO) < 0) {
            netRefund = BigDecimal.ZERO;
        }

        if (isDiscountAware) {
            salesReturn.setIncludeDiscounts(true);
            salesReturn.setGrossAmount(returnGrossTotal);
            salesReturn.setProductDiscountAmount(returnProdDiscTotal);
            salesReturn.setInvoiceDiscountAmount(returnInvDiscTotal);
        } else {
            salesReturn.setIncludeDiscounts(false);
            salesReturn.setGrossAmount(BigDecimal.ZERO);
            salesReturn.setProductDiscountAmount(BigDecimal.ZERO);
            salesReturn.setInvoiceDiscountAmount(BigDecimal.ZERO);
        }

        salesReturn.setSubtotal(subtotal);
        salesReturn.setTaxAmount(taxTotal);
        salesReturn.setCgstAmount(returnCgstTotal);
        salesReturn.setSgstAmount(returnSgstTotal);
        salesReturn.setIgstAmount(returnIgstTotal);
        salesReturn.setExcludedTaxAmount(excludedTaxTotal);
        salesReturn.setPenaltyAmount(penaltyAmount);
        salesReturn.setPenaltyReason(penaltyReason);
        salesReturn.setTotalRefundAmount(netRefund);

        SalesReturn saved = salesReturnRepo.save(salesReturn);
        if (forecastIngestionService != null) {
            try {
                forecastIngestionService.syncSalesReturn(saved);
            } catch (Exception e) {
                log.error("Failed to sync sales return to forecasting: {}", e.getMessage());
            }
        }
        syncForecastForInvoice(invoice);
        if (saved.getReturnNumber() != null) {
            syncSequenceIfApplicable(saved.getFirmId(), saved.getReturnNumber(), "CN-", "LAST_RETURN_SEQ_");
        }
        if (uowTrackingService != null && saved != null) {
            uowTrackingService.recordCompletedOperation(
                    "SALES_RETURN",
                    saved.getFirmId(),
                    com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
                    "SALES_RETURN",
                    String.valueOf(saved.getId()),
                    null);
        }
        return saved;
    }

    public String peekNextReturnNumber(Long firmId) {
        Long safeFirmId = firmId != null ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (safeFirmId == null) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Active firm context is required to peek return number");
        }
        if (sequenceService != null) {
            return sequenceService.peekNextNumber(com.billing.simple.billsoft.service.DocumentType.SALES_RETURN,
                    safeFirmId);
        }
        String configKey = "LAST_RETURN_SEQ_" + safeFirmId;
        long lastSeq = appConfigRepo.findById(configKey)
                .map(AppConfig::getConfigValue)
                .map(v -> {
                    try {
                        return Long.parseLong(v);
                    } catch (Exception e) {
                        return 0L;
                    }
                }).orElse(0L);

        long nextSeq = Math.max(lastSeq + 1, salesReturnRepo.countByFirmId(safeFirmId) + 1);
        return String.format("CN-%04d", nextSeq);
    }

    public synchronized String generateReturnNumber(Long firmId) {
        Long safeFirmId = firmId != null ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (safeFirmId == null) {
            throw new com.billing.simple.billsoft.security.TenantSecurityException(
                    "Active firm context is required to generate return number");
        }
        if (sequenceService != null) {
            return sequenceService.generateNextNumber(com.billing.simple.billsoft.service.DocumentType.SALES_RETURN,
                    safeFirmId);
        }
        String nextNo = peekNextReturnNumber(safeFirmId);
        try {
            long nextSeq = Long.parseLong(nextNo.substring(3));
            String configKey = "LAST_RETURN_SEQ_" + safeFirmId;
            appConfigRepo.save(new AppConfig(configKey, String.valueOf(nextSeq)));
        } catch (Exception ignored) {
        }
        return nextNo;
    }

    public List<SalesReturn> getSalesReturnsForInvoice(Long invoiceId) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (currentFirmId != null) {
            return salesReturnRepo.findByInvoiceIdAndFirmIdOrderByCreatedAtDesc(invoiceId, currentFirmId);
        }
        return salesReturnRepo.findByInvoiceIdOrderByCreatedAtDesc(invoiceId);
    }

    public List<SalesReturn> getAllSalesReturns(Long firmId) {
        Long targetFirmId = firmId != null ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (targetFirmId == null)
            return Collections.emptyList();
        return salesReturnRepo.findByFirmIdOrderByReturnDateDescCreatedAtDesc(targetFirmId);
    }

    public com.billing.simple.billsoft.dtos.PageResponse<SalesReturn> getPaginatedSalesReturns(Long firmId,
            org.springframework.data.domain.Pageable pageable) {
        Long targetFirmId = firmId != null ? firmId
                : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (targetFirmId == null)
            return com.billing.simple.billsoft.dtos.PageResponse.empty(pageable.getPageNumber(),
                    pageable.getPageSize());
        org.springframework.data.domain.Page<SalesReturn> p = salesReturnRepo
                .findByFirmIdOrderByReturnDateDescCreatedAtDesc(targetFirmId, pageable);
        return com.billing.simple.billsoft.dtos.PageResponse.of(p);
    }

    public SalesReturn getSalesReturnById(Long id) {
        Long currentFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (currentFirmId != null) {
            return salesReturnRepo.findByIdAndFirmId(id, currentFirmId).orElse(null);
        }
        return salesReturnRepo.findById(id).orElse(null);
    }

    private String computeSalesReturnFingerprint(Long invoiceId, SalesReturnRequest request) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("inv=").append(invoiceId)
                    .append("|date=")
                    .append(request.getReturnDate() != null ? request.getReturnDate().toString() : "null")
                    .append("|mode=")
                    .append(request.getRefundMode() != null
                            ? request.getRefundMode().trim().toUpperCase(java.util.Locale.ROOT)
                            : "CASH")
                    .append("|exTax=").append(Boolean.TRUE.equals(request.getExcludeTax()))
                    .append("|incDisc=").append(Boolean.TRUE.equals(request.getIncludeOriginalDiscounts()))
                    .append("|pen=")
                    .append(request.getPenaltyAmount() != null
                            ? request.getPenaltyAmount().setScale(2, RoundingMode.HALF_UP).toPlainString()
                            : "0.00")
                    .append("|reason=").append(request.getReason() != null ? request.getReason().trim() : "")
                    .append("|notes=").append(request.getNotes() != null ? request.getNotes().trim() : "");

            List<SalesReturnRequest.SalesReturnItemRequest> sortedItems = new ArrayList<>();
            if (request.getItems() != null) {
                for (SalesReturnRequest.SalesReturnItemRequest it : request.getItems()) {
                    if (it != null && it.getReturnQty() != null && it.getReturnQty() > 0) {
                        sortedItems.add(it);
                    }
                }
            }
            sortedItems.sort(java.util.Comparator
                    .comparing((SalesReturnRequest.SalesReturnItemRequest it) -> it.getInvoiceItemId() != null
                            ? it.getInvoiceItemId()
                            : -1L)
                    .thenComparing(it -> it.getProductId() != null ? it.getProductId() : -1L)
                    .thenComparing(it -> it.getReturnQty() != null ? it.getReturnQty() : 0));

            for (SalesReturnRequest.SalesReturnItemRequest it : sortedItems) {
                sb.append("|item:")
                        .append(it.getInvoiceItemId() != null ? it.getInvoiceItemId() : "")
                        .append(",")
                        .append(it.getProductId() != null ? it.getProductId() : "")
                        .append(",")
                        .append(it.getReturnQty() != null ? it.getReturnQty() : 0)
                        .append(",")
                        .append(it.getUnitPrice() != null
                                ? it.getUnitPrice().setScale(2, RoundingMode.HALF_UP).toPlainString()
                                : "")
                        .append(",")
                        .append(it.getGstPercent() != null
                                ? it.getGstPercent().setScale(2, RoundingMode.HALF_UP).toPlainString()
                                : "");
            }

            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            return String.valueOf(Objects.hash(invoiceId, request.getReturnDate(), request.getRefundMode(),
                    request.getExcludeTax(), request.getIncludeOriginalDiscounts(), request.getPenaltyAmount()));
        }
    }
}
