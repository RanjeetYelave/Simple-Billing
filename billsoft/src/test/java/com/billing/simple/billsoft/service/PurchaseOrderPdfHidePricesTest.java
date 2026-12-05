package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.entities.Party;
import com.billing.simple.billsoft.entities.PurchaseOrder;
import com.billing.simple.billsoft.entities.PurchaseOrderItem;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PurchaseOrderPdfHidePricesTest {

    @Test
    void hidePricesOnPoOmitsAllUnitRatesAndTotalsFromPdf() throws Exception {
        FirmDetailsService firmService = Mockito.mock(FirmDetailsService.class);
        FirmDetails firm = new FirmDetails();
        firm.setFirmName("Test Firm");
        Mockito.when(firmService.getFirst()).thenReturn(firm);

        PurchaseOrderPdfService pdfService = new PurchaseOrderPdfService(firmService);

        Party vendor = new Party();
        vendor.setName("Vendor Alpha");

        PurchaseOrderItem item = new PurchaseOrderItem();
        item.setProductName("Brass Valve");
        item.setHsnCode("8481");
        item.setQuantity(new BigDecimal("10"));
        item.setUnit("pcs");
        item.setUnitPrice(new BigDecimal("432.10"));
        item.setGstPercent(new BigDecimal("18"));
        item.setTotalAmount(new BigDecimal("5098.78"));

        PurchaseOrder po = PurchaseOrder.builder()
                .poNumber("PO-2026-HIDE-1")
                .poDate(LocalDate.of(2026, 12, 5))
                .party(vendor)
                .subtotalWithoutTax(new BigDecimal("4321.00"))
                .totalGstAmount(new BigDecimal("777.78"))
                .totalAmount(new BigDecimal("5098.78"))
                .hidePricesOnPo(true)
                .items(List.of(item))
                .build();

        byte[] hiddenBytes = pdfService.generatePdf(po);
        assertNotNull(hiddenBytes);
        assertTrue(hiddenBytes.length > 0);

        String hiddenText;
        try (PdfReader reader = new PdfReader(hiddenBytes)) {
            hiddenText = new PdfTextExtractor(reader).getTextFromPage(1);
        }

        assertTrue(hiddenText.contains("Brass Valve"));
        assertTrue(hiddenText.contains("10 pcs"));
        assertFalse(hiddenText.contains("432.10"), "Hidden PO PDF must not expose unit price");
        assertFalse(hiddenText.contains("5,098.78"), "Hidden PO PDF must not expose grand total");
        assertFalse(hiddenText.contains("4,321.00"), "Hidden PO PDF must not expose subtotal");
        assertFalse(hiddenText.contains("Unit Rate"), "Hidden PO PDF must omit Unit Rate column");

        // Now verify hidePricesOnPo = false renders prices normally
        po.setHidePricesOnPo(false);
        byte[] visibleBytes = pdfService.generatePdf(po);
        String visibleText;
        try (PdfReader reader = new PdfReader(visibleBytes)) {
            visibleText = new PdfTextExtractor(reader).getTextFromPage(1);
        }

        assertTrue(visibleText.contains("432.10"), "Visible PO PDF must render unit price");
        assertTrue(visibleText.contains("5,098.78") || visibleText.contains("5098.78"), "Visible PO PDF must render grand total");
        assertTrue(visibleText.contains("Unit Rate"), "Visible PO PDF must render Unit Rate column");
    }
}
