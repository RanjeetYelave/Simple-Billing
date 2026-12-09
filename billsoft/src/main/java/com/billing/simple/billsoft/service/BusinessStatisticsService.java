package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.Employee;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.entities.InvoiceStatus;
import com.billing.simple.billsoft.entities.PurchaseOrderStatus;
import com.billing.simple.billsoft.repo.EmployeeRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.repo.UowEventRepository;
import com.billing.simple.billsoft.util.DataDirectoryResolver;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Aggregated Business Statistics, Historical UoW Reconstruction, and Storage Diagnostics service.
 * Uses database-level COUNT/SUM/GROUP BY aggregations without loading raw entity lists into memory.
 */
@Service
public class BusinessStatisticsService {

    private final UowEventRepository uowEventRepository;
    private final UowTrackingService uowTrackingService;
    private final FirmDetailsRepository firmDetailsRepository;
    private final EmployeeRepository employeeRepository;

    @PersistenceContext
    private EntityManager em;

    private static final long CACHE_TTL_MS = 15_000L;

    private static final class CacheEntry {
        final long expiresAtMs;
        final Map<String, Object> data;

        CacheEntry(long expiresAtMs, Map<String, Object> data) {
            this.expiresAtMs = expiresAtMs;
            this.data = data;
        }
    }

    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public BusinessStatisticsService(
            UowEventRepository uowEventRepository,
            UowTrackingService uowTrackingService,
            FirmDetailsRepository firmDetailsRepository,
            EmployeeRepository employeeRepository) {
        this.uowEventRepository = uowEventRepository;
        this.uowTrackingService = uowTrackingService;
        this.firmDetailsRepository = firmDetailsRepository;
        this.employeeRepository = employeeRepository;
    }

    @PostConstruct
    public void init() {
        uowTrackingService.registerCacheInvalidator(this::invalidateCache);
    }

    public void invalidateCache(Long firmId) {
        if (firmId == null) {
            cache.clear();
        } else {
            // Invalidate firm-specific and installation-wide ("all") entries
            cache.keySet().removeIf(k -> k.startsWith("f:" + firmId + ":") || k.startsWith("f:ALL:"));
        }
    }

    public record PeriodWindow(String key, LocalDateTime start, LocalDateTime end, long elapsedDays) {}

    public PeriodWindow resolvePeriod(String periodKey, LocalDate customFrom, LocalDate customTo) {
        LocalDate today = LocalDate.now(uowTrackingService.getClock());
        String norm = periodKey != null ? periodKey.trim().toUpperCase() : "MONTH";
        LocalDateTime now = LocalDateTime.now(uowTrackingService.getClock());

        return switch (norm) {
            case "TODAY" -> new PeriodWindow("TODAY", today.atStartOfDay(), today.plusDays(1).atStartOfDay(), 1L);
            case "WEEK" -> {
                LocalDate start = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                long days = Math.max(1L, ChronoUnit.DAYS.between(start, today) + 1);
                yield new PeriodWindow("WEEK", start.atStartOfDay(), start.plusWeeks(1).atStartOfDay(), days);
            }
            case "QUARTER" -> {
                int qMonth = ((today.getMonthValue() - 1) / 3) * 3 + 1;
                LocalDate start = LocalDate.of(today.getYear(), qMonth, 1);
                long days = Math.max(1L, ChronoUnit.DAYS.between(start, today) + 1);
                yield new PeriodWindow("QUARTER", start.atStartOfDay(), start.plusMonths(3).atStartOfDay(), days);
            }
            case "YEAR" -> {
                LocalDate start = LocalDate.of(today.getYear(), 1, 1);
                long days = Math.max(1L, ChronoUnit.DAYS.between(start, today) + 1);
                yield new PeriodWindow("YEAR", start.atStartOfDay(), start.plusYears(1).atStartOfDay(), days);
            }
            case "ALL", "ALL_TIME" -> new PeriodWindow("ALL_TIME",
                    LocalDateTime.of(1970, 1, 1, 0, 0),
                    today.plusDays(1).atStartOfDay(),
                    Math.max(1L, ChronoUnit.DAYS.between(LocalDate.of(2020, 1, 1), today) + 1));
            case "CUSTOM" -> {
                LocalDate s = customFrom != null ? customFrom : today.minusDays(29);
                LocalDate e = customTo != null ? customTo : today;
                if (e.isBefore(s)) e = s;
                long days = Math.max(1L, ChronoUnit.DAYS.between(s, e) + 1);
                yield new PeriodWindow("CUSTOM", s.atStartOfDay(), e.plusDays(1).atStartOfDay(), days);
            }
            default -> {
                LocalDate start = today.withDayOfMonth(1);
                long days = Math.max(1L, ChronoUnit.DAYS.between(start, today) + 1);
                yield new PeriodWindow("MONTH", start.atStartOfDay(), start.plusMonths(1).atStartOfDay(), days);
            }
        };
    }

