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

    @Autowired
    private ActivityRecorderService liveRecorder;

    @Autowired
    private org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping handlerMapping;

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
    void recordsTraceHierarchyRotationRetentionAndQueueSaturation(@TempDir Path tempDir) throws Exception {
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
            long jsonlBytes = Files.list(tempDir)
                    .filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                    .mapToLong(p -> { try { return Files.size(p); } catch (Exception e) { return 0L; } })
                    .sum();
            assertTrue(jsonlBytes <= 4096 * 2, "JSONL rotation cap exceeded: " + jsonlBytes);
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

    @Test
    void persistsToDedicatedActivityDbSurvivesRestartAndHonorsKillSwitch(@TempDir Path tempDir) {
        ActivityRecorderService rec1 = new ActivityRecorderService(tempDir.toString(), 10 * 1024 * 1024);
        rec1.start();
        assertTrue(rec1.isDatabaseAvailable());

        long ts = System.currentTimeMillis();
        ActivityEvent e1 = new ActivityEvent();
        e1.setTraceId("same-ms-trace");
        e1.setTimestampMs(ts);
        e1.setComponent("CompA");
        e1.setOperation("OpFirst");
        e1.setStatus("SUCCESS");
        rec1.record(e1);

        ActivityEvent e2 = new ActivityEvent();
        e2.setTraceId("same-ms-trace");
        e2.setTimestampMs(ts);
        e2.setComponent("CompB");
        e2.setOperation("OpSecond");
        e2.setStatus("FAILURE");
        rec1.record(e2);
        rec1.flushSync();

        // Disable kill switch and stop
        rec1.setRecordingEnabled(false);
        assertFalse(rec1.isRecordingEnabled());
        rec1.stop();

        // Restart new instance pointing at same Activity DB
        ActivityRecorderService rec2 = new ActivityRecorderService(tempDir.toString(), 10 * 1024 * 1024);
        rec2.start();
        try {
            assertFalse(rec2.isRecordingEnabled(), "Kill switch must survive restart");
            // Recording while disabled must be ignored and must NOT clear existing records
            ActivityEvent ignored = new ActivityEvent();
            ignored.setTraceId("ignored-while-disabled");
            ignored.setOperation("ShouldNotRecord");
            ignored.setStatus("SUCCESS");
            rec2.record(ignored);
            rec2.flushSync();
            assertTrue(rec2.getTraceEvents("ignored-while-disabled").isEmpty());

            Map<String, Object> loaded = rec2.queryEvents("ALL", "ALL", "same-ms-trace", null, null, 0, 20);
            @SuppressWarnings("unchecked")
            List<ActivityEvent> allEvts = (List<ActivityEvent>) loaded.get("events");
            List<ActivityEvent> evts = allEvts.stream()
                    .filter(e -> !"IncompleteTraceDetected".equals(e.getOperation()))
                    .toList();
            assertEquals(2, evts.size(), "Prior DB records must survive restart");
            assertEquals("OpSecond", evts.get(0).getOperation(), "Newest-first deterministic tie-breaker by sequence");
            assertEquals("OpFirst", evts.get(1).getOperation());

            // Re-enable without restart -> records RecordingResumed
            rec2.setRecordingEnabled(true);
            rec2.flushSync();
            Map<String, Object> resumed = rec2.queryEvents("ALL", "ALL", "RecordingResumed", null, null, 0, 10);
            assertTrue(((Number) resumed.get("totalCount")).intValue() >= 1);
        } finally {
            rec2.stop();
        }
    }

    @Test
    void verifiesFilterCoverageAcrossRegisteredMappingsAndStatusCodes() throws Exception {
        // 1. Enumerate registered /api/** mappings
        long apiMappingCount = handlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .filter(p -> p.startsWith("/api/"))
                .distinct()
                .count();
        assertTrue(apiMappingCount >= 50, "Expected at least 50 /api/** mappings, found " + apiMappingCount);

        // 2. Verify 401, 403, 400, 404 pass through ApiObservabilityFilter and are recorded
        mockMvc.perform(post("/api/system/developer-access/lock")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk());

        // 401 on locked activity endpoint
        mockMvc.perform(get("/api/system/activity/events")
                        .header("X-Request-Id", "cov-401")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isUnauthorized());

        // 403 on non-loopback
        mockMvc.perform(get("/api/system/activity/events")
                        .header("X-Request-Id", "cov-403")
                        .with(req -> { req.setRemoteAddr("10.0.0.5"); return req; }))
                .andExpect(status().isForbidden());

        // 400 validation error
        mockMvc.perform(put("/api/products/bulk")
                        .header("X-Request-Id", "cov-400")
                        .header("X-Operation-Id", "grp_cov_1")
                        .header("X-Operation-Group", "Coverage Group")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        // 404 not found
        mockMvc.perform(get("/api/nonexistent-coverage-route")
                        .header("X-Request-Id", "cov-404")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isNotFound());

        liveRecorder.flushSync();
        assertFalse(liveRecorder.getTraceEvents("cov-401").isEmpty(), "401 must be recorded");
        assertFalse(liveRecorder.getTraceEvents("cov-403").isEmpty(), "403 must be recorded");
        List<ActivityEvent> ev400 = liveRecorder.getTraceEvents("cov-400");
        assertFalse(ev400.isEmpty(), "400 must be recorded");
        assertTrue(ev400.stream().anyMatch(e -> "grp_cov_1".equals(e.getGroupId()) && "Coverage Group".equals(e.getOperationGroup())));
        assertFalse(liveRecorder.getTraceEvents("cov-404").isEmpty(), "404 must be recorded");
    }

    @Test
    void benchmarkBatchedActivityDatabaseThroughput(@TempDir Path tempDir) {
        ActivityRecorderService bench = new ActivityRecorderService(tempDir.toString(), 50 * 1024 * 1024);
        bench.start();
        try {
            long t0 = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                ActivityEvent evt = new ActivityEvent();
                evt.setTraceId("bench-" + (i % 100));
                evt.setComponent("BenchSvc");
                evt.setOperation("BenchOp");
                evt.setStatus("SUCCESS");
                evt.setDurationMs(2L);
                bench.record(evt);
            }
            long enqueueMs = (System.nanoTime() - t0) / 1_000_000L;
            bench.flushSync();
            long totalMs = (System.nanoTime() - t0) / 1_000_000L;
            long bytes = bench.computeTotalStorageBytes();
            System.out.println("ACTIVITY_BENCHMARK: 1000 events enqueue=" + enqueueMs + "ms, flushTotal=" + totalMs + "ms, storageBytes=" + bytes);
            assertTrue(totalMs < 15_000L);
        } finally {
            bench.stop();
        }
    }
}
