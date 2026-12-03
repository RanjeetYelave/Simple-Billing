package com.billing.simple.billsoft.activity;

import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

/**
 * Lightweight ThreadLocal correlation context for Activity traces and parent-child events.
 * Integrates with MDC("requestId") and Spring TransactionSynchronization without altering transaction semantics.
 */
public final class ActivityContext {

    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();
    private static final ThreadLocal<Deque<String>> EVENT_STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Boolean> TX_HOOK_REGISTERED = new ThreadLocal<>();

    private ActivityContext() {
    }

    public static String newEventId() {
        return "evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    public static String currentTraceId() {
        String tid = TRACE_ID.get();
        if (tid != null && !tid.isBlank()) {
            return tid;
        }
        String mdcId = MDC.get("requestId");
        return (mdcId != null && !mdcId.isBlank()) ? mdcId : null;
    }

    public static void setTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            TRACE_ID.remove();
        } else {
            TRACE_ID.set(traceId);
        }
    }

    public static String currentParentEventId() {
        Deque<String> stack = EVENT_STACK.get();
        return stack.isEmpty() ? null : stack.peek();
    }

    public static void pushEvent(String eventId) {
        if (eventId != null) {
            EVENT_STACK.get().push(eventId);
        }
    }

    public static void popEvent(String expectedEventId) {
        Deque<String> stack = EVENT_STACK.get();
        if (!stack.isEmpty() && (expectedEventId == null || expectedEventId.equals(stack.peek()))) {
            stack.pop();
        }
    }

    public static void clear() {
        TRACE_ID.remove();
        EVENT_STACK.remove();
        TX_HOOK_REGISTERED.remove();
    }

    /**
     * Registers a TransactionSynchronization once per active transaction to record confirmed rollbacks.
     * Never throws or affects the transaction outcome.
     */
    public static void registerRollbackHookIfActive(ActivityRecorderService recorder, String component, String operation) {
        if (recorder == null) return;
        try {
            if (!TransactionSynchronizationManager.isSynchronizationActive()
                    || !TransactionSynchronizationManager.isActualTransactionActive()
                    || Boolean.TRUE.equals(TX_HOOK_REGISTERED.get())) {
                return;
            }
            final String traceId = currentTraceId() != null ? currentTraceId() : newTraceId();
            final String parentId = currentParentEventId();
            TX_HOOK_REGISTERED.set(Boolean.TRUE);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TX_HOOK_REGISTERED.remove();
                    if (status == STATUS_ROLLED_BACK) {
                        ActivityEvent evt = new ActivityEvent();
                        evt.setEventId(newEventId());
                        evt.setTraceId(traceId);
                        evt.setParentEventId(parentId);
                        evt.setSource("BACKEND");
                        evt.setCategory("TRANSACTION");
                        evt.setComponent(component != null ? component : "Transaction");
                        evt.setOperation(operation != null ? operation + " (Rollback)" : "Transaction Rollback");
                        evt.setStatus("ROLLBACK");
                        evt.setThreadName(Thread.currentThread().getName());
                        recorder.record(evt);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }
}
