package com.billing.simple.billsoft.activity;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Failure-isolated helper for instrumenting key service/background/persistence boundaries
 * with parent-child correlation and confirmed transaction rollback hooks.
 */
public final class ActivityInstrumentation {

    private ActivityInstrumentation() {
    }

    public static <T> T trace(
            ActivityRecorderService recorder,
            String category,
            String component,
            String operation,
            Map<String, Object> metadata,
            Supplier<T> action) {
        if (recorder == null || !recorder.isRecordingEnabled()) {
            return action.get();
        }
        String traceId = ActivityContext.currentTraceId();
        if (traceId == null) {
            traceId = ActivityContext.newTraceId();
            ActivityContext.setTraceId(traceId);
        }
        String parentId = ActivityContext.currentParentEventId();
        String eventId = ActivityContext.newEventId();
        ActivityContext.pushEvent(eventId);
        ActivityContext.registerRollbackHookIfActive(recorder, component, operation);

        long startNanos = System.nanoTime();
        String status = "SUCCESS";
        Throwable failure = null;
        try {
            return action.get();
        } catch (Throwable ex) {
            status = "FAILURE";
            failure = ex;
            throw ex;
        } finally {
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            ActivityContext.popEvent(eventId);
            try {
                ActivityEvent evt = new ActivityEvent();
                evt.setEventId(eventId);
                evt.setTraceId(traceId);
                evt.setParentEventId(parentId);
                evt.setSource("BACKEND");
                evt.setCategory(category);
                evt.setComponent(component);
                evt.setOperation(operation);
                evt.setStatus(status);
                evt.setDurationMs(durationMs);
                evt.setMetadata(metadata);
                if (failure != null) {
                    evt.setExceptionClass(failure.getClass().getName());
                    evt.setErrorMessage(ActivitySanitizer.sanitizeText(failure.getMessage()));
                    StringWriter sw = new StringWriter();
                    failure.printStackTrace(new PrintWriter(sw));
                    evt.setStackTrace(ActivitySanitizer.truncateAndSanitizeStack(sw.toString()));
                }
                recorder.record(evt);
            } catch (Throwable ignored) {
            }
        }
    }
}
