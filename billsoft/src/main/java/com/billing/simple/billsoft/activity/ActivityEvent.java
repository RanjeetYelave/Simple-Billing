package com.billing.simple.billsoft.activity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * Lightweight operational event record persisted as a single JSONL line.
 * Designed for low-overhead diagnostic tracing independent of the business H2 database.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class ActivityEvent {

    private long sequence;
    private String eventId;
    private String traceId;
    private String parentEventId;
    private String groupId;
    private String operationGroup;
    private long timestampMs;
    private String timestampIso;
    private String source;      // BACKEND, FRONTEND, ELECTRON
    private String category;    // REQUEST, SERVICE, DATABASE, TRANSACTION, BACKGROUND, LIFECYCLE, EXCEPTION, UI
    private String component;
    private String operation;
    private String method;
    private String endpoint;
    private String status;      // SUCCESS, FAILURE, WARNING, SKIPPED, CANCELLED, ROLLBACK, INCOMPLETE
    private Integer httpStatus;
    private Long durationMs;
    private String threadName;
    private String processInfo;
    private String exceptionClass;
    private String errorMessage;
    private String rootCause;
    private String stackTrace;
    private Map<String, String> headers;
    private Object requestPayload;
    private Object responsePayload;
    private Boolean payloadTruncated;
    private Map<String, Object> metadata;
    private Boolean incomplete;

    public ActivityEvent() {
    }

    public long getSequence() { return sequence; }
    public void setSequence(long sequence) { this.sequence = sequence; }

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }

    public String getParentEventId() { return parentEventId; }
    public void setParentEventId(String parentEventId) { this.parentEventId = parentEventId; }

    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }

    public String getOperationGroup() { return operationGroup; }
    public void setOperationGroup(String operationGroup) { this.operationGroup = operationGroup; }

    public long getTimestampMs() { return timestampMs; }
    public void setTimestampMs(long timestampMs) { this.timestampMs = timestampMs; }

    public String getTimestampIso() { return timestampIso; }
    public void setTimestampIso(String timestampIso) { this.timestampIso = timestampIso; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getComponent() { return component; }
    public void setComponent(String component) { this.component = component; }

    public String getOperation() { return operation; }
    public void setOperation(String operation) { this.operation = operation; }

    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method; }

    public String getEndpoint() { return endpoint; }
    public void setEndpoint(String endpoint) { this.endpoint = endpoint; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Integer getHttpStatus() { return httpStatus; }
    public void setHttpStatus(Integer httpStatus) { this.httpStatus = httpStatus; }

    public Long getDurationMs() { return durationMs; }
    public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }

    public String getThreadName() { return threadName; }
    public void setThreadName(String threadName) { this.threadName = threadName; }

    public String getProcessInfo() { return processInfo; }
    public void setProcessInfo(String processInfo) { this.processInfo = processInfo; }

    public String getExceptionClass() { return exceptionClass; }
    public void setExceptionClass(String exceptionClass) { this.exceptionClass = exceptionClass; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public String getRootCause() { return rootCause; }
    public void setRootCause(String rootCause) { this.rootCause = rootCause; }

    public String getStackTrace() { return stackTrace; }
    public void setStackTrace(String stackTrace) { this.stackTrace = stackTrace; }

    public Map<String, String> getHeaders() { return headers; }
    public void setHeaders(Map<String, String> headers) { this.headers = headers; }

    public Object getRequestPayload() { return requestPayload; }
    public void setRequestPayload(Object requestPayload) { this.requestPayload = requestPayload; }

    public Object getResponsePayload() { return responsePayload; }
    public void setResponsePayload(Object responsePayload) { this.responsePayload = responsePayload; }

    public Boolean getPayloadTruncated() { return payloadTruncated; }
    public void setPayloadTruncated(Boolean payloadTruncated) { this.payloadTruncated = payloadTruncated; }

    public Map<String, Object> getMetadata() { return metadata; }
    public void setMetadata(Map<String, Object> metadata) { this.metadata = metadata; }

    public Boolean getIncomplete() { return incomplete; }
    public void setIncomplete(Boolean incomplete) { this.incomplete = incomplete; }
}
