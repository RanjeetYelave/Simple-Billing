package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.dtos.InvoiceRequest;
import com.billing.simple.billsoft.dtos.InvoiceRequestItem;
import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.repo.*;
import com.billing.simple.billsoft.security.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
public class BusinessStatisticsAndUowIntegrationTest {

    @Autowired private UowTrackingService uowTrackingService;
    @Autowired private BusinessStatisticsService statisticsService;
    @Autowired private InvoiceService invoiceService;
    @Autowired private ProductService productService;

    @Autowired private UowEventRepository uowEventRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private InvoicePaymentRepository invoicePaymentRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private StockMovementRepository stockMovementRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private FirmDetailsRepository firmDetailsRepository;
    @Autowired private AppConfigRepository appConfigRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private FirmDetails firm1;
    private FirmDetails firm2;

    @BeforeEach
    void setUp() {
        uowTrackingService.setClock(Clock.systemDefaultZone());
        uowEventRepository.deleteAll();
        appConfigRepository.deleteById(UowTrackingService.TRACKING_START_CONFIG_KEY);
        uowTrackingService.clearCachedTrackingStartForTest();
        statisticsService.invalidateCache(null);

        FirmDetails f1 = new FirmDetails();
        f1.setFirmName("Stats Firm 1 " + System.nanoTime());
        firm1 = firmDetailsRepository.save(f1);

        FirmDetails f2 = new FirmDetails();
        f2.setFirmName("Stats Firm 2 " + System.nanoTime());
        firm2 = firmDetailsRepository.save(f2);
        TenantContext.setCurrentFirmId(firm1.getId());
        TenantContext.setCurrentEmployeeId(42L);
    }

    @AfterEach
    void tearDown() {
        uowTrackingService.setClock(Clock.systemDefaultZone());
        TenantContext.clear();
    }

    @Test
    void testCompositeInvoiceCreatesSingleUowAndDraftCreatesZero() {
        // Initialize tracking start before creating fixtures so fixtures aren't reconstructed as historical UoW
        uowTrackingService.getOrInitTrackingStartDate();

        Product prodEntity = Product.builder()
                .name("Widget A").price(new BigDecimal("100.00"))
                .costPrice(new BigDecimal("60.00"))
                .stockQuantity(new BigDecimal("50"))
                .firmId(firm1.getId()).build();
        Product prod = productRepository.save(prodEntity);
        Customer cust = new Customer();
        cust.setName("Acme Buyer");
        cust.setFirmId(firm1.getId());
        cust = customerRepository.save(cust);

        // Draft invoice -> 0 UoW
        InvoiceRequest draftReq = new InvoiceRequest();
        draftReq.setFirmId(firm1.getId());
        draftReq.setCustomerId(cust.getId());
        draftReq.setStatus(InvoiceStatus.DRAFT);
        InvoiceRequestItem draftItem = new InvoiceRequestItem();
        draftItem.setProductId(prod.getId());
        draftItem.setQty(1);
        draftItem.setPricePerUnit(new BigDecimal("100.00"));
        draftReq.setItems(List.of(draftItem));
        invoiceService.createInvoice(draftReq);
        assertEquals(0L, uowEventRepository.countAllForFirm(firm1.getId()));

        // Finalized invoice (composite: invoice + stock deduction) -> exactly 1 UoW
        InvoiceRequest finReq = new InvoiceRequest();
        finReq.setFirmId(firm1.getId());
        finReq.setCustomerId(cust.getId());
        finReq.setStatus(InvoiceStatus.UNPAID);
        finReq.setIdempotencyKey("inv-uow-1");
        InvoiceRequestItem finItem = new InvoiceRequestItem();
        finItem.setProductId(prod.getId());
        finItem.setQty(2);
        finItem.setPricePerUnit(new BigDecimal("100.00"));
        finReq.setItems(List.of(finItem));
        Invoice savedInv = invoiceService.createInvoice(finReq);

        assertEquals(1L, uowEventRepository.countAllForFirm(firm1.getId()));
        UowEvent ev = uowEventRepository.findAll().get(0);
        assertEquals("INVOICE_FINALIZE", ev.getOperationType());
        assertEquals(42L, ev.getEmployeeId());
        assertEquals(firm1.getId(), ev.getFirmId());

        // Duplicate idempotent retry -> still 1 UoW
        invoiceService.createInvoice(finReq);
        assertEquals(1L, uowEventRepository.countAllForFirm(firm1.getId()));

        // Standalone payment -> +1 UoW (total 2)
        invoiceService.recordPayment(savedInv.getId(), new BigDecimal("50.00"), LocalDate.now(), "Cash", "R1", null);
        assertEquals(2L, uowEventRepository.countAllForFirm(firm1.getId()));

        // Manual stock adjustment -> +1 UoW (total 3)
        productService.adjustStock(prod.getId(), new BigDecimal("5"), "ADD", "Restock");
        assertEquals(3L, uowEventRepository.countAllForFirm(firm1.getId()));

        // Verify Run Rate & Cache Invalidation
        Map<String, Object> runRate = statisticsService.getUowRunRate(firm1.getId());
        assertEquals(3L, ((Number) runRate.get("today")).longValue());
        assertEquals(3L, ((Number) runRate.get("week")).longValue());
        assertEquals(3L, ((Number) runRate.get("month")).longValue());
    }

    @Test
    void testRolledBackTransactionRecordsZeroUow() {
        assertThrows(RuntimeException.class, () -> transactionTemplate.executeWithoutResult(status -> {
            uowTrackingService.recordCompletedOperation("EXPENSE_RECORD", firm1.getId(), 7L, "EXPENSE", "999", "rollback-key-1");
            throw new RuntimeException("Simulated failure");
        }));
        assertEquals(0L, uowEventRepository.countAllForFirm(firm1.getId()));
    }

