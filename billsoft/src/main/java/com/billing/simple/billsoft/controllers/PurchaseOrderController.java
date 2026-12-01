package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.entities.PurchaseOrder;
import com.billing.simple.billsoft.entities.PurchaseOrderStatus;
import com.billing.simple.billsoft.service.PurchaseOrderService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/purchase-orders")
public class PurchaseOrderController {

    private final PurchaseOrderService poService;
    private final com.billing.simple.billsoft.service.PartyService partyService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.service.UowTrackingService uowTrackingService;

    public PurchaseOrderController(PurchaseOrderService poService,
                                   com.billing.simple.billsoft.service.PartyService partyService) {
        this.poService = poService;
        this.partyService = partyService;
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                  @RequestParam(value = "firmId", required = false) Long firmIdParam,
                                  @RequestParam(value = "partyId", required = false) Long partyId,
                                  @RequestParam(value = "page", required = false) Integer page,
                                  @RequestParam(value = "size", required = false) Integer size) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        if (firmId == null) {
            return ResponseEntity.badRequest().build();
        }
        if (partyId != null) {
            return ResponseEntity.ok(poService.getPurchaseOrdersByParty(firmId, partyId));
        }
        if (page != null || size != null) {
            org.springframework.data.domain.Pageable pageable = com.billing.simple.billsoft.util.PaginationUtils.createDefaultTransactionPageRequest(
                    page != null ? page : 0, size != null ? size : 25, "poDate");
            return ResponseEntity.ok(poService.getPaginatedPurchaseOrders(firmId, pageable));
        }
        return ResponseEntity.ok(poService.getPurchaseOrdersByFirm(firmId));
    }

    @GetMapping("/{id}")
    public ResponseEntity<PurchaseOrder> getById(@PathVariable Long id,
                                                 @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                 @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        return poService.getPurchaseOrderById(id, firmId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/next-number")
    public ResponseEntity<Map<String, String>> getNextNumber(@RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                             @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        if (firmId == null) {
            return ResponseEntity.badRequest().build();
        }
        String nextNo = poService.generateNextPoNumber(firmId);
        return ResponseEntity.ok(Map.of("nextNumber", nextNo));
    }

    @PostMapping
    public ResponseEntity<PurchaseOrder> create(@RequestBody PurchaseOrder po,
                                                @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader) {
        if (po.getFirmId() == null && firmIdHeader != null) {
            po.setFirmId(firmIdHeader);
        }
        if (po.getFirmId() == null) {
            return ResponseEntity.badRequest().build();
        }
        try {
            PurchaseOrder saved = poService.createPurchaseOrder(po);
            if (uowTrackingService != null && saved != null
                    && saved.getStatus() != PurchaseOrderStatus.DRAFT
                    && saved.getStatus() != PurchaseOrderStatus.CANCELLED) {
                uowTrackingService.recordCompletedOperation("PO_ISSUE", saved.getFirmId(),
                        com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
                        "PURCHASE_ORDER", String.valueOf(saved.getId()), null);
            }
            return ResponseEntity.ok(saved);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/{id}/duplicate")
    public ResponseEntity<PurchaseOrder> duplicate(@PathVariable Long id,
                                                   @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                   @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        try {
            PurchaseOrder duplicated = poService.duplicatePurchaseOrder(id, firmId);
            return ResponseEntity.ok(duplicated);
        } catch (IllegalArgumentException | com.billing.simple.billsoft.security.TenantSecurityException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id,
                                    @RequestBody PurchaseOrder po,
                                    @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader) {
        if (po.getFirmId() == null && firmIdHeader != null) {
            po.setFirmId(firmIdHeader);
        }
        try {
            return ResponseEntity.ok(poService.updatePurchaseOrder(id, po));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Purchase Order cannot be modified"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Bad request"));
        }
    }

    @RequestMapping(value = "/{id}/status", method = {RequestMethod.PATCH, RequestMethod.PUT})
    public ResponseEntity<PurchaseOrder> updateStatus(@PathVariable Long id,
                                                      @RequestBody(required = false) Map<String, String> body,
                                                      @RequestParam(value = "status", required = false) String statusParam,
                                                      @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                      @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        String statusStr = null;
        if (body != null && body.containsKey("status")) {
            statusStr = body.get("status");
        } else if (statusParam != null) {
            statusStr = statusParam;
        }

        if (statusStr == null || statusStr.trim().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }

        try {
            PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(statusStr.trim().toUpperCase());
            return ResponseEntity.ok(poService.updateStatus(id, firmId, status));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id,
                                       @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                       @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        try {
            poService.deletePurchaseOrder(id, firmId);
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/{id}/payments")
    public ResponseEntity<PurchaseOrder> recordPayment(@PathVariable Long id,
                                                      @RequestBody Map<String, Object> body,
                                                      @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                      @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        if (body == null || !body.containsKey("amount")) {
            return ResponseEntity.badRequest().build();
        }

        try {
            BigDecimal amount = new BigDecimal(body.get("amount").toString());
            LocalDate paymentDate = body.containsKey("paymentDate") && body.get("paymentDate") != null
                    ? LocalDate.parse(body.get("paymentDate").toString())
                    : LocalDate.now();
            String paymentMode = body.containsKey("paymentMode") && body.get("paymentMode") != null
                    ? body.get("paymentMode").toString()
                    : "Bank Transfer";
            String referenceNumber = body.containsKey("referenceNumber") && body.get("referenceNumber") != null
                    ? body.get("referenceNumber").toString()
                    : null;
            String notes = body.containsKey("notes") && body.get("notes") != null
                    ? body.get("notes").toString()
                    : null;

            PurchaseOrder updated = poService.recordPoPayment(id, firmId, amount, paymentDate, paymentMode, referenceNumber, notes);
            if (uowTrackingService != null && updated != null) {
                uowTrackingService.recordCompletedOperation("PARTY_PAYMENT", updated.getFirmId(),
                        com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
                        "PO_PAYMENT", id + ":" + java.util.UUID.randomUUID(), null);
            }
            return ResponseEntity.ok(updated);
        } catch (Exception e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/{id}/adjust-advance")
    public ResponseEntity<PurchaseOrder> adjustAdvance(@PathVariable Long id,
                                                       @RequestBody Map<String, Object> body,
                                                       @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                       @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        if (firmId == null || body == null || !body.containsKey("paymentId") || !body.containsKey("amount")) {
            return ResponseEntity.badRequest().build();
        }

        try {
            Long paymentId = Long.parseLong(body.get("paymentId").toString());
            BigDecimal amount = new BigDecimal(body.get("amount").toString());
            String notes = body.containsKey("notes") && body.get("notes") != null ? body.get("notes").toString() : null;

            PurchaseOrder updated = partyService.adjustAdvancePayment(id, paymentId, amount, notes, firmId);
            return ResponseEntity.ok(updated);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/payments/{paymentId}/unadjust")
    public ResponseEntity<PurchaseOrder> unadjustPayment(@PathVariable Long paymentId,
                                                         @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                         @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long firmId = firmIdHeader != null ? firmIdHeader : firmIdParam;
        if (firmId == null) {
            return ResponseEntity.badRequest().build();
        }

        try {
            PurchaseOrder updated = partyService.unadjustPayment(paymentId, firmId);
            return ResponseEntity.ok(updated);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> downloadPdf(@PathVariable Long id,
                                              @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                              @RequestParam(value = "firmId", required = false) Long firmIdParam,
                                              @RequestParam(value = "theme", required = false) String theme,
                                              @RequestParam(value = "color", required = false) String color,
                                              @RequestParam(value = "format", required = false) String format) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        try {
            byte[] pdfBytes = poService.generatePoPdf(id, firmId, theme, color, format);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"PO-" + id + ".pdf\"");
            return ResponseEntity.ok().headers(headers).body(pdfBytes);
        } catch (IllegalArgumentException | com.billing.simple.billsoft.security.TenantSecurityException e) {
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/batch")
    public ResponseEntity<?> createBatch(@RequestBody com.billing.simple.billsoft.dtos.BatchPurchaseOrderRequest request,
                                                           @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                           @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        if (firmId == null && request != null) {
            firmId = request.getFirmId();
        }
        if (firmId == null) {
            return ResponseEntity.badRequest().build();
        }

        try {
            com.billing.simple.billsoft.dtos.BatchPurchaseOrderResult result = poService.createPurchaseOrdersBatch(request, firmId);
            return ResponseEntity.ok(result.toResponseDto());
        } catch (IllegalStateException e) {
            // Duplicate request error
            return ResponseEntity.status(409).body(java.util.Map.of("error", e.getMessage() != null ? e.getMessage() : "Duplicate request"));
        } catch (IllegalArgumentException | com.billing.simple.billsoft.security.TenantSecurityException e) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", e.getMessage() != null ? e.getMessage() : "Bad request"));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(java.util.Map.of("error", e.getMessage() != null ? e.getMessage() : "Internal error"));
        }
    }

    @GetMapping("/batch/pdf")
    public ResponseEntity<byte[]> downloadMergedPdf(@RequestParam(value = "ids") List<Long> ids,
                                                    @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                    @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        try {
            byte[] pdfBytes = poService.generateMergedPoPdf(ids, firmId);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            String timestamp = java.time.LocalDate.now().toString();
            headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"PurchaseOrders_Batch_" + timestamp + ".pdf\"");
            return ResponseEntity.ok().headers(headers).body(pdfBytes);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("/batch/zip")
    public ResponseEntity<byte[]> downloadZipBundle(@RequestParam(value = "ids") List<Long> ids,
                                                    @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                    @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        try {
            byte[] zipBytes = poService.generateZipBundle(ids, firmId);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/zip"));
            String timestamp = java.time.LocalDate.now().toString();
            headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"PurchaseOrders_Batch_" + timestamp + ".zip\"");
            return ResponseEntity.ok().headers(headers).body(zipBytes);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("/vendor-history")
    public ResponseEntity<Map<Long, com.billing.simple.billsoft.dtos.ProductVendorHistoryDto>> getVendorHistory(@RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
                                                                                                                @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        if (firmId == null) {
            return ResponseEntity.badRequest().build();
        }

        Map<Long, com.billing.simple.billsoft.dtos.ProductVendorHistoryDto> historyMap = poService.getProductVendorHistory(firmId);
        return ResponseEntity.ok(historyMap);
    }

    @PostMapping("/{id}/receipts")
    public ResponseEntity<com.billing.simple.billsoft.entities.PurchaseOrderReceipt> recordGoodsReceipt(
            @PathVariable Long id,
            @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
            @RequestParam(value = "firmId", required = false) Long firmIdParam,
            @RequestBody com.billing.simple.billsoft.dtos.PoReceiptRequest request) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        com.billing.simple.billsoft.entities.PurchaseOrderReceipt receipt = poService.recordGoodsReceipt(id, firmId, request);
        return ResponseEntity.ok(receipt);
    }

    @GetMapping("/{id}/receipts")
    public ResponseEntity<List<com.billing.simple.billsoft.entities.PurchaseOrderReceipt>> getReceipts(
            @PathVariable Long id,
            @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
            @RequestParam(value = "firmId", required = false) Long firmIdParam) {
        Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
        Long firmId = authoritativeFirmId != null ? authoritativeFirmId : (firmIdHeader != null ? firmIdHeader : firmIdParam);
        List<com.billing.simple.billsoft.entities.PurchaseOrderReceipt> receipts = poService.getReceiptsForPurchaseOrder(id, firmId);
        return ResponseEntity.ok(receipts);
    }
}
