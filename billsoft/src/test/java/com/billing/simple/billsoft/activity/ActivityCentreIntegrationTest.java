package com.billing.simple.billsoft.activity;

import com.billing.simple.billsoft.controllers.DeveloperAccessController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActivityCentreIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DeveloperAccessController developerAccess;

    @Test
    void redactsSecretsMalformedJsonAndBinaryPayloads() {
        String rawJson = "{\"password\":\"Secret123\",\"pin\":\"4321\",\"licenseKey\":\"QKNG-1111\",\"pat\":\"ghp_abc1234567890\",\"productId\":42,\"qty\":5}";
        ActivitySanitizer.SanitizedPayload sp = ActivitySanitizer.sanitizePayload(rawJson, "/api/invoices", "application/json");
        assertFalse(sp.truncated());
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) sp.payload();
        assertEquals("***REDACTED***", map.get("password"));
        assertEquals("***REDACTED***", map.get("pin"));
        assertEquals("***REDACTED***", map.get("licenseKey"));
        assertEquals("***REDACTED***", map.get("pat"));
        assertEquals(42, map.get("productId"));
        assertEquals(5, map.get("qty"));

        ActivitySanitizer.SanitizedPayload malformed = ActivitySanitizer.sanitizePayload("{bad json password=abc", "/api/products", "application/json");
        String malformedStr = String.valueOf(malformed.payload());
        assertTrue(malformedStr.contains("[malformed-json]"));
        assertTrue(malformedStr.contains("***REDACTED***"));
        assertFalse(malformedStr.contains("abc"));

        ActivitySanitizer.SanitizedPayload omitted = ActivitySanitizer.sanitizePayload("secret-auth-body", "/api/auth/login", "application/json");
        assertEquals("[payload-omitted-by-security-policy]", omitted.payload());

        ActivitySanitizer.SanitizedPayload binary = ActivitySanitizer.sanitizePayload("binary-data", "/api/products/import", "multipart/form-data");
        assertEquals("[payload-omitted-by-security-policy]", binary.payload());

        String oversized = "{\"note\":\"" + "x".repeat(ActivitySanitizer.MAX_PAYLOAD_CHARS + 200) + "\"}";
        ActivitySanitizer.SanitizedPayload trunc = ActivitySanitizer.sanitizePayload(oversized, "/api/products", "application/json");
        assertTrue(trunc.truncated());
    }

    @Test
    void recordsTraceHierarchyRotationRetentionAndQueueSaturation(@TempDir Path tempDir) {
        ActivityRecorderService recorder = new ActivityRecorderService(tempDir.toString(), 4096);
        recorder.setLimitsForTesting(tempDir, 1024, 3072);
        recorder.start();
        try {
            // Parent-child trace correlation
            ActivityContext.setTraceId("trace-101");
            String result = ActivityInstrumentation.trace(recorder, "SERVICE", "InvoiceService", "createInvoice", Map.of("firmId", 1L), () -> {
                return ActivityInstrumentation.trace(recorder, "SERVICE", "StockService", "deductStock", Map.of("productId", 7L), () -> "OK");
            });
            assertEquals("OK", result);
            recorder.flushSync();

            List<ActivityEvent> trace = recorder.getTraceEvents("trace-101");
            assertEquals(2, trace.size());
            ActivityEvent parent = trace.stream().filter(e -> e.getParentEventId() == null).findFirst().orElseThrow();
            ActivityEvent child = trace.stream().filter(e -> e.getParentEventId() != null).findFirst().orElseThrow();
            assertEquals(parent.getEventId(), child.getParentEventId());

            // Queue saturation & retention cap: fill beyond capacity and verify failures are not thrown
            for (int i = 0; i < ActivityRecorderService.QUEUE_CAPACITY + 200; i++) {
                ActivityEvent evt = new ActivityEvent();
                evt.setTraceId("sat-" + i);
                evt.setComponent("LoadTest");
                evt.setOperation("op-" + i);
                evt.setStatus(i % 50 == 0 ? "FAILURE" : "SUCCESS");
                recorder.record(evt);
            }
            recorder.flushSync();
            assertTrue(recorder.computeTotalStorageBytes() <= 4096 * 2);
        } finally {
            ActivityContext.clear();
            recorder.stop();
        }
    }

    @Test
    void storageFailureNeverImpactsBusinessOperations() {
        // Point to a path that cannot be created (a regular file as parent)
        Path fileAsDir = Path.of(System.getProperty("java.io.tmpdir"), "rcrm-not-a-dir-" + System.nanoTime());
        try {
            Files.writeString(fileAsDir, "lock");
            ActivityRecorderService broken = new ActivityRecorderService(fileAsDir.resolve("sub").toString(), 1024 * 1024);
            broken.start();
            assertDoesNotThrow(() -> {
                String out = ActivityInstrumentation.trace(broken, "SERVICE", "BusinessOp", "safeRun", null, () -> "BUSINESS_OK");
                assertEquals("BUSINESS_OK", out);
                broken.flushSync();
            });
            broken.stop();
        } catch (Exception e) {
            fail("Unexpected setup exception: " + e.getMessage());
        } finally {
            try { Files.deleteIfExists(fileAsDir); } catch (Exception ignored) {}
        }
    }

    @Test
    void activityEndpointsRequireLoopbackAndDeveloperAccessUnlock() throws Exception {
        // Ensure locked initially
        mockMvc.perform(post("/api/system/developer-access/lock")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk());
        assertFalse(developerAccess.isUnlocked());

        // Locked -> 401
        mockMvc.perform(get("/api/system/activity/events")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isUnauthorized());

        // Non-loopback -> 403
        mockMvc.perform(get("/api/system/activity/events")
                        .with(req -> { req.setRemoteAddr("192.168.1.50"); return req; }))
                .andExpect(status().isForbidden());

        // Client ingestion works from localhost even while Developer Access is locked
        mockMvc.perform(post("/api/system/activity/client")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"traceId\":\"fe-12345\",\"component\":\"FrontendUI\",\"operation\":\"InvoiceSubmit\",\"status\":\"SUCCESS\",\"durationMs\":45}]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(1));

        // Unlock with Developer PIN
        mockMvc.perform(post("/api/system/developer-access/verify")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"9999\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(true));

        // Unlocked -> 200 & export works with redaction metadata
        mockMvc.perform(get("/api/system/activity/events")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events").isArray());

        mockMvc.perform(get("/api/system/activity/export?scope=full")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("rupeecrm-diagnostic-package-v1"));

        // Re-lock cleanly
        mockMvc.perform(post("/api/system/developer-access/lock")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk());
    }
}
