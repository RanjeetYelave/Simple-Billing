package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.repositories.PartyRepository;
import com.billing.simple.billsoft.repo.ProductRepository;
import com.billing.simple.billsoft.repositories.PurchaseOrderRepository;
import com.billing.simple.billsoft.service.impl.PurchaseOrderServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("Purchase Order Immutability and Duplication Workflow Test")
public class PurchaseOrderImmutabilityAndDuplicationTest {

    @Mock
    private PurchaseOrderRepository poRepository;

    @Mock
    private com.billing.simple.billsoft.repositories.PurchaseOrderItemRepository poItemRepository;

    @Mock
    private PartyRepository partyRepository;

    @Mock
    private com.billing.simple.billsoft.repositories.PartyPaymentRepository partyPaymentRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private ProductService productService;

    @Mock
    private PurchaseOrderPdfService pdfService;

    @Mock
    private DocumentSequenceService sequenceService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private PurchaseOrderServiceImpl poService;

    private Party testVendor;
    private Product testProduct;
    private PurchaseOrder draftPo;
    private PurchaseOrder issuedPo;
    private PurchaseOrder receivedPo;

    @BeforeEach
    void setUp() {
        testVendor = new Party();
        testVendor.setId(10L);
        testVendor.setName("Reliable Vendor Ltd");
        testVendor.setFirmId(1L);

        testProduct = Product.builder()
                .id(101L)
                .firmId(1L)
                .name("Brass Pipe 1/2 inch")
                .stockQuantity(new BigDecimal("50.000"))
                .build();

        // 1. DRAFT PO
        draftPo = new PurchaseOrder();
        draftPo.setId(1L);
        draftPo.setFirmId(1L);
        draftPo.setPoNumber("PO-2026-0001");
        draftPo.setStatus(PurchaseOrderStatus.DRAFT);
        draftPo.setParty(testVendor);
        List<PurchaseOrderItem> draftItems = new ArrayList<>();
        draftItems.add(PurchaseOrderItem.builder()
                .id(11L)
                .purchaseOrder(draftPo)
                .productId(101L)
                .productName("Brass Pipe 1/2 inch")
                .quantity(new BigDecimal("10.000"))
                .receivedQuantity(BigDecimal.ZERO)
                .unitPrice(new BigDecimal("150.00"))
                .build());
        draftPo.setItems(draftItems);

        // 2. ISSUED PO
        issuedPo = new PurchaseOrder();
        issuedPo.setId(2L);
        issuedPo.setFirmId(1L);
        issuedPo.setPoNumber("PO-2026-0002");
        issuedPo.setStatus(PurchaseOrderStatus.ISSUED);
        issuedPo.setParty(testVendor);
        List<PurchaseOrderItem> issuedItems = new ArrayList<>();
        issuedItems.add(PurchaseOrderItem.builder()
                .id(21L)
                .purchaseOrder(issuedPo)
                .productId(101L)
                .productName("Brass Pipe 1/2 inch")
                .quantity(new BigDecimal("20.000"))
                .receivedQuantity(BigDecimal.ZERO)
                .unitPrice(new BigDecimal("150.00"))
                .build());
        issuedPo.setItems(issuedItems);

        // 3. RECEIVED PO
        receivedPo = new PurchaseOrder();
        receivedPo.setId(3L);
        receivedPo.setFirmId(1L);
        receivedPo.setPoNumber("PO-2026-0003");
        receivedPo.setStatus(PurchaseOrderStatus.RECEIVED);
        receivedPo.setParty(testVendor);
        List<PurchaseOrderItem> receivedItems = new ArrayList<>();
        receivedItems.add(PurchaseOrderItem.builder()
                .id(31L)
                .purchaseOrder(receivedPo)
                .productId(101L)
                .productName("Brass Pipe 1/2 inch")
                .quantity(new BigDecimal("30.000"))
                .receivedQuantity(new BigDecimal("30.000"))
                .unitPrice(new BigDecimal("150.00"))
                .build());
        receivedPo.setItems(receivedItems);
    }

    @Test
    @DisplayName("Draft PO can be edited directly")
    void testDraftPoCanBeEdited() {
        when(poRepository.findByIdAndFirmId(1L, 1L)).thenReturn(Optional.of(draftPo));
        when(poRepository.save(any(PurchaseOrder.class))).thenAnswer(invocation -> invocation.getArgument(0));

        PurchaseOrder updateReq = new PurchaseOrder();
        updateReq.setFirmId(1L);
        updateReq.setNotes("Updated draft notes");
        List<PurchaseOrderItem> updatedItems = new ArrayList<>();
        updatedItems.add(PurchaseOrderItem.builder()
                .id(11L)
                .productId(101L)
                .productName("Brass Pipe 1/2 inch")
                .quantity(new BigDecimal("15.000"))
                .unitPrice(new BigDecimal("140.00"))
                .build());
        updateReq.setItems(updatedItems);
        when(productRepository.existsByIdAndFirmId(101L, 1L)).thenReturn(true);

        PurchaseOrder result = poService.updatePurchaseOrder(1L, updateReq);
        assertThat(result).isNotNull();
        assertThat(result.getNotes()).isEqualTo("Updated draft notes");
        assertThat(result.getItems().get(0).getQuantity()).isEqualByComparingTo("15.000");
    }

