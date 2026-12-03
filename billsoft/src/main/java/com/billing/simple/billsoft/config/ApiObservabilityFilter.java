package com.billing.simple.billsoft.config;

import com.billing.simple.billsoft.activity.ActivityContext;
import com.billing.simple.billsoft.activity.ActivityEvent;
import com.billing.simple.billsoft.activity.ActivityRecorderService;
import com.billing.simple.billsoft.activity.ActivitySanitizer;
import com.billing.simple.billsoft.service.DevLogService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Lightweight HTTP API observability filter.
 * Assigns/propagates a correlation ID via MDC ("requestId") and emits structured
 * API access events to the "API" logger for real-time Live Application Console visibility.
 * Never logs request/response bodies or credentials.
 */
@Component
@Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 1)
public class ApiObservabilityFilter extends OncePerRequestFilter {

    private static final Logger apiLog = LoggerFactory.getLogger("API");
    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final String MDC_REQUEST_ID = "requestId";
    private static final String ATTR_LOGGED = "RCRM_API_OBSERVABILITY_LOGGED";

    private static final Pattern SAFE_REQUEST_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{4,64}$");
    private static final Pattern SENSITIVE_QUERY_PARAM = Pattern.compile(
            "(?i)(^|&)(token|access_token|botToken|key|apiKey|password|pwd|secret|pin|auth|authorization|masterPassword|masterKey|diagnosticKey|pat|code)=([^&]*)"
    );

    private static final Set<String> NOISY_POLLING_PATHS = Set.of(
            "/api/health",
            "/api/system/heartbeat",
            "/api/system/dev-logs",
            "/api/system/version-info",
            "/api/system/update-progress",
            "/api/recovery/diagnostic-mode/status"
    );

    private DevLogService devLogService;
    private ActivityRecorderService activityRecorder;

    @Autowired(required = false)
    public void setDevLogService(DevLogService devLogService) {
        this.devLogService = devLogService;
    }

    @Autowired(required = false)
    public void setActivityRecorder(ActivityRecorderService activityRecorder) {
        this.activityRecorder = activityRecorder;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/api/") || "OPTIONS".equalsIgnoreCase(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (Boolean.TRUE.equals(request.getAttribute(ATTR_LOGGED))) {
            filterChain.doFilter(request, response);
            return;
        }
        request.setAttribute(ATTR_LOGGED, Boolean.TRUE);

        String requestId = resolveRequestId(request);
        MDC.put(MDC_REQUEST_ID, requestId);
        ActivityContext.setTraceId(requestId);
        String rootEventId = ActivityContext.newEventId();
        ActivityContext.pushEvent(rootEventId);
        response.setHeader(REQUEST_ID_HEADER, requestId);

        String uri = sanitizeControlChars(request.getRequestURI());
        boolean wrapPayloads = activityRecorder != null && activityRecorder.isRecordingEnabled()
                && !isNoisyEndpoint(uri)
                && !uri.startsWith("/api/system/activity")
                && ActivitySanitizer.isPayloadCaptureAllowed(uri, request.getContentType());

        HttpServletRequest effectiveReq = wrapPayloads ? new ContentCachingRequestWrapper(request, 8192) : request;
        ContentCachingResponseWrapper responseWrapper = wrapPayloads ? new ContentCachingResponseWrapper(response) : null;
        HttpServletResponse effectiveRes = responseWrapper != null ? responseWrapper : response;

        long startNanos = System.nanoTime();
        int recordedStatus = HttpServletResponse.SC_OK;
        Throwable failure = null;

