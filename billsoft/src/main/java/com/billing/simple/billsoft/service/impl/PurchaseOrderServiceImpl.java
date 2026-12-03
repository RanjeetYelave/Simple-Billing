package com.billing.simple.billsoft.service.impl;

import com.billing.simple.billsoft.entities.Party;
import com.billing.simple.billsoft.entities.PartyPayment;
import com.billing.simple.billsoft.entities.PurchaseOrder;
import com.billing.simple.billsoft.entities.PurchaseOrderItem;
import com.billing.simple.billsoft.entities.PurchaseOrderStatus;
import com.billing.simple.billsoft.repositories.PartyPaymentRepository;
import com.billing.simple.billsoft.repositories.PartyRepository;
import com.billing.simple.billsoft.repositories.PurchaseOrderItemRepository;
import com.billing.simple.billsoft.repositories.PurchaseOrderRepository;
import com.billing.simple.billsoft.service.PurchaseOrderPdfService;
import com.billing.simple.billsoft.service.PurchaseOrderService;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.billing.simple.billsoft.repo.ProductRepository;
import com.billing.simple.billsoft.entities.Product;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@Transactional
public class PurchaseOrderServiceImpl implements PurchaseOrderService {

    private final PurchaseOrderRepository poRepository;
    private final PurchaseOrderItemRepository poItemRepository;
    private final PartyRepository partyRepository;
    private final PartyPaymentRepository partyPaymentRepository;
    private final PurchaseOrderPdfService pdfService;
    private final com.billing.simple.billsoft.service.ProductService productService;
    private final ProductRepository productRepository;
    private final com.billing.simple.billsoft.service.DocumentSequenceService sequenceService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.billing.simple.billsoft.service.NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.repositories.PurchaseOrderBatchRecordRepository batchRecordRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.service.PurchaseOrderSupplierTxService supplierTxService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.repositories.PurchaseOrderReceiptRepository receiptRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.service.UowTrackingService uowTrackingService;

    public PurchaseOrderServiceImpl(PurchaseOrderRepository poRepository,
            PurchaseOrderItemRepository poItemRepository,
            PartyRepository partyRepository,
            PartyPaymentRepository partyPaymentRepository,
            PurchaseOrderPdfService pdfService,
            com.billing.simple.billsoft.service.ProductService productService,
            ProductRepository productRepository,
            @org.springframework.beans.factory.annotation.Autowired(required = false) com.billing.simple.billsoft.service.DocumentSequenceService sequenceService) {
        this.poRepository = poRepository;
        this.poItemRepository = poItemRepository;
        this.partyRepository = partyRepository;
        this.partyPaymentRepository = partyPaymentRepository;
        this.pdfService = pdfService;
        this.productService = productService;
        this.productRepository = productRepository;
        this.sequenceService = sequenceService;
    }

