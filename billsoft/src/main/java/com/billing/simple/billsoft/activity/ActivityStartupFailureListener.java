package com.billing.simple.billsoft.activity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.event.ApplicationFailedEvent;
import org.springframework.context.ApplicationListener;

import java.io.BufferedWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;

/**
 * Records fatal Spring Boot / H2 database startup failures directly to the JSONL Activity store
 * even when the Spring ApplicationContext fails to initialize.
 */
public class ActivityStartupFailureListener implements ApplicationListener<ApplicationFailedEvent> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public void onApplicationEvent(ApplicationFailedEvent event) {
        try {
            String dataDir = System.getProperty("RUPEECRM_DATA_DIR");
            if (dataDir == null || dataDir.isBlank()) dataDir = System.getenv("RUPEECRM_DATA_DIR");
            if (dataDir == null || dataDir.isBlank()) dataDir = "./data";

            Path dir = Paths.get(dataDir, "diagnostics", "activity");
            Files.createDirectories(dir);
            Path current = dir.resolve("activity-current.jsonl");

            Throwable ex = event.getException();
            ActivityEvent evt = new ActivityEvent();
            evt.setEventId(ActivityContext.newEventId());
            evt.setTraceId(ActivityContext.newTraceId());
            long now = System.currentTimeMillis();
            evt.setTimestampMs(now);
            evt.setTimestampIso(Instant.ofEpochMilli(now).toString());
            evt.setSource("BACKEND");
            evt.setCategory("LIFECYCLE");
            evt.setComponent("SpringBootStartup");
            evt.setOperation("ApplicationStartupFailed");
            evt.setStatus("FAILURE");
            evt.setThreadName(Thread.currentThread().getName());
            if (ex != null) {
                evt.setExceptionClass(ex.getClass().getName());
                evt.setErrorMessage(ActivitySanitizer.sanitizeText(ex.getMessage()));
                Throwable root = ex;
                while (root.getCause() != null && root.getCause() != root) root = root.getCause();
                if (root != ex) {
                    evt.setRootCause(root.getClass().getName() + ": " + ActivitySanitizer.sanitizeText(root.getMessage()));
                }
                StringWriter sw = new StringWriter();
                ex.printStackTrace(new PrintWriter(sw));
                evt.setStackTrace(ActivitySanitizer.truncateAndSanitizeStack(sw.toString()));
            }

            ActivityEvent safe = ActivitySanitizer.sanitizeEventCopy(evt);
            try (BufferedWriter writer = Files.newBufferedWriter(
                    current, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(MAPPER.writeValueAsString(safe));
                writer.newLine();
            }
        } catch (Throwable ignored) {
        }
    }
}