        try {
            filterChain.doFilter(effectiveReq, effectiveRes);
            recordedStatus = effectiveRes.getStatus();
        } catch (Throwable ex) {
            failure = ex;
            recordedStatus = effectiveRes.getStatus() >= 400 ? effectiveRes.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            throw ex;
        } finally {
            try {
                if (!request.isAsyncStarted()) {
                    long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                    logApiEvent(effectiveReq, recordedStatus, durationMs, requestId, failure);
                    recordActivityEvent(effectiveReq, responseWrapper, recordedStatus, durationMs, requestId, rootEventId, failure);
                }
                if (responseWrapper != null) {
                    responseWrapper.copyBodyToResponse();
                }
            } finally {
                ActivityContext.popEvent(rootEventId);
                ActivityContext.clear();
                MDC.remove(MDC_REQUEST_ID);
            }
        }
    }

    private void logApiEvent(HttpServletRequest request,
                             int status,
                             long durationMs,
                             String requestId,
                             Throwable failure) {
        String uri = sanitizeControlChars(request.getRequestURI());
        boolean isFailure = failure != null || status >= 400;
        boolean verbose = devLogService != null && devLogService.isEnabled();

        if (!isFailure && !verbose && isNoisyEndpoint(uri)) {
            return;
        }

        String method = sanitizeControlChars(request.getMethod());
        String sanitizedQuery = sanitizeQueryString(request.getQueryString());
        String endpoint = sanitizedQuery.isEmpty() ? uri : (uri + "?" + sanitizedQuery);

        String message = String.format("%s %s | Status: %d | Duration: %dms | Request ID: %s",
                method, endpoint, status, durationMs, requestId);

        if (failure != null || status >= 500) {
            apiLog.error(message);
        } else if (status >= 400) {
            apiLog.warn(message);
        } else {
            apiLog.info(message);
        }
    }

    private boolean isNoisyEndpoint(String uri) {
        if (NOISY_POLLING_PATHS.contains(uri)) {
            return true;
        }
        return uri.startsWith("/api/recovery/logs/")
                || uri.startsWith("/api/system/developer-access")
                || uri.startsWith("/api/system/activity")
                || uri.startsWith("/api/system/dev-logs/");
    }

    private void recordActivityEvent(HttpServletRequest request,
                                     ContentCachingResponseWrapper responseWrapper,
                                     int status,
                                     long durationMs,
                                     String traceId,
                                     String eventId,
                                     Throwable failure) {
        if (activityRecorder == null || !activityRecorder.isRecordingEnabled()) return;
        try {
            String uri = sanitizeControlChars(request.getRequestURI());
            boolean isFailure = failure != null || status >= 400;
            if (!isFailure && (isNoisyEndpoint(uri) || uri.startsWith("/api/system/activity"))) {
                return;
            }
            String method = sanitizeControlChars(request.getMethod());
            String sanitizedQuery = sanitizeQueryString(request.getQueryString());
            String endpoint = sanitizedQuery.isEmpty() ? uri : (uri + "?" + sanitizedQuery);

            ActivityEvent evt = new ActivityEvent();
            evt.setEventId(eventId);
            evt.setTraceId(traceId);
            String groupId = request.getHeader("X-Operation-Id");
            String opGroup = request.getHeader("X-Operation-Group");
            if (groupId != null && SAFE_REQUEST_ID_PATTERN.matcher(groupId.trim()).matches()) {
                evt.setGroupId(groupId.trim());
            }
            if (opGroup != null && !opGroup.isBlank()) {
                evt.setOperationGroup(sanitizeControlChars(opGroup.trim()));
            }
            evt.setSource("BACKEND");
            evt.setCategory("REQUEST");
            evt.setComponent("HttpApi");
            evt.setOperation(method + " " + uri);
            evt.setMethod(method);
            evt.setEndpoint(endpoint);
            evt.setHttpStatus(status);
            evt.setDurationMs(durationMs);
            if (failure != null && (failure.getClass().getSimpleName().contains("ClientAbort")
                    || failure.getClass().getSimpleName().contains("AsyncRequestNotUsable"))) {
                evt.setStatus("CANCELLED");
            } else if (failure != null || status >= 500) {
                evt.setStatus("FAILURE");
            } else if (status >= 400) {
                evt.setStatus("WARNING");
            } else {
                evt.setStatus("SUCCESS");
            }

            Map<String, String> rawHeaders = new LinkedHashMap<>();
            Enumeration<String> headerNames = request.getHeaderNames();
            while (headerNames != null && headerNames.hasMoreElements()) {
                String h = headerNames.nextElement();
                rawHeaders.put(h, request.getHeader(h));
            }
            evt.setHeaders(ActivitySanitizer.sanitizeHeaders(rawHeaders));

            boolean truncated = false;
            if (request instanceof ContentCachingRequestWrapper reqWrap) {
                byte[] reqBytes = reqWrap.getContentAsByteArray();
                if (reqBytes.length > 0) {
                    String rawReq = new String(reqBytes, StandardCharsets.UTF_8);
                    ActivitySanitizer.SanitizedPayload sp = ActivitySanitizer.sanitizePayload(rawReq, uri, request.getContentType());
                    evt.setRequestPayload(sp.payload());
                    truncated = truncated || sp.truncated();
                }
            }
            if (responseWrapper != null) {
                byte[] resBytes = responseWrapper.getContentAsByteArray();
                if (resBytes.length > 0) {
                    String rawRes = new String(resBytes, StandardCharsets.UTF_8);
                    ActivitySanitizer.SanitizedPayload sp = ActivitySanitizer.sanitizePayload(rawRes, uri, responseWrapper.getContentType());
                    evt.setResponsePayload(sp.payload());
                    truncated = truncated || sp.truncated();
                }
            }
            if (truncated) evt.setPayloadTruncated(true);
            if (failure != null) {
                evt.setExceptionClass(failure.getClass().getName());
                evt.setErrorMessage(ActivitySanitizer.sanitizeText(failure.getMessage()));
            } else if (status >= 400 && evt.getResponsePayload() instanceof Map<?, ?> map && map.get("error") != null) {
                evt.setErrorMessage(ActivitySanitizer.sanitizeText(String.valueOf(map.get("error"))));
            }
            activityRecorder.record(evt);
        } catch (Throwable ignored) {
        }
    }

    private String resolveRequestId(HttpServletRequest request) {
        String incoming = request.getHeader(REQUEST_ID_HEADER);
        if (incoming != null && SAFE_REQUEST_ID_PATTERN.matcher(incoming.trim()).matches()) {
            return incoming.trim();
        }
        return UUID.randomUUID().toString().substring(0, 8);
    }

    public static String sanitizeQueryString(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        String clean = sanitizeControlChars(query);
        return SENSITIVE_QUERY_PARAM.matcher(clean).replaceAll("$1$2=***REDACTED***");
    }

    private static String sanitizeControlChars(String input) {
        if (input == null) return "";
        return input.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
    }
}
