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
    @Autowired private InvoiceService invoiceService;
    @Autowired private PurchaseOrderService purchaseOrderService;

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
        List<Map<String, Object>> archivable = (List<Map<String, Object>>) preview.get("archivable");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocked = (List<Map<String, Object>>) preview.get("blocked");
        assertEquals(2, archivable.size());
        assertTrue(blocked.isEmpty());

        ProductBulkUpdateItemDto upd = ProductBulkUpdateItemDto.builder()
                .productId(pEdit.getId())
                .price(new BigDecimal("125.00"))
                .build();

        ProductBulkUpdateResponseDto res = productService.applyBulkOperations(
                List.of(upd),
                List.of(pDel1.getId(), pDel2.getId(), pDel2.getId()), // includes duplicate id; must archive, not physically delete
                List.of(),
                firm1.getId());

        assertEquals(1, res.getUpdatedCount());
        assertEquals(0, res.getDeletedCount());
        assertEquals(2, res.getArchivedCount());
        assertEquals(0, new BigDecimal("125.00").compareTo(productRepo.findById(pEdit.getId()).orElseThrow().getPrice()));
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pDel1.getId()).orElseThrow().getIsArchived()));
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pDel2.getId()).orElseThrow().getIsArchived()));

        // Repeated archive request should remain idempotent and not fail
        ProductBulkUpdateResponseDto repeat = productService.applyBulkOperations(
                List.of(), List.of(pDel1.getId()), List.of(), firm1.getId());
        assertEquals(0, repeat.getDeletedCount());
        assertEquals(0, repeat.getArchivedCount());
    }

    @Test
    void blocksArchivingWhenOpenPurchaseOrderExistsAndAllowsHistoricalRecords() {
        Product pInvoice = createProduct(firm1.getId(), "Invoiced Item", new BigDecimal("200.00"));
        Product pStock = createProduct(firm1.getId(), "Stocked Item", new BigDecimal("150.00"));
        Product pOpenPo = createProduct(firm1.getId(), "Open PO Item", new BigDecimal("300.00"));
        Product pReceivedPo = createProduct(firm1.getId(), "Received PO Item", new BigDecimal("90.00"));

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
        PurchaseOrder openPo = purchaseOrderRepo.save(PurchaseOrder.builder()
                .firmId(firm1.getId())
                .poNumber("PO-BD-OPEN")
                .status(PurchaseOrderStatus.ISSUED)
                .party(supplier)
                .partyName(supplier.getName())
                .build());
        purchaseOrderItemRepo.save(PurchaseOrderItem.builder()
                .purchaseOrder(openPo)
                .productId(pOpenPo.getId())
                .productName(pOpenPo.getName())
                .quantity(new BigDecimal("10"))
                .unitPrice(new BigDecimal("300.00"))
                .build());

        PurchaseOrder receivedPo = purchaseOrderRepo.save(PurchaseOrder.builder()
                .firmId(firm1.getId())
                .poNumber("PO-BD-RCVD")
                .status(PurchaseOrderStatus.RECEIVED)
                .party(supplier)
                .partyName(supplier.getName())
                .build());
        purchaseOrderItemRepo.save(PurchaseOrderItem.builder()
                .purchaseOrder(receivedPo)
                .productId(pReceivedPo.getId())
                .productName(pReceivedPo.getName())
                .quantity(new BigDecimal("5"))
                .unitPrice(new BigDecimal("90.00"))
                .build());

        Map<String, Object> preview = productService.previewBulkDeletion(
                List.of(pInvoice.getId(), pStock.getId(), pOpenPo.getId(), pReceivedPo.getId()), firm1.getId());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> archivable = (List<Map<String, Object>>) preview.get("archivable");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocked = (List<Map<String, Object>>) preview.get("blocked");

        assertEquals(3, archivable.size());
        assertEquals(1, blocked.size());
        assertEquals(pOpenPo.getId(), blocked.get(0).get("productId"));

        // Attempting to archive product with an open PO must reject
        assertThrows(IllegalStateException.class, () ->
                productService.applyBulkOperations(List.of(), List.of(), List.of(pOpenPo.getId()), firm1.getId()));
        assertThrows(IllegalStateException.class, () ->
                productService.archive(pOpenPo.getId(), "Should block"));

        // Archiving products with only historical completed records succeeds
        ProductBulkUpdateResponseDto archived = productService.applyBulkOperations(
                List.of(),
                List.of(),
                List.of(pInvoice.getId(), pStock.getId(), pReceivedPo.getId()),
                firm1.getId());

        assertEquals(0, archived.getDeletedCount());
        assertEquals(3, archived.getArchivedCount());
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pInvoice.getId()).orElseThrow().getIsArchived()));
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pStock.getId()).orElseThrow().getIsArchived()));
        assertTrue(Boolean.TRUE.equals(productRepo.findById(pReceivedPo.getId()).orElseThrow().getIsArchived()));
        assertFalse(Boolean.TRUE.equals(productRepo.findById(pOpenPo.getId()).orElseThrow().getIsArchived()));

        // Stock adjustment on an archived product must be rejected
        assertThrows(IllegalStateException.class, () ->
                productService.adjustStock(pStock.getId(), new BigDecimal("2"), "ADD", "Should reject"));
    }

    @Test
    void enforcesCrossFirmIsolation() {
        Product otherFirmProduct = createProduct(firm2.getId(), "Other Firm Product", new BigDecimal("50.00"));
        assertThrows(TenantSecurityException.class, () ->
                productService.previewBulkDeletion(List.of(otherFirmProduct.getId()), firm2.getId()));
    }

    @Test
    void rejectsArchivedProductInNewInvoiceAndPurchaseOrder() {
        Product archivedProd = createProduct(firm1.getId(), "Archived Operational Item", new BigDecimal("120.00"));
        productService.archive(archivedProd.getId(), "Discontinued");

        Customer cust = customerRepo.save(Customer.builder().firmId(firm1.getId()).name("Buyer Co").build());
        com.billing.simple.billsoft.dtos.InvoiceRequest invReq = new com.billing.simple.billsoft.dtos.InvoiceRequest();
        invReq.setFirmId(firm1.getId());
        invReq.setCustomerId(cust.getId());
        invReq.setStatus(InvoiceStatus.FINAL);
        com.billing.simple.billsoft.dtos.InvoiceRequestItem invItem = new com.billing.simple.billsoft.dtos.InvoiceRequestItem();
        invItem.setProductId(archivedProd.getId());
        invItem.setProductName(archivedProd.getName());
        invItem.setQty(1);
        invItem.setPricePerUnit(new BigDecimal("120.00"));
        invReq.setItems(List.of(invItem));

        assertThrows(IllegalStateException.class, () -> invoiceService.createInvoice(invReq));

        Party supplier = partyRepo.save(Party.builder().firmId(firm1.getId()).name("Supplier Co").build());
        PurchaseOrder newPo = PurchaseOrder.builder()
                .firmId(firm1.getId())
                .party(supplier)
                .partyName(supplier.getName())
                .status(PurchaseOrderStatus.DRAFT)
                .items(List.of(PurchaseOrderItem.builder()
                        .productId(archivedProd.getId())
                        .productName(archivedProd.getName())
                        .quantity(new BigDecimal("5"))
                        .unitPrice(new BigDecimal("80.00"))
                        .build()))
                .build();

        assertThrows(IllegalStateException.class, () -> purchaseOrderService.createPurchaseOrder(newPo));
    }
}
