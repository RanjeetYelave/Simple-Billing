package com.billing.simple.billsoft.activity;

import com.billing.simple.billsoft.controllers.DeveloperAccessController;
import com.billing.simple.billsoft.recovery.DiagnosticLogService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Localhost-only, Developer-Access-gated REST API for the Activity diagnostic centre.
 */
@RestController
@RequestMapping("/api/system/activity")
public class ActivityController {

    private final ActivityRecorderService recorder;
    private final DeveloperAccessController developerAccess;
    private final DiagnosticLogService diagnosticLogService;

    @Value("${app.version:1.0.0}")
    private String appVersion;

    public ActivityController(
            ActivityRecorderService recorder,
            DeveloperAccessController developerAccess,
            @Autowired(required = false) DiagnosticLogService diagnosticLogService) {
        this.recorder = recorder;
        this.developerAccess = developerAccess;
        this.diagnosticLogService = diagnosticLogService;
    }

    @GetMapping("/events")
    public ResponseEntity<Map<String, Object>> getEvents(
            @RequestParam(required = false, defaultValue = "ALL") String filter,
            @RequestParam(required = false, defaultValue = "ALL") String status,
            @RequestParam(required = false, defaultValue = "") String search,
            @RequestParam(required = false) Long sinceMs,
            @RequestParam(required = false) Long afterSeq,
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "50") int size,
            HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = checkAccess(request);
        if (denied != null) return denied;
        return ResponseEntity.ok(recorder.queryEvents(filter, status, search, sinceMs, afterSeq, page, size));
    }

    @GetMapping("/trace/{traceId}")
    public ResponseEntity<Map<String, Object>> getTrace(
            @PathVariable String traceId,
            HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = checkAccess(request);
        if (denied != null) return denied;

        List<ActivityEvent> events = recorder.getTraceEvents(traceId);
        List<Map<String, Object>> logs = getCorrelatedLogs(Set.of(traceId));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("traceId", traceId);
        res.put("events", events);
        res.put("logs", logs);
        res.put("incomplete", events.stream().anyMatch(e -> Boolean.TRUE.equals(e.getIncomplete()) || "INCOMPLETE".equals(e.getStatus())));
        return ResponseEntity.ok(res);
    }

    @GetMapping("/export")
    public ResponseEntity<Map<String, Object>> exportDiagnostics(
            @RequestParam(required = false, defaultValue = "full") String scope,
            @RequestParam(required = false) String eventId,
            @RequestParam(required = false) String traceId,
            HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = checkAccess(request);
        if (denied != null) return denied;

        List<ActivityEvent> rawEvents = switch (scope.toLowerCase(Locale.ROOT)) {
            case "event" -> recorder.readRecentEvents(2000).stream()
                    .filter(e -> eventId != null && eventId.equals(e.getEventId()))
                    .collect(Collectors.toList());
            case "trace" -> recorder.getTraceEvents(traceId);
            case "errors" -> recorder.readRecentEvents(2000).stream()
                    .filter(e -> "FAILURE".equals(e.getStatus()) || "ROLLBACK".equals(e.getStatus()) || "INCOMPLETE".equals(e.getStatus()))
                    .collect(Collectors.toList());
            default -> recorder.readRecentEvents(1000);
        };

        // Defence-in-depth: re-sanitize every exported event
        List<ActivityEvent> safeEvents = rawEvents.stream()
                .map(ActivitySanitizer::sanitizeEventCopy)
                .collect(Collectors.toList());

        Set<String> traceIds = safeEvents.stream()
                .map(ActivityEvent::getTraceId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<String, Object> pkg = new LinkedHashMap<>();
        pkg.put("format", "rupeecrm-diagnostic-package-v1");
        pkg.put("exportedAt", Instant.now().toString());
        pkg.put("scope", scope);
        pkg.put("appVersion", appVersion);
        pkg.put("osName", System.getProperty("os.name"));
        pkg.put("osVersion", System.getProperty("os.version"));
        pkg.put("javaVersion", System.getProperty("java.version"));
        pkg.put("incompleteTraceCount", safeEvents.stream().filter(e -> Boolean.TRUE.equals(e.getIncomplete()) || "INCOMPLETE".equals(e.getStatus())).count());
        pkg.put("eventCount", safeEvents.size());
        pkg.put("events", safeEvents);
        pkg.put("correlatedLogs", getCorrelatedLogs(traceIds));
        return ResponseEntity.ok(pkg);
    }

    @PostMapping("/recording")
    public ResponseEntity<Map<String, Object>> setRecording(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = checkAccess(request);
        if (denied != null) return denied;
        boolean enabled = body != null && Boolean.parseBoolean(String.valueOf(body.getOrDefault("enabled", "true")));
        recorder.setRecordingEnabled(enabled);
        return ResponseEntity.ok(Map.of("recordingEnabled", recorder.isRecordingEnabled()));
    }

    @DeleteMapping("/clear")
    public ResponseEntity<Map<String, Object>> clear(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = checkAccess(request);
        if (denied != null) return denied;
        recorder.clearAll();
        return ResponseEntity.ok(Map.of("cleared", true));
    }

    /**
     * Allows the frontend API client and global error handlers to submit lightweight diagnostic events
     * from localhost even when Developer Access is locked.
     */
    @PostMapping("/client")
    public ResponseEntity<Map<String, Object>> recordClientEvents(
            @RequestBody(required = false) List<ActivityEvent> events,
            HttpServletRequest request) {
        if (!isLoopback(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden: Localhost access only"));
        }
        int accepted = 0;
        if (events != null) {
            int limit = Math.min(events.size(), 50);
            for (int i = 0; i < limit; i++) {
                ActivityEvent evt = events.get(i);
                if (evt == null) continue;
                if (evt.getSource() == null || evt.getSource().isBlank()) {
                    evt.setSource("FRONTEND");
                }
                recorder.record(evt);
                accepted++;
            }
        }
        return ResponseEntity.ok(Map.of("accepted", accepted));
    }

    private List<Map<String, Object>> getCorrelatedLogs(Set<String> traceIds) {
        if (diagnosticLogService == null || traceIds == null || traceIds.isEmpty()) {
            return Collections.emptyList();
        }
        return diagnosticLogService.getEntriesByTraceIds(traceIds, 100);
    }

    private ResponseEntity<Map<String, Object>> checkAccess(HttpServletRequest request) {
        if (!isLoopback(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden: Localhost access only"));
        }
        if (!developerAccess.isUnlocked()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Developer Access is locked"));
        }
        return null;
    }

    private boolean isLoopback(HttpServletRequest request) {
        if (request == null) return false;
        String addr = request.getRemoteAddr();
        return "127.0.0.1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr) || "::1".equals(addr);
    }
}