    @Test
    @DisplayName("Issued PO cannot be edited directly and throws IllegalStateException")
    void testIssuedPoCannotBeEditedDirectly() {
        when(poRepository.findByIdAndFirmId(2L, 1L)).thenReturn(Optional.of(issuedPo));

        PurchaseOrder updateReq = new PurchaseOrder();
        updateReq.setFirmId(1L);
        updateReq.setNotes("Attempted modification on issued PO");

        assertThatThrownBy(() -> poService.updatePurchaseOrder(2L, updateReq))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has already been issued (ISSUED) and cannot be modified");
    }

    @Test
    @DisplayName("Received PO cannot be edited directly and throws IllegalStateException")
    void testReceivedPoCannotBeEditedDirectly() {
        when(poRepository.findByIdAndFirmId(3L, 1L)).thenReturn(Optional.of(receivedPo));

        PurchaseOrder updateReq = new PurchaseOrder();
        updateReq.setFirmId(1L);

        assertThatThrownBy(() -> poService.updatePurchaseOrder(3L, updateReq))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has already been issued (RECEIVED) and cannot be modified");
    }

    @Test
    @DisplayName("Duplicate PO creates new DRAFT, preserves source PO reference, zeros received quantity and does not alter original")
    void testDuplicatePoWorkflow() {
        when(poRepository.findByIdAndFirmId(2L, 1L)).thenReturn(Optional.of(issuedPo));
        when(poRepository.save(any(PurchaseOrder.class))).thenAnswer(invocation -> {
            PurchaseOrder po = invocation.getArgument(0);
            po.setId(99L);
            return po;
        });

        PurchaseOrder duplicated = poService.duplicatePurchaseOrder(2L, 1L);

        assertThat(duplicated).isNotNull();
        assertThat(duplicated.getId()).isEqualTo(99L);
        assertThat(duplicated.getStatus()).isEqualTo(PurchaseOrderStatus.DRAFT);
        assertThat(duplicated.getDuplicatedFromPoNumber()).isEqualTo("PO-2026-0002");
        assertThat(duplicated.getParty().getId()).isEqualTo(testVendor.getId());
        assertThat(duplicated.getItems()).hasSize(1);
        assertThat(duplicated.getItems().get(0).getQuantity()).isEqualByComparingTo("20.000");
        assertThat(duplicated.getItems().get(0).getReceivedQuantity()).isEqualByComparingTo("0");

        // Verify original PO remains unchanged
        assertThat(issuedPo.getId()).isEqualTo(2L);
        assertThat(issuedPo.getStatus()).isEqualTo(PurchaseOrderStatus.ISSUED);
        verify(productService, never()).recordStockMovement(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Status change: Received PO cannot be changed back to Not Received (ISSUED/DRAFT)")
    void testReceivedPoCannotBeRevertedToIssuedOrDraft() {
        when(poRepository.findByIdAndFirmId(3L, 1L)).thenReturn(Optional.of(receivedPo));

        assertThatThrownBy(() -> poService.updateStatus(3L, 1L, PurchaseOrderStatus.ISSUED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be changed back to ISSUED");

        assertThatThrownBy(() -> poService.updateStatus(3L, 1L, PurchaseOrderStatus.DRAFT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be changed back to DRAFT");
    }

    @Test
    @DisplayName("Status change: Cancelling PO preserves historical received stock without reversing")
    void testCancellingPoPreservesHistoricalReceivedStock() {
        when(poRepository.findByIdAndFirmId(3L, 1L)).thenReturn(Optional.of(receivedPo));
        when(poRepository.save(any(PurchaseOrder.class))).thenAnswer(invocation -> invocation.getArgument(0));

        PurchaseOrder cancelled = poService.updateStatus(3L, 1L, PurchaseOrderStatus.CANCELLED);
        assertThat(cancelled.getStatus()).isEqualTo(PurchaseOrderStatus.CANCELLED);
        // Verify no reversal stock movement was recorded
        verify(productService, never()).recordStockMovement(any(), any(), eq("PURCHASE_CANCELLED"), any(), any(), any(), any());
    }
}