    @Override
    public PurchaseOrder createPurchaseOrder(PurchaseOrder po) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null) {
            po.setFirmId(authoritativeFirmId);
        }
        if (po.getFirmId() == null) {
            throw new IllegalArgumentException("Firm ID is required");
        }
        if (po.getParty() == null || po.getParty().getId() == null) {
            throw new IllegalArgumentException("Party is required");
        }

        Party party = partyRepository.findByIdAndFirmId(po.getParty().getId(), po.getFirmId())
                .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                        "Party not found with id: " + po.getParty().getId()));

        po.setParty(party);
        // Save party snapshot
        po.setPartyName(party.getName());
        po.setPartyContactPerson(party.getContactPerson());
        po.setPartyPhone(party.getPhone());
        po.setPartyEmail(party.getEmail());
        po.setPartyGstin(party.getGstin());
        po.setPartyPan(party.getPan());
        po.setPartyAddress(party.getAddress());

        if (po.getPoNumber() == null || po.getPoNumber().trim().isEmpty()) {
            po.setPoNumber(generateNextPoNumber(po.getFirmId()));
        } else if (sequenceService != null) {
            sequenceService.syncSequenceIfApplicable(com.billing.simple.billsoft.service.DocumentType.PURCHASE_ORDER,
                    po.getFirmId(), po.getPoNumber(), po.getPoDate());
        }

        if (po.getItems() != null) {
            po.setItems(new ArrayList<>(po.getItems()));
            for (PurchaseOrderItem item : po.getItems()) {
                if (item.getProductId() != null) {
                    if (!productRepository.existsByIdAndFirmId(item.getProductId(), po.getFirmId())) {
                        throw new com.billing.simple.billsoft.security.TenantSecurityException(
                                "Referenced product does not belong to the current firm: " + item.getProductId());
                    }
                    productRepository.findByIdAndFirmId(item.getProductId(), po.getFirmId())
                            .ifPresent(p -> {
                                if (Boolean.TRUE.equals(p.getIsArchived())) {
                                    throw new IllegalStateException(
                                            "Cannot add archived product '" + p.getName() + "' to a purchase order. Restore it first.");
                                }
                            });
                }
                item.setPurchaseOrder(po);
            }
        }

        po.recalculateTotals();

        // Adjust payment status if fully paid or partial
        if (po.getPaidAmount() == null) {
            po.setPaidAmount(BigDecimal.ZERO);
        }
        if ("PAID".equalsIgnoreCase(po.getPaymentStatus())) {
            po.setPaidAmount(po.getTotalAmount());
        }

        PurchaseOrder savedPo = poRepository.save(po);

        // Remember preferred vendor for products upon successful PO creation
        if (savedPo.getItems() != null && savedPo.getParty() != null && savedPo.getParty().getId() != null) {
            for (PurchaseOrderItem item : savedPo.getItems()) {
                if (item.getProductId() != null) {
                    try {
                        productRepository.updatePreferredPartyId(item.getProductId(), savedPo.getParty().getId(),
                                savedPo.getFirmId());
                    } catch (Exception e) {
                        log.warn("Failed to update preferredPartyId for product {} to vendor {}: {}",
                                item.getProductId(), savedPo.getParty().getId(), e.getMessage());
                    }
                }
            }
        }

        // Sync with party payments if paid amount > 0
        syncPartyPayment(savedPo);

        // If created directly in RECEIVED status, adjust inventory stock
        if (savedPo.getStatus() == PurchaseOrderStatus.RECEIVED) {
            handleStockAdjustment(savedPo, null, PurchaseOrderStatus.RECEIVED);
        }

        publishPoUpdatedEvent(savedPo, null, savedPo.getStatus());
        return savedPo;
    }

    @Override
    public PurchaseOrder duplicatePurchaseOrder(Long id, Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long effectiveFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        PurchaseOrder sourcePo = (effectiveFirmId != null
                ? poRepository.findByIdAndFirmId(id, effectiveFirmId)
                : poRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Source Purchase Order not found with id: " + id));

        PurchaseOrder duplicate = new PurchaseOrder();
        duplicate.setFirmId(sourcePo.getFirmId());
        // Assign temporary draft number; formal PO number assigned when issued
        duplicate.setPoNumber(generateNextPoNumber(sourcePo.getFirmId()));
        duplicate.setPoDate(LocalDate.now());
        duplicate.setExpectedDeliveryDate(sourcePo.getExpectedDeliveryDate());
        duplicate.setParty(sourcePo.getParty());
        duplicate.setPartyName(sourcePo.getPartyName());
        duplicate.setPartyContactPerson(sourcePo.getPartyContactPerson());
        duplicate.setPartyPhone(sourcePo.getPartyPhone());
        duplicate.setPartyEmail(sourcePo.getPartyEmail());
        duplicate.setPartyGstin(sourcePo.getPartyGstin());
        duplicate.setPartyPan(sourcePo.getPartyPan());
        duplicate.setPartyAddress(sourcePo.getPartyAddress());
        duplicate.setStatus(PurchaseOrderStatus.DRAFT);
        duplicate.setPaymentStatus("YET_TO_PAY");
        duplicate.setPaidAmount(BigDecimal.ZERO);
        duplicate.setPaymentMethod(sourcePo.getPaymentMethod());
        duplicate.setPaymentTerms(sourcePo.getPaymentTerms());
        duplicate.setReferenceNumber(sourcePo.getReferenceNumber());
        duplicate.setShippingAddress(sourcePo.getShippingAddress());
        duplicate.setHidePricesOnPo(sourcePo.getHidePricesOnPo());
        duplicate.setNotes(sourcePo.getNotes());
        duplicate.setTermsAndConditions(sourcePo.getTermsAndConditions());
        duplicate.setDuplicatedFromPoNumber(sourcePo.getPoNumber());

        List<PurchaseOrderItem> duplicateItems = new ArrayList<>();
        if (sourcePo.getItems() != null) {
            for (PurchaseOrderItem srcItem : sourcePo.getItems()) {
                PurchaseOrderItem newItem = PurchaseOrderItem.builder()
                        .purchaseOrder(duplicate)
                        .productId(srcItem.getProductId())
                        .productName(srcItem.getProductName())
                        .description(srcItem.getDescription())
                        .hsnCode(srcItem.getHsnCode())
                        .quantity(srcItem.getQuantity() != null ? srcItem.getQuantity() : BigDecimal.ONE)
                        .receivedQuantity(BigDecimal.ZERO) // Zero received quantity for new draft
                        .unit(srcItem.getUnit())
                        .unitPrice(srcItem.getUnitPrice() != null ? srcItem.getUnitPrice() : BigDecimal.ZERO)
                        .discountValue(srcItem.getDiscountValue() != null ? srcItem.getDiscountValue() : BigDecimal.ZERO)
                        .gstPercent(srcItem.getGstPercent() != null ? srcItem.getGstPercent() : BigDecimal.ZERO)
                        .taxableAmount(srcItem.getTaxableAmount() != null ? srcItem.getTaxableAmount() : BigDecimal.ZERO)
                        .gstAmount(srcItem.getGstAmount() != null ? srcItem.getGstAmount() : BigDecimal.ZERO)
                        .totalAmount(srcItem.getTotalAmount() != null ? srcItem.getTotalAmount() : BigDecimal.ZERO)
                        .build();
                duplicateItems.add(newItem);
            }
        }
        duplicate.setItems(duplicateItems);
        duplicate.recalculateTotals();

        PurchaseOrder savedDraft = poRepository.save(duplicate);
        log.info("Duplicated Purchase Order #{} into new DRAFT #{} (ID: {})",
                sourcePo.getPoNumber(), savedDraft.getPoNumber(), savedDraft.getId());
        return savedDraft;
    }

    @Override
    public PurchaseOrder updatePurchaseOrder(Long id, PurchaseOrder updated) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId == null)
            authoritativeFirmId = updated.getFirmId();

        PurchaseOrder existing = (authoritativeFirmId != null
                ? poRepository.findByIdAndFirmId(id, authoritativeFirmId)
                : poRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found with id: " + id));

        // IMMUTABLE PO RULE: Once a PO has been issued (not DRAFT), its contents cannot be edited directly.
        if (existing.getStatus() != PurchaseOrderStatus.DRAFT) {
            throw new IllegalStateException("Purchase Order #" + existing.getPoNumber()
                    + " has already been issued (" + existing.getStatus()
                    + ") and cannot be modified. To amend commercial contents, use 'Duplicate Purchase Order' to create a new draft.");
        }

        if (updated.getVersion() != null) {
            if (!updated.getVersion().equals(existing.getVersion())) {
                throw new org.springframework.orm.ObjectOptimisticLockingFailureException(PurchaseOrder.class, id);
            }
            existing.setVersion(updated.getVersion());
        }

        PurchaseOrderStatus oldStatus = existing.getStatus();

        if (updated.getParty() != null && updated.getParty().getId() != null) {
            Party party = partyRepository.findByIdAndFirmId(updated.getParty().getId(), existing.getFirmId())
                    .orElseThrow(() -> new com.billing.simple.billsoft.security.TenantSecurityException(
                            "Party not found with id: " + updated.getParty().getId()));
            existing.setParty(party);
            existing.setPartyName(party.getName());
            existing.setPartyContactPerson(party.getContactPerson());
            existing.setPartyPhone(party.getPhone());
            existing.setPartyEmail(party.getEmail());
            existing.setPartyGstin(party.getGstin());
            existing.setPartyPan(party.getPan());
            existing.setPartyAddress(party.getAddress());
        }

        if (updated.getPoNumber() != null && !updated.getPoNumber().trim().isEmpty()) {
            existing.setPoNumber(updated.getPoNumber().trim());
        }
        if (updated.getPoDate() != null) {
            existing.setPoDate(updated.getPoDate());
        }
        existing.setExpectedDeliveryDate(updated.getExpectedDeliveryDate());
        if (updated.getStatus() != null) {
            existing.setStatus(updated.getStatus());
        }
        if (updated.getPaymentStatus() != null) {
            existing.setPaymentStatus(updated.getPaymentStatus());
        }
        if (updated.getPaidAmount() != null) {
            existing.setPaidAmount(updated.getPaidAmount());
        }
        if (updated.getPaymentMethod() != null) {
            existing.setPaymentMethod(updated.getPaymentMethod());
        }
        existing.setPaymentTerms(updated.getPaymentTerms());
        existing.setReferenceNumber(updated.getReferenceNumber());
        existing.setShippingAddress(updated.getShippingAddress());
        existing.setNotes(updated.getNotes());
        existing.setTermsAndConditions(updated.getTermsAndConditions());

        // Capture previous received quantities for already-received POs (AUDIT-010)
        Map<Long, BigDecimal> oldReceivedQuantities = new HashMap<>();
        if (oldStatus == PurchaseOrderStatus.RECEIVED && existing.getItems() != null) {
            for (PurchaseOrderItem item : existing.getItems()) {
                Long pId = item.getProductId();
                if (pId != null) {
                    BigDecimal qty = item.getReceivedQuantity() != null && item.getReceivedQuantity().compareTo(BigDecimal.ZERO) > 0
                            ? item.getReceivedQuantity()
                            : (item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO);
                    oldReceivedQuantities.put(pId, oldReceivedQuantities.getOrDefault(pId, BigDecimal.ZERO).add(qty));
                }
            }
        }

        // Map existing received quantities per line item / product before replacing items
        Map<Long, BigDecimal> existingReceivedByProductId = new HashMap<>();
        Map<Long, PurchaseOrderItem> existingItemsById = new HashMap<>();
        if (existing.getItems() != null) {
            for (PurchaseOrderItem item : existing.getItems()) {
                if (item.getId() != null) {
                    existingItemsById.put(item.getId(), item);
                }
                if (item.getProductId() != null && item.getReceivedQuantity() != null) {
                    existingReceivedByProductId.merge(item.getProductId(), item.getReceivedQuantity(), BigDecimal::add);
                }
            }
        }

        // Update line items
        if (existing.getItems() == null) {
            existing.setItems(new ArrayList<>());
        } else {
            existing.getItems().clear();
        }

        if (updated.getItems() != null) {
            for (PurchaseOrderItem item : updated.getItems()) {
                if (item.getProductId() != null) {
                    if (!productRepository.existsByIdAndFirmId(item.getProductId(), existing.getFirmId())) {
                        throw new com.billing.simple.billsoft.security.TenantSecurityException(
                                "Referenced product does not belong to the current firm: " + item.getProductId());
                    }
                    boolean isExistingLine = item.getId() != null && existingItemsById.containsKey(item.getId());
                    if (!isExistingLine) {
                        productRepository.findByIdAndFirmId(item.getProductId(), existing.getFirmId())
                                .ifPresent(p -> {
                                    if (Boolean.TRUE.equals(p.getIsArchived())) {
                                        throw new IllegalStateException(
                                                "Cannot add archived product '" + p.getName() + "' to a purchase order. Restore it first.");
                                    }
                                });
                    }
                }
                // Preserve received quantity if this line item was already received
                if (item.getId() != null && existingItemsById.containsKey(item.getId())) {
                    PurchaseOrderItem oldItem = existingItemsById.get(item.getId());
                    if (oldItem.getReceivedQuantity() != null) {
                        item.setReceivedQuantity(oldItem.getReceivedQuantity());
                    }
                }
                // Prevent reducing ordered quantity below already received quantity
                BigDecimal orderedQty = item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO;
                BigDecimal receivedQty = item.getReceivedQuantity() != null ? item.getReceivedQuantity() : BigDecimal.ZERO;
                if (orderedQty.compareTo(receivedQty) < 0) {
                    throw new IllegalArgumentException("Ordered quantity (" + orderedQty + ") cannot be less than received quantity (" + receivedQty + ") for item: " + item.getProductName());
                }
                item.setPurchaseOrder(existing);
                existing.getItems().add(item);
            }
        }

        existing.recalculateTotals();

        if ("PAID".equalsIgnoreCase(existing.getPaymentStatus())) {
            existing.setPaidAmount(existing.getTotalAmount());
        }

        PurchaseOrder savedPo = poRepository.save(existing);
        syncPartyPayment(savedPo);

        // Adjust stock only on macro status transition (e.g. from non-RECEIVED to RECEIVED, or RECEIVED to CANCELLED)
        handleStockAdjustment(savedPo, oldStatus, savedPo.getStatus());

        publishPoUpdatedEvent(savedPo, oldStatus, savedPo.getStatus());
        return savedPo;
    }

    private void syncPartyPayment(PurchaseOrder po) {
        if (po == null || po.getId() == null || po.getParty() == null)
            return;

        List<PartyPayment> existingPayments = partyPaymentRepository.findByPurchaseOrderId(po.getId());

        if (po.getPaidAmount() != null && po.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            PartyPayment payment = existingPayments.isEmpty() ? new PartyPayment() : existingPayments.get(0);
            payment.setPartyId(po.getParty().getId());
            payment.setFirmId(po.getFirmId());
            payment.setPurchaseOrderId(po.getId());
            payment.setAmount(po.getPaidAmount());
            payment.setPaymentDate(po.getPoDate() != null ? po.getPoDate() : LocalDate.now());
            payment.setPaymentMode(po.getPaymentMethod() != null ? po.getPaymentMethod() : "Bank Transfer");
            payment.setReferenceNumber(po.getPoNumber());
            payment.setNotes("Payment for Purchase Order " + po.getPoNumber());
            partyPaymentRepository.save(payment);
        } else {
            // Remove linked payment if paid amount is 0
            if (!existingPayments.isEmpty()) {
                partyPaymentRepository.deleteByPurchaseOrderId(po.getId());
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<PurchaseOrder> getPurchaseOrdersByFirm(Long firmId) {
        return poRepository.findByFirmIdOrderByPoDateDescIdDesc(firmId);
    }

    @Override
    @Transactional(readOnly = true)
    public com.billing.simple.billsoft.dtos.PageResponse<PurchaseOrder> getPaginatedPurchaseOrders(Long firmId,
            org.springframework.data.domain.Pageable pageable) {
        org.springframework.data.domain.Page<PurchaseOrder> page = poRepository.findByFirmId(firmId, pageable);
        return com.billing.simple.billsoft.dtos.PageResponse.of(page);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PurchaseOrder> getPurchaseOrdersByParty(Long firmId, Long partyId) {
        return poRepository.findByFirmIdAndPartyIdOrderByPoDateDescIdDesc(firmId, partyId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PurchaseOrder> getPurchaseOrderById(Long id, Long firmId) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long effectiveFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        if (effectiveFirmId != null) {
            return poRepository.findByIdAndFirmId(id, effectiveFirmId);
        }
        return poRepository.findById(id);
    }

    @Override
    public PurchaseOrder updateStatus(Long id, Long firmId, PurchaseOrderStatus status) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long effectiveFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        PurchaseOrder po = (effectiveFirmId != null ? poRepository.findByIdAndFirmId(id, effectiveFirmId)
                : poRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found with id: " + id));
        PurchaseOrderStatus oldStatus = po.getStatus();

        // Status transition safety rules:
        // 1. A PO that has already been physically received must never be changed to Not Received (ISSUED/DRAFT)
        if (oldStatus == PurchaseOrderStatus.RECEIVED && (status == PurchaseOrderStatus.ISSUED || status == PurchaseOrderStatus.DRAFT)) {
            throw new IllegalStateException("A Purchase Order that is already RECEIVED cannot be changed back to " + status + ".");
        }
        // 2. A PO with recorded goods receipts cannot be changed back to DRAFT or ISSUED if goods arrived
        BigDecimal totalReceived = BigDecimal.ZERO;
        if (po.getItems() != null) {
            for (PurchaseOrderItem it : po.getItems()) {
                if (it.getReceivedQuantity() != null) {
                    totalReceived = totalReceived.add(it.getReceivedQuantity());
                }
            }
        }
        if (totalReceived.compareTo(BigDecimal.ZERO) > 0 && (status == PurchaseOrderStatus.ISSUED || status == PurchaseOrderStatus.DRAFT)) {
            throw new IllegalStateException("Cannot change Purchase Order #" + po.getPoNumber()
                    + " with recorded receipts (" + totalReceived + " units) back to " + status + ".");
        }

        po.setStatus(status);
        PurchaseOrder saved = poRepository.save(po);

        handleStockAdjustment(saved, oldStatus, status);
        publishPoUpdatedEvent(saved, oldStatus, status);
        if (notificationService != null && saved != null && saved.getId() != null) {
            if (status == PurchaseOrderStatus.RECEIVED) {
                notificationService.resolveByEventKey(saved.getFirmId(), "purchase:po:delivery:" + saved.getId(),
                        com.billing.simple.billsoft.entities.NotificationStatus.ACTIONED);
            } else if (status == PurchaseOrderStatus.CANCELLED) {
                notificationService.resolveByEventKey(saved.getFirmId(), "purchase:po:delivery:" + saved.getId(),
                        com.billing.simple.billsoft.entities.NotificationStatus.DISMISSED);
            }
        }
        return saved;
    }

    @Override
    public void deletePurchaseOrder(Long id, Long firmId) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long effectiveFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        PurchaseOrder po = (effectiveFirmId != null ? poRepository.findByIdAndFirmId(id, effectiveFirmId)
                : poRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found with id: " + id));

        long receiptCount = (receiptRepository != null)
                ? receiptRepository
                        .findByPurchaseOrderIdAndFirmIdOrderByReceiptDateDescCreatedAtDesc(id, effectiveFirmId).size()
                : 0;
        if (receiptCount > 0) {
            throw new IllegalStateException("Cannot delete Purchase Order #" + po.getPoNumber() + " because it has "
                    + receiptCount + " recorded goods receipt(s). Receipts form an immutable audit trail.");
        }

        // If PO was RECEIVED, reverse stock upon deletion
        if (po.getStatus() == PurchaseOrderStatus.RECEIVED) {
            handleStockAdjustment(po, PurchaseOrderStatus.RECEIVED, PurchaseOrderStatus.CANCELLED);
        }

        publishPoUpdatedEvent(po, po.getStatus(), PurchaseOrderStatus.CANCELLED);
        partyPaymentRepository.deleteByPurchaseOrderId(po.getId());
        poRepository.delete(po);
        if (notificationService != null && po.getId() != null) {
            notificationService.resolveByEventKey(po.getFirmId(), "purchase:po:delivery:" + po.getId(),
                    com.billing.simple.billsoft.entities.NotificationStatus.DISMISSED);
        }
    }

    private void publishPoUpdatedEvent(PurchaseOrder po, PurchaseOrderStatus oldStatus, PurchaseOrderStatus newStatus) {
        if (eventPublisher == null || po == null || po.getId() == null)
            return;
        java.util.Set<Long> productIds = new java.util.HashSet<>();
        if (po.getItems() != null) {
            for (PurchaseOrderItem it : po.getItems()) {
                if (it.getProductId() != null) {
                    productIds.add(it.getProductId());
                }
            }
        }
        eventPublisher.publishEvent(new com.billing.simple.billsoft.events.PurchaseOrderUpdatedEvent(
                po.getId(), po.getFirmId(), newStatus, oldStatus, productIds));
    }

    private void handleStockAdjustment(PurchaseOrder po, PurchaseOrderStatus oldStatus, PurchaseOrderStatus newStatus) {
        if (po == null || po.getItems() == null)
            return;

        // If transitioning to RECEIVED from another status (or on initial creation as
        // RECEIVED), increase inventory stock
        if (newStatus == PurchaseOrderStatus.RECEIVED && oldStatus != PurchaseOrderStatus.RECEIVED) {
            for (PurchaseOrderItem item : po.getItems()) {
                Long prodId = resolveOrCreateProduct(item, po, po.getFirmId(), true);

                BigDecimal alreadyReceived = item.getReceivedQuantity() != null ? item.getReceivedQuantity() : BigDecimal.ZERO;
                BigDecimal remaining = item.getQuantity() != null ? item.getQuantity().subtract(alreadyReceived) : BigDecimal.ZERO;

                if (prodId != null && remaining.compareTo(BigDecimal.ZERO) > 0) {
                    productService.recordStockMovement(
                            prodId,
                            po.getFirmId(),
                            "PURCHASE_RECEIPT",
                            remaining,
                            "PURCHASE_ORDER",
                            po.getPoNumber(),
                            "Vendor goods received from PO " + po.getPoNumber() + " ("
                                    + (po.getParty() != null ? po.getParty().getName() : "Vendor") + ")");
                }
                if (item.getQuantity() != null) {
                    item.setReceivedQuantity(item.getQuantity());
                    if (item.getId() != null) {
                        poItemRepository.save(item);
                    }
                }
            }
        }
        // If transitioning away from RECEIVED to another status (e.g. CANCELLED, DRAFT)
        // or upon deletion, reverse stock
        else if (oldStatus == PurchaseOrderStatus.RECEIVED && newStatus != PurchaseOrderStatus.RECEIVED) {
            for (PurchaseOrderItem item : po.getItems()) {
                Long prodId = resolveOrCreateProduct(item, po, po.getFirmId(), false);

                BigDecimal qtyToReverse = item.getReceivedQuantity() != null && item.getReceivedQuantity().compareTo(BigDecimal.ZERO) > 0
                        ? item.getReceivedQuantity()
                        : (item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO);

                if (prodId != null && qtyToReverse.compareTo(BigDecimal.ZERO) > 0) {
                    productService.recordStockMovement(
                            prodId,
                            po.getFirmId(),
                            "PURCHASE_CANCELLED",
                            qtyToReverse.negate(),
                            "PURCHASE_ORDER",
                            po.getPoNumber(),
                            "PO " + po.getPoNumber() + " changed from RECEIVED to " + newStatus + " - stock reversed");
                }
                item.setReceivedQuantity(BigDecimal.ZERO);
                if (item.getId() != null) {
                    poItemRepository.save(item);
                }
            }
        }
    }

    private Long resolveOrCreateProduct(PurchaseOrderItem item, PurchaseOrder po, Long firmId, boolean autoCreate) {
        Long vendorId = null;
        if (po != null && po.getParty() != null) {
            if (firmId != null && firmId.equals(po.getParty().getFirmId())) {
                vendorId = po.getParty().getId();
            }
        }

        if (item.getProductId() != null) {
            Product p = productRepository.findByIdAndFirmId(item.getProductId(), firmId).orElse(null);
            if (p != null && p.getPreferredPartyId() == null && vendorId != null) {
                p.setPreferredPartyId(vendorId);
                productRepository.save(p);
            }
            return item.getProductId();
        }
        if (item.getProductName() == null || item.getProductName().trim().isEmpty()) {
            return null;
        }

        String name = item.getProductName().trim();
        List<Product> prods = productRepository.findByFirmId(firmId);
        for (Product p : prods) {
            if (p.getName() != null && p.getName().trim().equalsIgnoreCase(name)) {
                item.setProductId(p.getId());
                if (p.getPreferredPartyId() == null && vendorId != null) {
                    p.setPreferredPartyId(vendorId);
                    productRepository.save(p);
                }
                return p.getId();
            }
        }

        if (autoCreate) {
            Product newProd = Product.builder()
                    .firmId(firmId)
                    .name(name)
                    .description(item.getDescription())
                    .hsnCode(item.getHsnCode())
                    .unit(item.getUnit() != null && !item.getUnit().trim().isEmpty() ? item.getUnit() : "pcs")
                    .itemType("GOODS")
                    .preferredPartyId(vendorId)
                    .price(BigDecimal.ZERO)
                    .costPrice(item.getUnitPrice() != null ? item.getUnitPrice() : BigDecimal.ZERO)
                    .gstPercentage(item.getGstPercent() != null ? item.getGstPercent() : BigDecimal.ZERO)
                    .stockQuantity(BigDecimal.ZERO)
                    .minStockLevel(new BigDecimal("5.000"))
                    .build();
            Product created = productService.create(newProd);
            item.setProductId(created.getId());
            return created.getId();
        }

        return null;
    }

    @Override
    public PurchaseOrder recordPoPayment(Long id, Long firmId, BigDecimal amount, LocalDate paymentDate,
            String paymentMode, String referenceNumber, String notes) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Payment amount must be greater than zero");
        }

        PurchaseOrder po = (firmId != null
                ? poRepository.findByIdAndFirmId(id, firmId)
                : poRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found with id: " + id));

        BigDecimal currentPaid = po.getPaidAmount() != null ? po.getPaidAmount() : BigDecimal.ZERO;
        BigDecimal newPaid = currentPaid.add(amount);
        po.setPaidAmount(newPaid);

        if (po.getTotalAmount() != null && newPaid.compareTo(po.getTotalAmount()) >= 0) {
            po.setPaymentStatus("PAID");
        } else {
            po.setPaymentStatus("PARTIAL");
        }

        if (paymentMode != null && !paymentMode.trim().isEmpty()) {
            po.setPaymentMethod(paymentMode.trim());
        }

        PurchaseOrder savedPo = poRepository.save(po);

        // Record linked party payment entry
        if (savedPo.getParty() != null) {
            PartyPayment payment = new PartyPayment();
            payment.setPartyId(savedPo.getParty().getId());
            payment.setFirmId(savedPo.getFirmId());
            payment.setPurchaseOrderId(savedPo.getId());
            payment.setAmount(amount);
            payment.setPaymentDate(paymentDate != null ? paymentDate : LocalDate.now());
            payment.setPaymentMode(paymentMode != null ? paymentMode : "Bank Transfer");
            payment.setReferenceNumber(referenceNumber != null ? referenceNumber : savedPo.getPoNumber());
            payment.setNotes(notes != null ? notes : "Payment for Purchase Order " + savedPo.getPoNumber());
            partyPaymentRepository.save(payment);
        }

        return savedPo;
    }

    @Override
    public String generateNextPoNumber(Long firmId) {
        if (sequenceService != null) {
            return sequenceService.generateNextNumber(com.billing.simple.billsoft.service.DocumentType.PURCHASE_ORDER,
                    firmId);
        }
        long count = poRepository.countByFirmId(firmId);
        int currentYear = LocalDate.now().getYear();
        return String.format("PO-%d-%04d", currentYear, count + 1);
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] generatePoPdf(Long id, Long firmId) throws Exception {
        return generatePoPdf(id, firmId, null, null, null);
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] generatePoPdf(Long id, Long firmId, String theme, String color, String format) throws Exception {
        PurchaseOrder po = (firmId != null
                ? poRepository.findByIdAndFirmId(id, firmId)
                : poRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found with id: " + id));
        return pdfService.generatePdf(po, null, format, theme, color);
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Long> PROCESSED_CLIENT_REQUESTS = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public com.billing.simple.billsoft.dtos.BatchPurchaseOrderResult createPurchaseOrdersBatch(
            com.billing.simple.billsoft.dtos.BatchPurchaseOrderRequest request, Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        final Long effectiveFirmId = (authoritativeFirmId != null) ? authoritativeFirmId : firmId;
        if (effectiveFirmId == null) {
            throw new IllegalArgumentException("Authoritative Firm ID is required");
        }
        if (request == null || request.getOrders() == null || request.getOrders().isEmpty()) {
            throw new IllegalArgumentException("At least one purchase order is required for batch creation");
        }

        String reqId = request.getClientRequestId() != null ? request.getClientRequestId().trim() : null;
        boolean isRetry = Boolean.TRUE.equals(request.getRetry());

        // 1. Short-lived in-memory duplicate submission / rapid double-click guard
        if (reqId != null && !reqId.isEmpty()) {
            long now = System.currentTimeMillis();
            PROCESSED_CLIENT_REQUESTS.entrySet().removeIf(e -> now - e.getValue() > 300_000L);
            if (!isRetry) {
                if (PROCESSED_CLIENT_REQUESTS.putIfAbsent(reqId, now) != null) {
                    throw new IllegalStateException(
                            "Duplicate batch submission detected. This batch has already been processed.");
                }
            } else {
                PROCESSED_CLIENT_REQUESTS.put(reqId, now);
            }
        }

        com.billing.simple.billsoft.dtos.BatchPurchaseOrderResult result = new com.billing.simple.billsoft.dtos.BatchPurchaseOrderResult();
        result.setClientRequestId(reqId);
        result.setFirmId(effectiveFirmId);
        result.setTotalOrdersRequested(request.getOrders().size());

        // 2. Process each supplier order in independent transaction
        int orderIndex = 0;
        for (PurchaseOrder poInput : request.getOrders()) {
            poInput.setFirmId(effectiveFirmId);
            if (poInput.getHidePricesOnPo() == null && request.getHidePricesOnPo() != null) {
                poInput.setHidePricesOnPo(request.getHidePricesOnPo());
            }
            if (poInput.getExpectedDeliveryDate() == null && request.getExpectedDeliveryDate() != null) {
                poInput.setExpectedDeliveryDate(request.getExpectedDeliveryDate());
            }
            if ((poInput.getNotes() == null || poInput.getNotes().trim().isEmpty()) && request.getNotes() != null) {
                poInput.setNotes(request.getNotes());
            }
            if (poInput.getPoDate() == null) {
                poInput.setPoDate(LocalDate.now());
            }

            Long partyId = (poInput.getParty() != null) ? poInput.getParty().getId() : null;
            String supplierOpId = (reqId != null && partyId != null)
                    ? (reqId + "_ord" + (orderIndex++) + "_party_" + partyId)
                    : null;

            // Durable idempotency check
            if (supplierOpId != null && batchRecordRepository != null) {
                java.util.Optional<com.billing.simple.billsoft.entities.PurchaseOrderBatchRecord> existingRecord = batchRecordRepository
                        .findByFirmIdAndSupplierOpId(effectiveFirmId, supplierOpId);
                if (existingRecord.isPresent() && "SUCCESS".equalsIgnoreCase(existingRecord.get().getStatus())) {
                    Long existingPoId = existingRecord.get().getPurchaseOrderId();
                    if (existingPoId != null) {
                        java.util.Optional<PurchaseOrder> existingPo = poRepository.findByIdAndFirmId(existingPoId,
                                effectiveFirmId);
                        if (existingPo.isPresent()) {
                            log.info(
                                    "Durable idempotency: Supplier party ID {} in batch {} was already created as PO #{}. Reusing existing PO.",
                                    partyId, reqId, existingPo.get().getPoNumber());
                            result.add(existingPo.get());
                            continue;
                        }
                    }
                }
            }

            try {
                PurchaseOrder created;
                boolean outerTxActive = org.springframework.transaction.support.TransactionSynchronizationManager
                        .isActualTransactionActive();
                if (supplierTxService != null && !outerTxActive) {
                    created = supplierTxService.createSupplierPoInNewTransaction(poInput, effectiveFirmId);
                } else {
                    created = createPurchaseOrder(poInput);
                }
                result.add(created);

                // Persist durable success record
                if (supplierOpId != null && batchRecordRepository != null) {
                    com.billing.simple.billsoft.entities.PurchaseOrderBatchRecord record = batchRecordRepository
                            .findByFirmIdAndSupplierOpId(effectiveFirmId, supplierOpId)
                            .orElseGet(() -> com.billing.simple.billsoft.entities.PurchaseOrderBatchRecord.builder()
                                    .firmId(effectiveFirmId)
                                    .clientRequestId(reqId)
                                    .supplierOpId(supplierOpId)
                                    .partyId(partyId != null ? partyId : 0L)
                                    .build());
                    record.setStatus("SUCCESS");
                    record.setPartyName(created.getPartyName());
                    record.setPurchaseOrderId(created.getId());
                    record.setPoNumber(created.getPoNumber());
                    record.setErrorMessage(null);
                    batchRecordRepository.save(record);
                }
            } catch (Exception ex) {
                log.error("Failed to create purchase order for supplier {} in batch {}: {}", partyId, reqId,
                        ex.getMessage());
                String partyName = poInput.getParty() != null ? poInput.getParty().getName()
                        : (poInput.getPartyName() != null ? poInput.getPartyName() : "Supplier #" + partyId);
                result.getFailedOrders().add(com.billing.simple.billsoft.dtos.FailedSupplierOrderDto.builder()
                        .partyId(partyId)
                        .partyName(partyName)
                        .errorCode(ex.getClass().getSimpleName())
                        .errorMessage(
                                ex.getMessage() != null ? ex.getMessage() : "Unknown failure creating purchase order")
                        .items(poInput.getItems() != null ? new ArrayList<>(poInput.getItems()) : new ArrayList<>())
                        .build());

                // Persist durable failure record
                if (supplierOpId != null && batchRecordRepository != null) {
                    com.billing.simple.billsoft.entities.PurchaseOrderBatchRecord record = batchRecordRepository
                            .findByFirmIdAndSupplierOpId(effectiveFirmId, supplierOpId)
                            .orElseGet(() -> com.billing.simple.billsoft.entities.PurchaseOrderBatchRecord.builder()
                                    .firmId(effectiveFirmId)
                                    .clientRequestId(reqId)
                                    .supplierOpId(supplierOpId)
                                    .partyId(partyId != null ? partyId : 0L)
                                    .build());
                    record.setStatus("FAILED");
                    record.setPartyName(partyName);
                    record.setErrorMessage(ex.getMessage());
                    batchRecordRepository.save(record);
                }
            }
        }

        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] generateMergedPoPdf(List<Long> poIds, Long firmId) throws Exception {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null) {
            firmId = authoritativeFirmId;
        }
        if (poIds == null || poIds.isEmpty()) {
            return new byte[0];
        }

        List<PurchaseOrder> orders = new ArrayList<>();
        for (Long id : poIds) {
            Optional<PurchaseOrder> poOpt = (firmId != null)
                    ? poRepository.findByIdAndFirmId(id, firmId)
                    : poRepository.findById(id);
            poOpt.ifPresent(orders::add);
        }

        return pdfService.generateMergedPdf(orders);
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] generateZipBundle(List<Long> poIds, Long firmId) throws Exception {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null) {
            firmId = authoritativeFirmId;
        }
        if (poIds == null || poIds.isEmpty()) {
            return new byte[0];
        }

        List<PurchaseOrder> orders = new ArrayList<>();
        for (Long id : poIds) {
            Optional<PurchaseOrder> poOpt = (firmId != null)
                    ? poRepository.findByIdAndFirmId(id, firmId)
                    : poRepository.findById(id);
            poOpt.ifPresent(orders::add);
        }

        return pdfService.generateZipBundle(orders);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<Long, com.billing.simple.billsoft.dtos.ProductVendorHistoryDto> getProductVendorHistory(
            Long firmId) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null) {
            firmId = authoritativeFirmId;
        }
        if (firmId == null) {
            return java.util.Collections.emptyMap();
        }

        List<Object[]> rawList = poRepository.findProductVendorHistoryRaw(firmId);
        java.util.Map<Long, com.billing.simple.billsoft.dtos.ProductVendorHistoryDto> historyMap = new java.util.LinkedHashMap<>();

        for (Object[] row : rawList) {
            if (row == null || row.length < 5 || row[0] == null)
                continue;
            Long productId = ((Number) row[0]).longValue();
            Long partyId = row[1] != null ? ((Number) row[1]).longValue() : null;
            String partyName = row[2] != null ? row[2].toString() : null;
            String poNumber = row[3] != null ? row[3].toString() : null;
            LocalDate poDate = (row[4] instanceof LocalDate) ? (LocalDate) row[4] : null;
            BigDecimal qty = (row.length > 5 && row[5] instanceof BigDecimal) ? (BigDecimal) row[5] : BigDecimal.ONE;

            if (!historyMap.containsKey(productId)) {
                // First encountered entry is the latest because of ORDER BY poDate DESC, id
                // DESC
                com.billing.simple.billsoft.dtos.ProductVendorHistoryDto dto = com.billing.simple.billsoft.dtos.ProductVendorHistoryDto
                        .builder()
                        .productId(productId)
                        .latestPartyId(partyId)
                        .latestPartyName(partyName)
                        .latestPoNumber(poNumber)
                        .latestPoDate(poDate)
                        .totalQuantityOrdered(qty)
                        .build();
                historyMap.put(productId, dto);
            } else {
                com.billing.simple.billsoft.dtos.ProductVendorHistoryDto existing = historyMap.get(productId);
                if (qty != null && existing.getTotalQuantityOrdered() != null) {
                    existing.setTotalQuantityOrdered(existing.getTotalQuantityOrdered().add(qty));
                }
            }
        }

        return historyMap;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public com.billing.simple.billsoft.entities.PurchaseOrderReceipt recordGoodsReceipt(Long id, Long firmId,
            com.billing.simple.billsoft.dtos.PoReceiptRequest request) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long effectiveFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        if (effectiveFirmId == null) {
            throw new IllegalArgumentException("Firm ID is required");
        }

        // Idempotency check: if request has idempotencyKey and receipt already exists,
        // return it
        if (request != null && request.getIdempotencyKey() != null && !request.getIdempotencyKey().trim().isEmpty()) {
            String ikey = request.getIdempotencyKey().trim();
            if (receiptRepository != null) {
                java.util.Optional<com.billing.simple.billsoft.entities.PurchaseOrderReceipt> existing = receiptRepository
                        .findByIdempotencyKeyAndFirmId(ikey, effectiveFirmId);
                if (existing.isPresent()) {
                    log.info(
                            "Durable idempotency: Goods receipt with idempotencyKey '{}' already exists as receipt #{}. Reusing existing receipt.",
                            ikey, existing.get().getReceiptNumber());
                    return existing.get();
                }
            }
        }

        PurchaseOrder po = poRepository.findByIdAndFirmId(id, effectiveFirmId)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found with id: " + id));

        if (po.getStatus() == PurchaseOrderStatus.CANCELLED) {
            throw new IllegalStateException("Cannot receive items for a CANCELLED purchase order");
        }
        if (po.getStatus() == PurchaseOrderStatus.RECEIVED) {
            throw new IllegalStateException("Purchase order #" + po.getPoNumber() + " is already fully received");
        }

        if (request == null || request.getItems() == null || request.getItems().isEmpty()) {
            throw new IllegalArgumentException("Goods receipt must contain at least one item to receive");
        }

        PurchaseOrderStatus oldStatus = po.getStatus();
        LocalDate receiptDate = request.getReceiptDate() != null ? request.getReceiptDate() : LocalDate.now();

        long receiptCount = (receiptRepository != null) ? receiptRepository.countByFirmId(effectiveFirmId) + 1 : 1;
        String receiptNumber = String.format("REC-%s-%03d", po.getPoNumber(), receiptCount);

        com.billing.simple.billsoft.entities.PurchaseOrderReceipt receipt = com.billing.simple.billsoft.entities.PurchaseOrderReceipt
                .builder()
                .firmId(effectiveFirmId)
                .purchaseOrderId(po.getId())
                .receiptNumber(receiptNumber)
                .receiptDate(receiptDate)
                .receivedBy(request.getReceivedBy())
                .notes(request.getNotes())
                .idempotencyKey(request.getIdempotencyKey() != null ? request.getIdempotencyKey().trim() : null)
                .createdAt(java.time.LocalDateTime.now())
                .items(new java.util.ArrayList<>())
                .build();

        java.util.Map<Long, PurchaseOrderItem> poItemMap = new java.util.HashMap<>();
        if (po.getItems() != null) {
            for (PurchaseOrderItem it : po.getItems()) {
                if (it.getId() != null) {
                    poItemMap.put(it.getId(), it);
                }
            }
        }

        java.util.Set<Long> affectedProductIds = new java.util.HashSet<>();

        for (com.billing.simple.billsoft.dtos.PoReceiptItemRequest reqItem : request.getItems()) {
            BigDecimal qtyToReceive = reqItem.getReceivedQuantity();
            if (qtyToReceive == null || qtyToReceive.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            PurchaseOrderItem poItem = null;
            if (reqItem.getPurchaseOrderItemId() != null) {
                poItem = poItemMap.get(reqItem.getPurchaseOrderItemId());
            } else if (reqItem.getProductId() != null && po.getItems() != null) {
                for (PurchaseOrderItem it : po.getItems()) {
                    if (reqItem.getProductId().equals(it.getProductId())) {
                        poItem = it;
                        break;
                    }
                }
            }

            if (poItem == null) {
                throw new IllegalArgumentException(
                        "Purchase order item not found for line: " + reqItem.getPurchaseOrderItemId());
            }

            BigDecimal currentReceived = poItem.getReceivedQuantity() != null ? poItem.getReceivedQuantity()
                    : BigDecimal.ZERO;
            BigDecimal orderedQty = poItem.getQuantity() != null ? poItem.getQuantity() : BigDecimal.ZERO;
            BigDecimal remainingPending = orderedQty.subtract(currentReceived);
            if (remainingPending.compareTo(BigDecimal.ZERO) < 0)
                remainingPending = BigDecimal.ZERO;

            if (qtyToReceive.compareTo(remainingPending) > 0) {
                throw new IllegalArgumentException(
                        "Received quantity (" + qtyToReceive + ") exceeds remaining pending quantity ("
                                + remainingPending + ") for item: " + poItem.getProductName());
            }

            // Update item received quantity
            poItem.setReceivedQuantity(currentReceived.add(qtyToReceive));
            poItemRepository.save(poItem);

            // Create receipt item
            com.billing.simple.billsoft.entities.PurchaseOrderReceiptItem receiptItem = com.billing.simple.billsoft.entities.PurchaseOrderReceiptItem
                    .builder()
                    .receipt(receipt)
                    .purchaseOrderItemId(poItem.getId())
                    .productId(poItem.getProductId())
                    .productName(poItem.getProductName())
                    .receivedQuantity(qtyToReceive)
                    .unit(poItem.getUnit())
                    .build();
            receipt.addItem(receiptItem);

            // Record authoritative stock movement
            Long prodId = poItem.getProductId();
            if (prodId == null) {
                prodId = resolveOrCreateProduct(poItem, po, effectiveFirmId, true);
            }
            if (prodId != null) {
                affectedProductIds.add(prodId);
                productService.recordStockMovement(
                        prodId,
                        effectiveFirmId,
                        "PURCHASE_RECEIPT",
                        qtyToReceive,
                        "PURCHASE_ORDER",
                        po.getPoNumber(),
                        "Receipt #" + receiptNumber + " for PO #" + po.getPoNumber() + " ("
                                + (po.getParty() != null ? po.getParty().getName() : "Vendor") + ")");
            }
        }

        // Determine updated PO status
        boolean anyPending = false;
        boolean anyReceived = false;
        if (po.getItems() != null) {
            for (PurchaseOrderItem it : po.getItems()) {
                BigDecimal ord = it.getQuantity() != null ? it.getQuantity() : BigDecimal.ZERO;
                BigDecimal rec = it.getReceivedQuantity() != null ? it.getReceivedQuantity() : BigDecimal.ZERO;
                if (rec.compareTo(BigDecimal.ZERO) > 0) {
                    anyReceived = true;
                }
                if (rec.compareTo(ord) < 0) {
                    anyPending = true;
                }
            }
        }

        PurchaseOrderStatus newStatus;
        if (!anyPending && anyReceived) {
            newStatus = PurchaseOrderStatus.RECEIVED;
        } else if (anyReceived) {
            newStatus = PurchaseOrderStatus.PARTIALLY_RECEIVED;
        } else {
            newStatus = oldStatus;
        }

        po.setStatus(newStatus);
        poRepository.save(po);

        com.billing.simple.billsoft.entities.PurchaseOrderReceipt savedReceipt = (receiptRepository != null)
                ? receiptRepository.save(receipt)
                : receipt;

        publishPoUpdatedEvent(po, oldStatus, newStatus);

        log.info("Recorded goods receipt #{} (ID: {}) for PO #{} (Status: {} -> {}) with {} items in firm {}",
                savedReceipt.getReceiptNumber(), savedReceipt.getId(), po.getPoNumber(), oldStatus, newStatus,
                savedReceipt.getItems().size(), effectiveFirmId);

        if (uowTrackingService != null && savedReceipt != null) {
            String idempKey = (request != null && request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank())
                    ? "PO_RECEIPT:" + effectiveFirmId + ":IDEMP:" + request.getIdempotencyKey().trim()
                    : null;
            uowTrackingService.recordCompletedOperation(
                    "PO_RECEIPT",
                    effectiveFirmId,
                    TenantContext.getCurrentEmployeeId(),
                    "PO_RECEIPT",
                    savedReceipt.getId() != null ? String.valueOf(savedReceipt.getId()) : null,
                    idempKey);
        }

        return savedReceipt;
    }

    @Override
    public List<com.billing.simple.billsoft.entities.PurchaseOrderReceipt> getReceiptsForPurchaseOrder(Long id,
            Long firmId) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long effectiveFirmId = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        if (effectiveFirmId == null || receiptRepository == null) {
            return java.util.Collections.emptyList();
        }
        return receiptRepository.findByPurchaseOrderIdAndFirmIdOrderByReceiptDateDescCreatedAtDesc(id, effectiveFirmId);
    }
}
