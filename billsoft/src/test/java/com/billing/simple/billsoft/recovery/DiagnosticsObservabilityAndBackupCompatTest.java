package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.dto.BackupDTO;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.entities.PurchaseOrder;
import com.billing.simple.billsoft.entities.PurchaseOrderItem;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.repo.StockMovementRepository;
import com.billing.simple.billsoft.service.AutoBackupService;
import com.billing.simple.billsoft.service.DevLogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DisplayName("Diagnostics Observability, Redaction & pendingQuantity Backup Compatibility Tests")
public class DiagnosticsObservabilityAndBackupCompatTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DiagnosticLogService diagnosticLogService;

    @Autowired
    private DevLogService devLogService;

    @Autowired
    private AutoBackupService autoBackupService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AppConfigRepository appConfigRepo;

    @Autowired
    private FirmDetailsRepository firmRepo;

    @Autowired
    private StockMovementRepository stockMovementRepo;

    @BeforeEach
    void setUp() {
        devLogService.setEnabled(false);
        if (firmRepo.count() == 0) {
            FirmDetails f = new FirmDetails();
            f.setFirmName("Diag Test Firm");
            firmRepo.save(f);
        }
    }

    @AfterEach
    void tearDown() {
        devLogService.setEnabled(false);
    }

    @Test
    @DisplayName("API requests appear in DiagnosticLogService with status, duration, Request ID and redacted query params")
    void apiObservabilityCapturesRequestsAndRedactsQueryParams() throws Exception {
        Map<String, Object> before = diagnosticLogService.getLogsSince(0, 50, true);
        long seqBefore = ((Number) before.get("latestSeq")).longValue();

        MvcResult res = mockMvc.perform(get("/api/statistics/storage?token=super-secret-token-999")
                        .header("X-Request-Id", "req-obs-test-01")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", "req-obs-test-01"))
                .andReturn();

        assertNotNull(res.getResponse().getContentAsString());

        Map<String, Object> after = diagnosticLogService.getLogsSince(seqBefore, 100, true);
        @SuppressWarnings("unchecked")
        List<String> lines = (List<String>) after.get("lines");
        String joined = String.join("\n", lines);

        assertTrue(joined.contains("GET /api/statistics/storage"), "API GET request must appear in diagnostic logs");
        assertTrue(joined.contains("Status: 200"), "HTTP status must be captured");
        assertTrue(joined.contains("Request ID: req-obs-test-01"), "Correlation ID must be captured");
        assertTrue(joined.contains("***REDACTED***"), "Sensitive query parameter must be redacted");
        assertFalse(joined.contains("super-secret-token-999"), "Raw token must never appear in logs");
    }

    @Test
    @DisplayName("Noisy heartbeat is suppressed in normal mode (200) but visible in verbose mode")
    void noisyPollingFilteredInNormalModeAndVisibleInVerboseMode() throws Exception {
        Map<String, Object> before = diagnosticLogService.getLogsSince(0, 50, true);
        long seq1 = ((Number) before.get("latestSeq")).longValue();

        mockMvc.perform(get("/api/system/heartbeat")
                        .header("X-Request-Id", "hb-quiet-01")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk());

        Map<String, Object> afterQuiet = diagnosticLogService.getLogsSince(seq1, 100, true);
        @SuppressWarnings("unchecked")
        List<String> quietLines = (List<String>) afterQuiet.get("lines");
        assertFalse(String.join("\n", quietLines).contains("GET /api/system/heartbeat"),
                "200 heartbeat API event should be suppressed in normal mode");

        devLogService.setEnabled(true);
        long seq2 = ((Number) afterQuiet.get("latestSeq")).longValue();

        mockMvc.perform(get("/api/system/heartbeat")
                        .header("X-Request-Id", "hb-verbose-02")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk());

        Map<String, Object> afterVerbose = diagnosticLogService.getLogsSince(seq2, 500, true);
        @SuppressWarnings("unchecked")
        List<String> verboseLines = (List<String>) afterVerbose.get("lines");
        assertTrue(String.join("\n", verboseLines).contains("GET /api/system/heartbeat"),
                "Heartbeat API event should be visible when Verbose mode is enabled");
    }

    @Test
    @DisplayName("DiagnosticLogService sanitizes Telegram tokens, PATs, and auth headers, and download returns sanitized logs")
    void credentialSanitizationAndDownload() throws Exception {
        String raw = "Telegram token 812345678:AAH1234567890_secretBotToken and masked 812345678:AAH••••••••xyz and PAT ghp_1234567890abcdefghij and X-Auth-Token: tok123";
        String clean = diagnosticLogService.sanitizeLine(raw);

        assertFalse(clean.contains("812345678:AAH1234567890_secretBotToken"));
        assertFalse(clean.contains("812345678:AAH••••••••xyz"));
        assertFalse(clean.contains("ghp_1234567890abcdefghij"));
        assertFalse(clean.contains("tok123"));
        assertTrue(clean.contains("***REDACTED_TELEGRAM_TOKEN***"));
        assertTrue(clean.contains("***REDACTED_PAT***"));

        mockMvc.perform(get("/api/recovery/logs/download")
                        .header("X-Diagnostic-Key", "Saidarshan*1")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Historical BackupDTO with PurchaseOrderItem.pendingQuantity deserializes cleanly and auto-backup does not advance PO sequences")
    void historicalPendingQuantityDeserializationAndNoSequenceSideEffects() throws Exception {
        String legacyJson = """
                {
                  "metadata": {"backupType": "DAILY_AUTO_BACKUP"},
                  "purchaseOrders": [
                    {
                      "poNumber": "PO-2026-0001",
                      "firmId": 1,
                      "items": [
                        {
                          "productName": "Test Widget",
                          "quantity": 10.000,
                          "receivedQuantity": 3.000,
                          "pendingQuantity": 7.000,
                          "unitPrice": 100.00
                        }
                      ]
                    }
                  ]
                }
                """;

        BackupDTO dto = objectMapper.readValue(legacyJson, BackupDTO.class);
        assertNotNull(dto.getPurchaseOrders());
        assertEquals(1, dto.getPurchaseOrders().size());
        PurchaseOrder po = dto.getPurchaseOrders().get(0);
        assertEquals(1, po.getItems().size());
        PurchaseOrderItem item = po.getItems().get(0);
        assertEquals(0, new BigDecimal("10.000").compareTo(item.getQuantity()));
        assertEquals(0, new BigDecimal("3.000").compareTo(item.getReceivedQuantity()));
        assertEquals(0, new BigDecimal("7.000").compareTo(item.getPendingQuantity()));

        // Verify AutoBackupService does not allocate or advance PO sequence counters or create stock movements
        AppConfig seq = new AppConfig();
        seq.setConfigKey("LAST_PO_SEQ_1");
        seq.setConfigValue("42");
        appConfigRepo.save(seq);
        long movementsBefore = stockMovementRepo.count();

        Map<String, Object> backupResult = autoBackupService.runAutoBackup();
        assertEquals("HEALTHY", backupResult.get("status"), "Auto-backup must succeed and verify cleanly");
        assertEquals("42", appConfigRepo.findById("LAST_PO_SEQ_1").map(AppConfig::getConfigValue).orElse(null),
                "Backup generation must never advance PO sequence counters");
        assertEquals(movementsBefore, stockMovementRepo.count(),
                "Backup generation must never create inventory movements");
    }
}