    /**
     * Compact Unit of Work Run Rate for the main Dashboard KPI card.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getUowRunRate(Long firmId) {
        String cacheKey = "f:" + (firmId != null ? firmId : "ALL") + ":runrate";
        CacheEntry cached = cache.get(cacheKey);
        long nowMs = System.currentTimeMillis();
        if (cached != null && cached.expiresAtMs > nowMs) {
            return cached.data;
        }

        LocalDateTime trackingStart = uowTrackingService.getOrInitTrackingStartDate();
        PeriodWindow wToday = resolvePeriod("TODAY", null, null);
        PeriodWindow wWeek = resolvePeriod("WEEK", null, null);
        PeriodWindow wMonth = resolvePeriod("MONTH", null, null);
        PeriodWindow wQuarter = resolvePeriod("QUARTER", null, null);
        PeriodWindow wYear = resolvePeriod("YEAR", null, null);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("firmId", firmId);
        res.put("today", computeUowTotal(firmId, wToday.start(), wToday.end(), trackingStart).total());
        res.put("week", computeUowTotal(firmId, wWeek.start(), wWeek.end(), trackingStart).total());
        res.put("month", computeUowTotal(firmId, wMonth.start(), wMonth.end(), trackingStart).total());
        res.put("quarter", computeUowTotal(firmId, wQuarter.start(), wQuarter.end(), trackingStart).total());
        res.put("year", computeUowTotal(firmId, wYear.start(), wYear.end(), trackingStart).total());
        res.put("trackingStartedAt", trackingStart.toString());
        res.put("generatedAt", LocalDateTime.now(uowTrackingService.getClock()).toString());

        cache.put(cacheKey, new CacheEntry(nowMs + CACHE_TTL_MS, res));
        return res;
    }

    public record UowBreakdown(long total, long tracked, long reconstructed, Map<String, Long> byOperation) {}

    /**
     * Computes disjoint UoW counts:
     * - Tracked UoW from uow_events where occurredAt >= trackingStart
     * - Historical reconstructed UoW from source tables where createdAt < min(end, trackingStart)
     */
    @Transactional(readOnly = true)
    public UowBreakdown computeUowTotal(Long firmId, LocalDateTime start, LocalDateTime end, LocalDateTime trackingStart) {
        long tracked = 0L;
        Map<String, Long> byOp = new LinkedHashMap<>();

        if (end.isAfter(trackingStart)) {
            LocalDateTime tStart = start.isAfter(trackingStart) ? start : trackingStart;
            List<Object[]> rows = uowEventRepository.countByOperationType(firmId, tStart, end);
            for (Object[] r : rows) {
                String op = String.valueOf(r[0]);
                long cnt = ((Number) r[1]).longValue();
                tracked += cnt;
                byOp.merge(op, cnt, Long::sum);
            }
        }

        long reconstructed = 0L;
        if (start.isBefore(trackingStart)) {
            LocalDateTime hEnd = end.isBefore(trackingStart) ? end : trackingStart;
            Map<String, Long> hist = reconstructHistoricalUow(firmId, start, hEnd);
            for (Map.Entry<String, Long> e : hist.entrySet()) {
                reconstructed += e.getValue();
                byOp.merge(e.getKey(), e.getValue(), Long::sum);
            }
        }

        return new UowBreakdown(tracked + reconstructed, tracked, reconstructed, byOp);
    }