    @Test
    void testHistoricalReconstructionAndFirmIsolationAndPeriods() {
        // Fix clock to 2026-06-15T12:00:00 local time
        ZoneId zone = ZoneId.systemDefault();
        Clock fixedClock = Clock.fixed(LocalDateTime.of(2026, 6, 15, 12, 0).atZone(zone).toInstant(), zone);
        uowTrackingService.setClock(fixedClock);

        // Tracking starts at 2026-06-15T12:00:00
        LocalDateTime trackingStart = uowTrackingService.getOrInitTrackingStartDate();
        assertEquals(LocalDateTime.of(2026, 6, 15, 12, 0), trackingStart);

        // Capture installation-wide baseline before adding our 4 test records
        Map<String, Object> baselineAll = statisticsService.getBusinessStatistics("MONTH", null, null, null, null);
        @SuppressWarnings("unchecked")
        long baselineAllTotal = ((Number) ((Map<String, Object>) baselineAll.get("uow")).get("total")).longValue();

        // Seed historical records BEFORE trackingStart (2026-06-10) in firm1 & firm2
        Invoice histInv1 = new Invoice();
        histInv1.setFirmId(firm1.getId());
        histInv1.setInvoiceNumber("HIST-001");
        histInv1.setStatus(InvoiceStatus.PAID);
        histInv1.setTotalAmount(new BigDecimal("1000.00"));
        histInv1.setTotalTax(new BigDecimal("180.00"));
        histInv1.setCreatedAt(LocalDateTime.of(2026, 6, 10, 10, 0));
        histInv1 = invoiceRepository.save(histInv1);
        jdbcTemplate.update("UPDATE invoices SET created_at = ? WHERE id = ?", LocalDateTime.of(2026, 6, 10, 10, 0), histInv1.getId());

        // Invoice-linked stock movement should NOT be double counted as historical UoW
        StockMovement smInv = stockMovementRepository.save(StockMovement.builder()
                .firmId(firm1.getId()).productId(1L).productName("P1")
                .movementType("SALE").quantityChange(new BigDecimal("-1"))
                .previousStock(new BigDecimal("10")).newStock(new BigDecimal("9"))
                .referenceType("INVOICE").referenceId("HIST-001")
                .createdAt(LocalDateTime.of(2026, 6, 10, 10, 0)).build());
        jdbcTemplate.update("UPDATE stock_movements SET created_at = ? WHERE id = ?", LocalDateTime.of(2026, 6, 10, 10, 0), smInv.getId());

        // Manual stock adjustment SHOULD be reconstructed as 1 UoW
        StockMovement smMan = stockMovementRepository.save(StockMovement.builder()
                .firmId(firm1.getId()).productId(1L).productName("P1")
                .movementType("MANUAL_ADJUSTMENT").quantityChange(new BigDecimal("5"))
                .previousStock(new BigDecimal("9")).newStock(new BigDecimal("14"))
                .referenceType("MANUAL").referenceId("ADJUSTMENT")
                .createdAt(LocalDateTime.of(2026, 6, 11, 10, 0)).build());
        jdbcTemplate.update("UPDATE stock_movements SET created_at = ? WHERE id = ?", LocalDateTime.of(2026, 6, 11, 10, 0), smMan.getId());

        // Firm 2 historical invoice (should NOT leak into Firm 1)
        Invoice histInv2 = new Invoice();
        histInv2.setFirmId(firm2.getId());
        histInv2.setInvoiceNumber("HIST-F2-001");
        histInv2.setStatus(InvoiceStatus.UNPAID);
        histInv2.setTotalAmount(new BigDecimal("500.00"));
        histInv2.setCreatedAt(LocalDateTime.of(2026, 6, 12, 10, 0));
        histInv2 = invoiceRepository.save(histInv2);
        jdbcTemplate.update("UPDATE invoices SET created_at = ? WHERE id = ?", LocalDateTime.of(2026, 6, 12, 10, 0), histInv2.getId());

        // Tracked UoW on 2026-06-15T12:00:00 in firm1
        uowTrackingService.recordCompletedOperation("CUSTOMER_CREATE", firm1.getId(), 42L, "CUSTOMER", "501", "hist-test-c1");

        // Firm 1 MONTH stats: 2 historical (1 invoice + 1 manual adj) + 1 tracked = 3 UoW
        Map<String, Object> f1Month = statisticsService.getBusinessStatistics("MONTH", firm1.getId(), null, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> f1Uow = (Map<String, Object>) f1Month.get("uow");
        assertEquals(3L, ((Number) f1Uow.get("total")).longValue());
        assertEquals(1L, ((Number) f1Uow.get("tracked")).longValue());
        assertEquals(2L, ((Number) f1Uow.get("reconstructed")).longValue());

        // Firm 1 TODAY stats: only 1 tracked UoW
        Map<String, Object> f1Today = statisticsService.getBusinessStatistics("TODAY", firm1.getId(), null, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> f1TodayUow = (Map<String, Object>) f1Today.get("uow");
        assertEquals(1L, ((Number) f1TodayUow.get("total")).longValue());

        // Installation-wide (firmId = null) MONTH stats: baseline + 3 (firm1) + 1 (firm2) = baseline + 4 UoW
        Map<String, Object> allMonth = statisticsService.getBusinessStatistics("MONTH", null, null, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> allUow = (Map<String, Object>) allMonth.get("uow");
        assertEquals(baselineAllTotal + 4L, ((Number) allUow.get("total")).longValue());

        // Storage diagnostics sanity check
        Map<String, Object> storage = statisticsService.getStorageDiagnostics();
        assertNotNull(storage.get("recordCounts"));
        assertNotNull(storage.get("databaseSizeMb"));
    }
}
