package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.dtos.ProductBulkUpdateItemDto;
import com.billing.simple.billsoft.dtos.ProductBulkUpdateResponseDto;
import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.repo.*;
import com.billing.simple.billsoft.repositories.PartyRepository;
import com.billing.simple.billsoft.repositories.PurchaseOrderItemRepository;
import com.billing.simple.billsoft.repositories.PurchaseOrderRepository;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ProductBulkDeleteIntegrationTest {

    @Autowired private ProductService productService;
    @Autowired private ProductRepository productRepo;
    @Autowired private FirmDetailsRepository firmRepo;
    @Autowired private CustomerRepository customerRepo;
    @Autowired private InvoiceRepository invoiceRepo;
    @Autowired private InvoiceItemRepository invoiceItemRepo;
    @Autowired private StockMovementRepository stockMovementRepo;
    @Autowired private PurchaseOrderRepository purchaseOrderRepo;
    @Autowired private PurchaseOrderItemRepository purchaseOrderItemRepo;
    @Autowired private PartyRepository partyRepo;

    private FirmDetails firm1;
    private FirmDetails firm2;

    @BeforeEach
    void setUp() {
        FirmDetails f1 = new FirmDetails();
        f1.setFirmName("Bulk Delete Firm 1");
        f1.setState("Maharashtra");
        firm1 = firmRepo.save(f1);

        FirmDetails f2 = new FirmDetails();
        f2.setFirmName("Bulk Delete Firm 2");
        f2.setState("Maharashtra");
        firm2 = firmRepo.save(f2);

        TenantContext.setCurrentFirmId(firm1.getId());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Product createProduct(Long firmId, String name, BigDecimal price) {
        return productRepo.save(Product.builder()
                .firmId(firmId)
                .name(name)
                .price(price)
                .inInventory(true)
                .stockQuantity(BigDecimal.ZERO)
                .isArchived(false)
                .build());
    }

    @Test
    void safeSingleAndMultipleDeletionsWithMixedEdits() {
        Product pEdit = createProduct(firm1.getId(), "Editable Item", new BigDecimal("100.00"));
        Product pDel1 = createProduct(firm1.getId(), "Deletable Item 1", new BigDecimal("50.00"));
        Product pDel2 = createProduct(firm1.getId(), "Deletable Item 2", new BigDecimal("75.00"));

        Map<String, Object> preview = productService.previewBulkDeletion(
                List.of(pDel1.getId(), pDel2.getId()), firm1.getId());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> deletable = (List<Map<String, Object>>) preview.get("deletable");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocked = (List<Map<String, Object>>) preview.get("blocked");
        assertEquals(2, deletable.size());
        assertTrue(blocked.isEmpty());

        ProductBulkUpdateItemDto upd = ProductBulkUpdateItemDto.builder()
                .productId(pEdit.getId())
                .price(new BigDecimal("125.00"))
                .build();

        ProductBulkUpdateResponseDto res = productService.applyBulkOperations(
                List.of(upd),
                List.of(pDel1.getId(), pDel2.getId(), pDel2.getId()), // includes duplicate id
                List.of(),
                firm1.getId());

        assertEquals(1, res.getUpdatedCount());
        assertEquals(2, res.getDeletedCount());
        assertEquals(0, res.getArchivedCount());
        assertEquals(0, new BigDecimal("125.00").compareTo(productRepo.findById(pEdit.getId()).orElseThrow().getPrice()));
        assertTrue(productRepo.findById(pDel1.getId()).isEmpty());
        assertTrue(productRepo.findById(pDel2.getId()).isEmpty());

        // Repeated deletion request should remain idempotent and not fail
        ProductBulkUpdateResponseDto repeat = productService.applyBulkOperations(
                List.of(), List.of(pDel1.getId()), List.of(), firm1.getId());
        assertEquals(0, repeat.getDeletedCount());
    }

    @Test
    void blocksDeletionWhenInvoiceStockMovementOrPurchaseExistsAndSupportsArchiveFallback() {
        Product pInvoice = createProduct(firm1.getId(), "Invoiced Item", new BigDecimal("200.00"));
        Product pStock = createProduct(firm1.getId(), "Stocked Item", new BigDecimal("150.00"));
        Product pPo = createProduct(firm1.getId(), "PO Item", new BigDecimal("300.00"));
        Product pSafe = createProduct(firm1.getId(), "Safe Item", new BigDecimal("90.00"));

        Customer cust = customerRepo.save(Customer.builder().firmId(firm1.getId()).name("Test Customer").build());
        Invoice inv = invoiceRepo.save(Invoice.builder()
                .firmId(firm1.getId())
                .invoiceNumber("INV-BD-1")
                .customer(cust)
                .totalAmount(new BigDecimal("200.00"))
                .build());
        invoiceItemRepo.save(InvoiceItem.builder()
                .invoice(inv)
                .product(pInvoice)
                .productName(pInvoice.getName())
                .qty(1)
                .pricePerUnit(new BigDecimal("200.00"))
                .lineTotal(new BigDecimal("200.00"))
                .build());

        stockMovementRepo.save(StockMovement.builder()
                .firmId(firm1.getId())
                .productId(pStock.getId())
                .productName(pStock.getName())
                .movementType("MANUAL_ADJUSTMENT")
                .quantityChange(new BigDecimal("5"))
                .previousStock(BigDecimal.ZERO)
                .newStock(new BigDecimal("5"))
                .createdAt(LocalDateTime.now())
                .build());

        Party supplier = partyRepo.save(Party.builder().firmId(firm1.getId()).name("Test Supplier").build());
        PurchaseOrder po = purchaseOrderRepo.save(PurchaseOrder.builder()
                .firmId(firm1.getId())
                .poNumber("PO-BD-1")
                .party(supplier)
                .partyName(supplier.getName())
                .build());
        purchaseOrderItemRepo.save(PurchaseOrderItem.builder()
                .purchaseOrder(po)
                .productId(pPo.getId())
                .productName(pPo.getName())
                .quantity(new BigDecimal("10"))
                .unitPrice(new BigDecimal("300.00"))
                .build());

        Map<String, Object> preview = productService.previewBulkDeletion(
                List.of(pInvoice.getId(), pStock.getId(), pPo.getId(), pSafe.getId()), firm1.getId());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> deletable = (List<Map<String, Object>>) preview.get("deletable");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocked = (List<Map<String, Object>>) preview.get("blocked");

        assertEquals(1, deletable.size());
        assertEquals(pSafe.getId(), deletable.get(0).get("productId"));
        assertEquals(3, blocked.size());

        // Attempting physical delete on blocked product must reject
        assertThrows(IllegalStateException.class, () ->
                productService.applyBulkOperations(List.of(), List.of(pInvoice.getId()), List.of(), firm1.getId()));

        // Mixed: safe delete + explicit archive fallback for pInvoice & pStock
        ProductBulkUpdateResponseDto mixed = productService.applyBulkOperations(
                List.of(),
                List.of(pSafe.getId()),
                List.of(pInvoice.getId(), pStock.getId()),
                firm1.getId());

        assertEquals(1, mixed.getDeletedCount());
        assertEquals(2, mixed.getArchivedCount());
        assertTrue(productRepo.findById(pSafe.getId()).isEmpty());
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pInvoice.getId()).orElseThrow().getIsArchived()));
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pStock.getId()).orElseThrow().getIsArchived()));
        assertFalse(Boolean.TRUE.equals(productRepo.findById(pPo.getId()).orElseThrow().getIsArchived()));
    }

    @Test
    void enforcesCrossFirmIsolation() {
        Product otherFirmProduct = createProduct(firm2.getId(), "Other Firm Product", new BigDecimal("50.00"));
        assertThrows(TenantSecurityException.class, () ->
                productService.previewBulkDeletion(List.of(otherFirmProduct.getId()), firm2.getId()));
    }
}