    private Map<String, Long> reconstructHistoricalUow(Long firmId, LocalDateTime start, LocalDateTime end) {
        Map<String, Long> m = new LinkedHashMap<>();
        putIfPositive(m, "INVOICE_FINALIZE", countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est) AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("draft", InvoiceStatus.DRAFT, "cancel", InvoiceStatus.CANCELLED, "est", InvoiceStatus.ESTIMATE)));
        putIfPositive(m, "QUOTATION_CREATE", countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status = :est AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("est", InvoiceStatus.ESTIMATE)));
        putIfPositive(m, "SALES_RETURN", countQuery(
                "SELECT COUNT(r) FROM SalesReturn r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "PO_ISSUE", countQuery(
                "SELECT COUNT(p) FROM PurchaseOrder p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.status NOT IN (:draft, :cancel) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of("draft", PurchaseOrderStatus.DRAFT, "cancel", PurchaseOrderStatus.CANCELLED)));
        putIfPositive(m, "PO_RECEIPT", countQuery(
                "SELECT COUNT(r) FROM PurchaseOrderReceipt r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "STOCK_ADJUSTMENT", countQuery(
                "SELECT COUNT(sm) FROM StockMovement sm WHERE (:fid IS NULL OR sm.firmId = :fid) AND sm.referenceType = 'MANUAL' AND sm.createdAt >= :s AND sm.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "INVOICE_PAYMENT", countQuery(
                "SELECT COUNT(p) FROM InvoicePayment p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "PARTY_PAYMENT", countQuery(
                "SELECT COUNT(p) FROM PartyPayment p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "EXPENSE_RECORD", countQuery(
                "SELECT COUNT(ex) FROM PlannerTransaction ex WHERE ex.type = 'EXPENSE' AND (:fid IS NULL OR ex.firmId = :fid) AND ex.createdAt >= :s AND ex.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "CUSTOMER_CREATE", countQuery(
                "SELECT COUNT(c) FROM Customer c WHERE (:fid IS NULL OR c.firmId = :fid) AND c.createdAt >= :s AND c.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "SUPPLIER_CREATE", countQuery(
                "SELECT COUNT(p) FROM Party p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "CRM_ACTIVITY", countQuery(
                "SELECT COUNT(a) FROM CustomerCollectionActivity a WHERE (:fid IS NULL OR a.firmId = :fid) AND a.createdAt >= :s AND a.createdAt < :e",
                firmId, start, end, Map.of()));
        putIfPositive(m, "REMINDER_CREATE", countQuery(
                "SELECT COUNT(r) FROM Reminder r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of()));
        return m;
    }

    private void putIfPositive(Map<String, Long> m, String key, long val) {
        if (val > 0) m.put(key, val);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getBusinessStatistics(String periodKey, Long firmId, Long employeeId, LocalDate from, LocalDate to) {
        String cacheKey = "f:" + (firmId != null ? firmId : "ALL")
                + ":p:" + (periodKey != null ? periodKey : "MONTH")
                + ":e:" + (employeeId != null ? employeeId : "ALL")
                + ":" + (from != null ? from : "") + ":" + (to != null ? to : "");
        CacheEntry cached = cache.get(cacheKey);
        long nowMs = System.currentTimeMillis();
        if (cached != null && cached.expiresAtMs > nowMs) {
            return cached.data;
        }

        PeriodWindow pw = resolvePeriod(periodKey, from, to);
        LocalDateTime trackingStart = uowTrackingService.getOrInitTrackingStartDate();
        UowBreakdown uow = computeUowTotal(firmId, pw.start(), pw.end(), trackingStart);

        // Build daily trend map across tracked UoW + finalized invoices in period
        Map<String, Long> dailyTrend = buildDailyUowTrend(firmId, pw.start(), pw.end(), trackingStart);

        // Equivalent previous period comparison (accounting for elapsed days)
        LocalDateTime prevStart = pw.start().minusDays(pw.elapsedDays());
        LocalDateTime prevEnd = pw.start();
        UowBreakdown prevUow = computeUowTotal(firmId, prevStart, prevEnd, trackingStart);

        Map<String, Object> periodInfo = new LinkedHashMap<>();
        periodInfo.put("key", pw.key());
        periodInfo.put("start", pw.start().toString());
        periodInfo.put("end", pw.end().toString());
        periodInfo.put("elapsedDays", pw.elapsedDays());
        periodInfo.put("trackingStartedAt", trackingStart.toString());

        Map<String, Object> uowMap = new LinkedHashMap<>();
        uowMap.put("total", uow.total());
        uowMap.put("tracked", uow.tracked());
        uowMap.put("reconstructed", uow.reconstructed());
        uowMap.put("dailyAverage", BigDecimal.valueOf(uow.total())
                .divide(BigDecimal.valueOf(Math.max(1L, pw.elapsedDays())), 2, RoundingMode.HALF_UP));
        uowMap.put("byOperationType", uow.byOperation());
        uowMap.put("dailyTrend", dailyTrend);
        uowMap.put("previousTotal", prevUow.total());
        if (prevUow.total() > 0) {
            double pct = ((double) (uow.total() - prevUow.total()) / prevUow.total()) * 100.0;
            uowMap.put("deltaPercent", BigDecimal.valueOf(pct).setScale(1, RoundingMode.HALF_UP));
        } else {
            uowMap.put("deltaPercent", null);
        }

        // Module metrics (all DB aggregated)
        Map<String, Object> modules = new LinkedHashMap<>();
        modules.put("sales", buildSalesMetrics(firmId, pw.start(), pw.end()));
        modules.put("purchases", buildPurchaseMetrics(firmId, pw.start(), pw.end()));
        modules.put("inventory", buildInventoryMetrics(firmId, pw.start(), pw.end()));
        modules.put("finance", buildFinanceMetrics(firmId, pw.start(), pw.end()));
        modules.put("customersAndSuppliers", buildPartyMetrics(firmId, pw.start(), pw.end()));
        modules.put("crmAndEmployees", buildCrmEmployeeMetrics(firmId, pw.start(), pw.end(), trackingStart));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("firmId", firmId);
        res.put("period", periodInfo);
        res.put("uow", uowMap);
        res.put("modules", modules);
        res.put("firmBreakdown", firmId == null ? buildFirmBreakdown(pw.start(), pw.end(), trackingStart) : List.of());
        res.put("generatedAt", LocalDateTime.now(uowTrackingService.getClock()).toString());

        cache.put(cacheKey, new CacheEntry(nowMs + CACHE_TTL_MS, res));
        return res;
    }

    private Map<String, Long> buildDailyUowTrend(Long firmId, LocalDateTime start, LocalDateTime end, LocalDateTime trackingStart) {
        Map<String, Long> trend = new TreeMap<>();
        if (end.isAfter(trackingStart)) {
            LocalDateTime tStart = start.isAfter(trackingStart) ? start : trackingStart;
            for (Object[] r : uowEventRepository.countDailyTrend(firmId, tStart, end)) {
                trend.merge(String.valueOf(r[0]), ((Number) r[1]).longValue(), Long::sum);
            }
        }
        if (start.isBefore(trackingStart)) {
            LocalDateTime hEnd = end.isBefore(trackingStart) ? end : trackingStart;
            List<Object[]> invDaily = em.createQuery(
                            "SELECT FUNCTION('FORMATDATETIME', i.createdAt, 'yyyy-MM-dd'), COUNT(i) FROM Invoice i " +
                                    "WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel) AND i.createdAt >= :s AND i.createdAt < :e " +
                                    "GROUP BY FUNCTION('FORMATDATETIME', i.createdAt, 'yyyy-MM-dd')", Object[].class)
                    .setParameter("fid", firmId)
                    .setParameter("draft", InvoiceStatus.DRAFT)
                    .setParameter("cancel", InvoiceStatus.CANCELLED)
                    .setParameter("s", start)
                    .setParameter("e", hEnd)
                    .getResultList();
            for (Object[] r : invDaily) {
                trend.merge(String.valueOf(r[0]), ((Number) r[1]).longValue(), Long::sum);
            }
        }
        return trend;
    }

    private Map<String, Object> buildSalesMetrics(Long firmId, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> m = new LinkedHashMap<>();
        long finalized = countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est) AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("draft", InvoiceStatus.DRAFT, "cancel", InvoiceStatus.CANCELLED, "est", InvoiceStatus.ESTIMATE));
        long paid = countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status = :paid AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("paid", InvoiceStatus.PAID));
        long unpaid = countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status IN (:unpaid, :overdue, :sent, :fin) AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("unpaid", InvoiceStatus.UNPAID, "overdue", InvoiceStatus.OVERDUE, "sent", InvoiceStatus.SENT, "fin", InvoiceStatus.FINAL));
        long drafts = countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status = :draft AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("draft", InvoiceStatus.DRAFT));
        long cancelled = countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status = :cancel AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("cancel", InvoiceStatus.CANCELLED));
        long quotes = countQuery(
                "SELECT COUNT(i) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status = :est AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("est", InvoiceStatus.ESTIMATE));
        long returns = countQuery(
                "SELECT COUNT(r) FROM SalesReturn r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of());

        BigDecimal grossBilled = sumQuery(
                "SELECT COALESCE(SUM(i.totalAmount), 0) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est) AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("draft", InvoiceStatus.DRAFT, "cancel", InvoiceStatus.CANCELLED, "est", InvoiceStatus.ESTIMATE));
        BigDecimal totalTax = sumQuery(
                "SELECT COALESCE(SUM(i.totalTax), 0) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est) AND i.createdAt >= :s AND i.createdAt < :e",
                firmId, start, end, Map.of("draft", InvoiceStatus.DRAFT, "cancel", InvoiceStatus.CANCELLED, "est", InvoiceStatus.ESTIMATE));
        BigDecimal returnsTotal = sumQuery(
                "SELECT COALESCE(SUM(r.totalRefundAmount), 0) FROM SalesReturn r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of());

        m.put("finalizedInvoices", finalized);
        m.put("paidInvoices", paid);
        m.put("unpaidInvoices", unpaid);
        m.put("draftInvoices", drafts);
        m.put("cancelledInvoices", cancelled);
        m.put("quotations", quotes);
        m.put("salesReturns", returns);
        m.put("grossBilled", grossBilled);
        m.put("returnsAmount", returnsTotal);
        m.put("netRevenue", grossBilled.subtract(returnsTotal));
        m.put("taxAmount", totalTax);
        return m;
    }

    private Map<String, Object> buildPurchaseMetrics(Long firmId, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> m = new LinkedHashMap<>();
        long issued = countQuery(
                "SELECT COUNT(p) FROM PurchaseOrder p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.status NOT IN (:draft, :cancel) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of("draft", PurchaseOrderStatus.DRAFT, "cancel", PurchaseOrderStatus.CANCELLED));
        long received = countQuery(
                "SELECT COUNT(p) FROM PurchaseOrder p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.status = :rec AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of("rec", PurchaseOrderStatus.RECEIVED));
        long receipts = countQuery(
                "SELECT COUNT(r) FROM PurchaseOrderReceipt r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of());
        BigDecimal poTotal = sumQuery(
                "SELECT COALESCE(SUM(p.totalAmount), 0) FROM PurchaseOrder p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.status NOT IN (:draft, :cancel) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of("draft", PurchaseOrderStatus.DRAFT, "cancel", PurchaseOrderStatus.CANCELLED));
        m.put("issuedPurchaseOrders", issued);
        m.put("receivedPurchaseOrders", received);
        m.put("purchaseReceipts", receipts);
        m.put("totalPoAmount", poTotal);
        return m;
    }

    private Map<String, Object> buildInventoryMetrics(Long firmId, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> m = new LinkedHashMap<>();
        long activeProducts = em.createQuery(
                        "SELECT COUNT(p) FROM Product p WHERE (:fid IS NULL OR p.firmId = :fid) AND (p.isArchived IS NULL OR p.isArchived = false)", Long.class)
                .setParameter("fid", firmId).getSingleResult();
        long archivedProducts = em.createQuery(
                        "SELECT COUNT(p) FROM Product p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.isArchived = true", Long.class)
                .setParameter("fid", firmId).getSingleResult();
        long lowStock = em.createQuery(
                        "SELECT COUNT(p) FROM Product p WHERE (:fid IS NULL OR p.firmId = :fid) AND (p.isArchived IS NULL OR p.isArchived = false) AND p.stockQuantity <= COALESCE(p.minStockLevel, 5)", Long.class)
                .setParameter("fid", firmId).getSingleResult();
        BigDecimal stockVal = em.createQuery(
                        "SELECT COALESCE(SUM(COALESCE(p.stockQuantity, 0) * COALESCE(p.costPrice, p.price, 0)), 0) FROM Product p WHERE (:fid IS NULL OR p.firmId = :fid) AND (p.isArchived IS NULL OR p.isArchived = false)", BigDecimal.class)
                .setParameter("fid", firmId).getSingleResult();
        long manualAdj = countQuery(
                "SELECT COUNT(sm) FROM StockMovement sm WHERE (:fid IS NULL OR sm.firmId = :fid) AND sm.referenceType = 'MANUAL' AND sm.createdAt >= :s AND sm.createdAt < :e",
                firmId, start, end, Map.of());
        long totalMovements = countQuery(
                "SELECT COUNT(sm) FROM StockMovement sm WHERE (:fid IS NULL OR sm.firmId = :fid) AND sm.createdAt >= :s AND sm.createdAt < :e",
                firmId, start, end, Map.of());

        m.put("activeProducts", activeProducts);
        m.put("archivedProducts", archivedProducts);
        m.put("lowStockProducts", lowStock);
        m.put("inventoryValuation", stockVal != null ? stockVal : BigDecimal.ZERO);
        m.put("manualAdjustments", manualAdj);
        m.put("totalStockMovements", totalMovements);
        return m;
    }

    private Map<String, Object> buildFinanceMetrics(Long firmId, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> m = new LinkedHashMap<>();
        long invPayCount = countQuery(
                "SELECT COUNT(p) FROM InvoicePayment p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of());
        BigDecimal collections = sumQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM InvoicePayment p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of());
        long partyPayCount = countQuery(
                "SELECT COUNT(p) FROM PartyPayment p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of());
        BigDecimal vendorOutflow = sumQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM PartyPayment p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of());
        long expensesCount = countQuery(
                "SELECT COUNT(ex) FROM PlannerTransaction ex WHERE ex.type = 'EXPENSE' AND (:fid IS NULL OR ex.firmId = :fid) AND ex.createdAt >= :s AND ex.createdAt < :e",
                firmId, start, end, Map.of());
        BigDecimal expensesTotal = sumQuery(
                "SELECT COALESCE(SUM(ex.amount), 0) FROM PlannerTransaction ex WHERE ex.type = 'EXPENSE' AND (:fid IS NULL OR ex.firmId = :fid) AND ex.createdAt >= :s AND ex.createdAt < :e",
                firmId, start, end, Map.of());

        BigDecimal totalBilledAllTime = em.createQuery(
                        "SELECT COALESCE(SUM(i.totalAmount), 0) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est)", BigDecimal.class)
                .setParameter("fid", firmId)
                .setParameter("draft", InvoiceStatus.DRAFT)
                .setParameter("cancel", InvoiceStatus.CANCELLED)
                .setParameter("est", InvoiceStatus.ESTIMATE)
                .getSingleResult();
        BigDecimal totalCollectedAllTime = em.createQuery(
                        "SELECT COALESCE(SUM(p.amount), 0) FROM InvoicePayment p WHERE (:fid IS NULL OR p.firmId = :fid)", BigDecimal.class)
                .setParameter("fid", firmId).getSingleResult();
        BigDecimal totalReturnsAllTime = em.createQuery(
                        "SELECT COALESCE(SUM(r.totalRefundAmount), 0) FROM SalesReturn r WHERE (:fid IS NULL OR r.firmId = :fid)", BigDecimal.class)
                .setParameter("fid", firmId).getSingleResult();
        BigDecimal receivables = totalBilledAllTime.subtract(totalCollectedAllTime).subtract(totalReturnsAllTime).max(BigDecimal.ZERO);

        BigDecimal poAllTime = em.createQuery(
                        "SELECT COALESCE(SUM(p.totalAmount), 0) FROM PurchaseOrder p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.status NOT IN (:draft, :cancel)", BigDecimal.class)
                .setParameter("fid", firmId)
                .setParameter("draft", PurchaseOrderStatus.DRAFT)
                .setParameter("cancel", PurchaseOrderStatus.CANCELLED)
                .getSingleResult();
        BigDecimal partyPaidAllTime = em.createQuery(
                        "SELECT COALESCE(SUM(p.amount), 0) FROM PartyPayment p WHERE (:fid IS NULL OR p.firmId = :fid)", BigDecimal.class)
                .setParameter("fid", firmId).getSingleResult();
        BigDecimal payables = poAllTime.subtract(partyPaidAllTime).max(BigDecimal.ZERO);

        m.put("invoicePaymentsCount", invPayCount);
        m.put("collections", collections);
        m.put("partyPaymentsCount", partyPayCount);
        m.put("vendorOutflow", vendorOutflow);
        m.put("expensesCount", expensesCount);
        m.put("expensesTotal", expensesTotal);
        m.put("outstandingReceivables", receivables);
        m.put("vendorPayables", payables);
        return m;
    }

    private Map<String, Object> buildPartyMetrics(Long firmId, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> m = new LinkedHashMap<>();
        long totalCustomers = em.createQuery("SELECT COUNT(c) FROM Customer c WHERE (:fid IS NULL OR c.firmId = :fid)", Long.class)
                .setParameter("fid", firmId).getSingleResult();
        long newCustomers = countQuery(
                "SELECT COUNT(c) FROM Customer c WHERE (:fid IS NULL OR c.firmId = :fid) AND c.createdAt >= :s AND c.createdAt < :e",
                firmId, start, end, Map.of());
        long activeCustomers = em.createQuery(
                        "SELECT COUNT(DISTINCT i.customer.id) FROM Invoice i WHERE i.customer IS NOT NULL AND (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est) AND i.createdAt >= :s AND i.createdAt < :e", Long.class)
                .setParameter("fid", firmId)
                .setParameter("draft", InvoiceStatus.DRAFT)
                .setParameter("cancel", InvoiceStatus.CANCELLED)
                .setParameter("est", InvoiceStatus.ESTIMATE)
                .setParameter("s", start)
                .setParameter("e", end)
                .getSingleResult();
        long totalSuppliers = em.createQuery("SELECT COUNT(p) FROM Party p WHERE (:fid IS NULL OR p.firmId = :fid)", Long.class)
                .setParameter("fid", firmId).getSingleResult();
        long newSuppliers = countQuery(
                "SELECT COUNT(p) FROM Party p WHERE (:fid IS NULL OR p.firmId = :fid) AND p.createdAt >= :s AND p.createdAt < :e",
                firmId, start, end, Map.of());
        m.put("totalCustomers", totalCustomers);
        m.put("newCustomers", newCustomers);
        m.put("activeCustomers", activeCustomers);
        m.put("totalSuppliers", totalSuppliers);
        m.put("newSuppliers", newSuppliers);
        return m;
    }

    private Map<String, Object> buildCrmEmployeeMetrics(Long firmId, LocalDateTime start, LocalDateTime end, LocalDateTime trackingStart) {
        Map<String, Object> m = new LinkedHashMap<>();
        long crmActivities = countQuery(
                "SELECT COUNT(a) FROM CustomerCollectionActivity a WHERE (:fid IS NULL OR a.firmId = :fid) AND a.createdAt >= :s AND a.createdAt < :e",
                firmId, start, end, Map.of());
        long reminders = countQuery(
                "SELECT COUNT(r) FROM Reminder r WHERE (:fid IS NULL OR r.firmId = :fid) AND r.createdAt >= :s AND r.createdAt < :e",
                firmId, start, end, Map.of());
        long activeEmployees = em.createQuery(
                        "SELECT COUNT(e) FROM Employee e WHERE (:fid IS NULL OR e.firmId = :fid) AND (e.isActive IS NULL OR e.isActive = true)", Long.class)
                .setParameter("fid", firmId).getSingleResult();

        List<Map<String, Object>> empStats = new ArrayList<>();
        if (end.isAfter(trackingStart)) {
            LocalDateTime tStart = start.isAfter(trackingStart) ? start : trackingStart;
            Map<Long, String> empNames = new HashMap<>();
            for (Employee e : employeeRepository.findAll()) {
                empNames.put(e.getId(), e.getName());
            }
            for (Object[] r : uowEventRepository.countByEmployee(firmId, tStart, end)) {
                Long eid = ((Number) r[0]).longValue();
                empStats.add(Map.of(
                        "employeeId", eid,
                        "employeeName", empNames.getOrDefault(eid, "Employee #" + eid),
                        "uowCount", ((Number) r[1]).longValue()));
            }
        }

        m.put("crmActivities", crmActivities);
        m.put("reminders", reminders);
        m.put("activeEmployees", activeEmployees);
        m.put("employeeBreakdown", empStats);
        return m;
    }

    private List<Map<String, Object>> buildFirmBreakdown(LocalDateTime start, LocalDateTime end, LocalDateTime trackingStart) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (FirmDetails f : firmDetailsRepository.findAll()) {
            UowBreakdown u = computeUowTotal(f.getId(), start, end, trackingStart);
            BigDecimal rev = sumQuery(
                    "SELECT COALESCE(SUM(i.totalAmount), 0) FROM Invoice i WHERE (:fid IS NULL OR i.firmId = :fid) AND i.status NOT IN (:draft, :cancel, :est) AND i.createdAt >= :s AND i.createdAt < :e",
                    f.getId(), start, end, Map.of("draft", InvoiceStatus.DRAFT, "cancel", InvoiceStatus.CANCELLED, "est", InvoiceStatus.ESTIMATE));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("firmId", f.getId());
            row.put("firmName", f.getFirmName());
            row.put("uowCount", u.total());
            row.put("revenue", rev);
            list.add(row);
        }
        return list;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getStorageDiagnostics() {
        Map<String, Object> res = new LinkedHashMap<>();
        File dataDir = DataDirectoryResolver.resolveDataDirectory();
        File backupsDir = DataDirectoryResolver.resolveBackupsDirectory();

        long dbBytes = 0L;
        if (dataDir != null && dataDir.exists()) {
            File mvDb = new File(dataDir, "database.mv.db");
            if (mvDb.exists()) dbBytes = mvDb.length();
        }
        long backupTotalBytes = 0L;
        int backupFileCount = 0;
        if (backupsDir != null && backupsDir.exists()) {
            File[] files = backupsDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile()) {
                        backupFileCount++;
                        backupTotalBytes += f.length();
                    }
                }
            }
        }

        Map<String, Long> recordCounts = new LinkedHashMap<>();
        recordCounts.put("firms", em.createQuery("SELECT COUNT(f) FROM FirmDetails f", Long.class).getSingleResult());
        recordCounts.put("invoices", em.createQuery("SELECT COUNT(i) FROM Invoice i", Long.class).getSingleResult());
        recordCounts.put("customers", em.createQuery("SELECT COUNT(c) FROM Customer c", Long.class).getSingleResult());
        recordCounts.put("products", em.createQuery("SELECT COUNT(p) FROM Product p", Long.class).getSingleResult());
        recordCounts.put("purchaseOrders", em.createQuery("SELECT COUNT(po) FROM PurchaseOrder po", Long.class).getSingleResult());
        recordCounts.put("invoicePayments", em.createQuery("SELECT COUNT(ip) FROM InvoicePayment ip", Long.class).getSingleResult());
        recordCounts.put("partyPayments", em.createQuery("SELECT COUNT(pp) FROM PartyPayment pp", Long.class).getSingleResult());
        recordCounts.put("stockMovements", em.createQuery("SELECT COUNT(sm) FROM StockMovement sm", Long.class).getSingleResult());
        recordCounts.put("uowEvents", uowEventRepository.count());

        res.put("dataDir", dataDir != null ? dataDir.getAbsolutePath() : "");
        res.put("backupsDir", backupsDir != null ? backupsDir.getAbsolutePath() : "");
        res.put("databaseSizeBytes", dbBytes);
        res.put("databaseSizeMb", BigDecimal.valueOf(dbBytes / (1024.0 * 1024.0)).setScale(2, RoundingMode.HALF_UP));
        res.put("backupFileCount", backupFileCount);
        res.put("backupTotalSizeMb", BigDecimal.valueOf(backupTotalBytes / (1024.0 * 1024.0)).setScale(2, RoundingMode.HALF_UP));
        res.put("diskFreeGb", dataDir != null ? BigDecimal.valueOf(dataDir.getUsableSpace() / (1024.0 * 1024.0 * 1024.0)).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        res.put("recordCounts", recordCounts);
        res.put("generatedAt", LocalDateTime.now(uowTrackingService.getClock()).toString());
        return res;
    }

    private long countQuery(String jpql, Long firmId, LocalDateTime start, LocalDateTime end, Map<String, Object> extraParams) {
        var q = em.createQuery(jpql, Long.class)
                .setParameter("fid", firmId)
                .setParameter("s", start)
                .setParameter("e", end);
        for (Map.Entry<String, Object> e : extraParams.entrySet()) {
            q.setParameter(e.getKey(), e.getValue());
        }
        Long val = q.getSingleResult();
        return val != null ? val : 0L;
    }

    private BigDecimal sumQuery(String jpql, Long firmId, LocalDateTime start, LocalDateTime end, Map<String, Object> extraParams) {
        var q = em.createQuery(jpql, BigDecimal.class)
                .setParameter("fid", firmId)
                .setParameter("s", start)
                .setParameter("e", end);
        for (Map.Entry<String, Object> e : extraParams.entrySet()) {
            q.setParameter(e.getKey(), e.getValue());
        }
        BigDecimal val = q.getSingleResult();
        return val != null ? val : BigDecimal.ZERO;
    }
}
