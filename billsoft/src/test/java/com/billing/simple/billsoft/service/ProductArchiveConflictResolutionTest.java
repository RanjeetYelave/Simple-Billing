package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.repositories.PurchaseOrderRepository;
import com.billing.simple.billsoft.repo.ProductRepository;
import com.billing.simple.billsoft.security.TenantContext;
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

@SpringBootTest
@ActiveProfiles("test")
@Transactional
public class ProductArchiveConflictResolutionTest {

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private PurchaseOrderRepository purchaseOrderRepository;

    @Autowired
    private com.billing.simple.billsoft.repositories.PartyRepository partyRepository;

    private final Long firmId = 9001L;
    private Party party;

    @BeforeEach
    void setUp() {
        TenantContext.setCurrentFirmId(firmId);
        party = new Party();
        party.setFirmId(firmId);
        party.setName("Test Supplier");
        party = partyRepository.save(party);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Product createProduct(String name, String sku) {
        Product p = new Product();
        p.setFirmId(firmId);
        p.setName(name);
        p.setSku(sku);
        p.setPrice(BigDecimal.valueOf(100));
        p.setStockQuantity(BigDecimal.TEN);
        p.setIsArchived(false);
        return productRepository.save(p);
    }

    private PurchaseOrder createPo(String orderNo, PurchaseOrderStatus status, Product p, int qty) {
        PurchaseOrder po = new PurchaseOrder();
        po.setFirmId(firmId);
        po.setParty(party);
        po.setPoNumber(orderNo);
        po.setStatus(status);
        po.setPoDate(LocalDate.now());
        PurchaseOrderItem item = new PurchaseOrderItem();
        item.setPurchaseOrder(po);
        item.setProductId(p.getId());
        item.setProductName(p.getName());
        item.setQuantity(BigDecimal.valueOf(qty));
        item.setUnitPrice(BigDecimal.valueOf(50));
        item.setGstAmount(BigDecimal.ZERO);
        item.setTotalAmount(BigDecimal.valueOf(qty * 50L));
        po.getItems().add(item);
        po.setSubtotalWithoutTax(BigDecimal.valueOf(qty * 50L));
        po.setTotalGstAmount(BigDecimal.ZERO);
        po.setTotalAmount(BigDecimal.valueOf(qty * 50L));
        return purchaseOrderRepository.save(po);
    }

    @Test
    void testDraftPoConflictDetectionResolutionIdempotencyAndTotals() {
        Product p = createProduct("APVC Ball Valve 15mm", "SKU-VALVE-15");
        Product clean = createProduct("Clean Pipe", "SKU-PIPE-1");
        PurchaseOrder draft1 = createPo("PO-DRAFT-1", PurchaseOrderStatus.DRAFT, p, 4);
        PurchaseOrder draft2 = createPo("PO-DRAFT-2", PurchaseOrderStatus.DRAFT, p, 2);

        Map<String, Object> inspection = productService.inspectArchiveConflicts(
                List.of(p.getId(), clean.getId()), firmId);
        assertEquals(1, inspection.get("archivableCount"));
        assertEquals(2, inspection.get("totalEligibleConflicts"));
        assertEquals(0, inspection.get("totalBlockingConflicts"));

        // Resolve both draft POs
        Map<String, Object> resolved = productService.resolveArchiveConflicts(List.of(
                Map.of("productId", p.getId(), "poId", draft1.getId(), "action", "REMOVE_FROM_PO"),
                Map.of("productId", p.getId(), "poId", draft2.getId(), "action", "REMOVE_FROM_PO")
        ), firmId);
        assertEquals(2, ((List<?>) resolved.get("resolved")).size());
        assertTrue(((List<?>) resolved.get("failed")).isEmpty());

        // PO totals recalculated to 0
        PurchaseOrder reloaded1 = purchaseOrderRepository.findById(draft1.getId()).orElseThrow();
        assertEquals(0, BigDecimal.ZERO.compareTo(reloaded1.getTotalAmount()));

        // Idempotent repeat
        Map<String, Object> repeat = productService.resolveArchiveConflicts(List.of(
                Map.of("productId", p.getId(), "poId", draft1.getId(), "action", "REMOVE_FROM_PO")
        ), firmId);
        assertTrue(((List<?>) repeat.get("failed")).isEmpty());

        // Now archive succeeds
        Product archived = productService.archive(p.getId(), "Resolved draft POs");
        assertTrue(Boolean.TRUE.equals(archived.getIsArchived()));
    }

    @Test
    void testIssuedAndReceivedPoClassificationAndConcurrentModification() {
        Product p = createProduct("Brass Elbow", "SKU-ELBOW-1");
        PurchaseOrder issued = createPo("PO-ISSUED-1", PurchaseOrderStatus.ISSUED, p, 3);
        createPo("PO-RECV-1", PurchaseOrderStatus.RECEIVED, p, 5);

        Map<String, Object> inspection = productService.inspectArchiveConflicts(List.of(p.getId()), firmId);
        assertEquals(0, inspection.get("archivableCount"));
        assertEquals(1, inspection.get("totalBlockingConflicts"));
        assertEquals(1, inspection.get("totalHistoricalReferences"));

        // Attempting to resolve an ISSUED PO (simulating concurrent status change) fails safely
        Map<String, Object> res = productService.resolveArchiveConflicts(List.of(
                Map.of("productId", p.getId(), "poId", issued.getId(), "action", "REMOVE_FROM_PO")
        ), firmId);
        assertEquals(1, ((List<?>) res.get("failed")).size());
        assertTrue(((List<?>) res.get("resolved")).isEmpty());
    }
}
