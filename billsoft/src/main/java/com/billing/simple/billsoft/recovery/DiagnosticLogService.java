package com.billing.simple.billsoft.recovery;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import com.billing.simple.billsoft.service.DevLogService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.File;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

@Service
public class DiagnosticLogService {

    private static final Logger log = LoggerFactory.getLogger(DiagnosticLogService.class);
    private static final String APPENDER_NAME = "DIAGNOSTIC_LIVE_RING_APPENDER";
    private static final int MAX_BUFFER_CAPACITY = 2000;
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    // Sensitive pattern sanitization: master keys, passwords, bearer tokens, JWTs, session IDs, credit cards
    private static final Pattern MASTER_KEY_PATTERN = Pattern.compile("(?i)Saidarshan\\*1");
    private static final Pattern SENSITIVE_KEY_PATTERN = Pattern.compile(
            "(?i)(\"?)(password|pwd|secret|masterKey|masterPassword|diagnosticKey|clearanceKey|token|apiKey|authorization)(\"?)\\s*[:=]\\s*\"?([^\"\\s,;}{]+)\"?"
    );
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(bearer\\s+)[a-zA-Z0-9._\\-]+");
    private static final Pattern JWT_PATTERN = Pattern.compile("\\beyJ[a-zA-Z0-9_\\-]{10,}\\.[a-zA-Z0-9_\\-]{10,}\\.[a-zA-Z0-9_\\-]+\\b");
    private static final Pattern SESSION_ID_PATTERN = Pattern.compile("(?i)(jsessionid=|rupee_diag_session=)[a-zA-Z0-9._\\-]+");
    private static final Pattern CARD_NUMBER_PATTERN = Pattern.compile("\\b(?:\\d[ -]*?){13,16}\\b");
    private static final Pattern JDBC_CRED_PATTERN = Pattern.compile("(?i)(password|pwd)=[^;&\\s]+");
    private static final Pattern TELEGRAM_TOKEN_PATTERN = Pattern.compile("\\b\\d{7,12}:[A-Za-z0-9_•*-]{8,}\\b");
    private static final Pattern GITHUB_PAT_PATTERN = Pattern.compile("\\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[A-Za-z0-9_]{10,}\\b");
    private static final Pattern HEADER_CRED_PATTERN = Pattern.compile("(?i)(X-Auth-Token|X-Diagnostic-Key|X-Master-Password|diagnosticKey)\\s*[:=]\\s*[^\\s,;}{]+");

    private final DevLogService devLogService;
    private final ConcurrentLinkedDeque<LogEntry> ringBuffer = new ConcurrentLinkedDeque<>();
    private final AtomicLong sequenceCounter = new AtomicLong(0);
    private final CopyOnWriteArrayList<LogSubscriber> subscribers = new CopyOnWriteArrayList<>();
    private volatile AppenderBase<ILoggingEvent> currentAppender;

    public DiagnosticLogService(DevLogService devLogService) {
        this.devLogService = devLogService;
    }

    @PostConstruct
    public void init() {
        attachLiveLogAppender();
    }

    @PreDestroy
    public void shutdown() {
        for (LogSubscriber sub : subscribers) {
            try {
                sub.getEmitter().complete();
            } catch (Exception ignored) {}
        }
        subscribers.clear();
    }

    public synchronized void ensureAppenderAttached() {
        attachLiveLogAppender();
    }

    public synchronized void attachLiveLogAppender() {
        try {
            if (LoggerFactory.getILoggerFactory() instanceof LoggerContext) {
                LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
                ch.qos.logback.classic.Logger rootLogger = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

                ch.qos.logback.core.Appender<ILoggingEvent> existing = rootLogger.getAppender(APPENDER_NAME);
                if (existing != null && (existing != currentAppender || !existing.isStarted())) {
                    try {
                        existing.stop();
                    } catch (Exception ignored) {}
                    rootLogger.detachAppender(APPENDER_NAME);
                    existing = null;
                }

                if (existing == null) {
                    AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
                        @Override
                        protected void append(ILoggingEvent eventObject) {
                            try {
                                long seq = sequenceCounter.incrementAndGet();
                                String formatted = formatEvent(eventObject);
                                String mdcRequestId = eventObject.getMDCPropertyMap() != null
                                        ? eventObject.getMDCPropertyMap().get("requestId")
                                        : null;
                                LogEntry entry = new LogEntry(
                                        seq,
                                        eventObject.getTimeStamp(),
                                        eventObject.getLevel() != null ? eventObject.getLevel().toString() : "INFO",
                                        eventObject.getLoggerName(),
                                        eventObject.getFormattedMessage(),
                                        formatted,
                                        mdcRequestId
                                );
                                ringBuffer.addLast(entry);
                                while (ringBuffer.size() > MAX_BUFFER_CAPACITY) {
                                    ringBuffer.pollFirst();
                                }
                                broadcastToSubscribers(entry);
                            } catch (Exception ignored) {}
                        }
                    };
                    appender.setName(APPENDER_NAME);
                    appender.setContext(context);
                    appender.start();
                    rootLogger.addAppender(appender);
                    this.currentAppender = appender;
                    log.info("Diagnostic continuous log stream appender attached successfully.");
                }
            }
        } catch (Exception e) {
            log.warn("Failed to attach diagnostic live log appender: {}", e.getMessage());
        }
    }

    private String formatEvent(ILoggingEvent event) {
        LocalDateTime ldt = LocalDateTime.ofInstant(Instant.ofEpochMilli(event.getTimeStamp()), ZoneId.systemDefault());
        String ts = ldt.format(TIMESTAMP_FORMAT);
        String thread = event.getThreadName();
        String level = event.getLevel() != null ? String.format("%-5s", event.getLevel().toString()) : "INFO ";
        String logger = event.getLoggerName();
        // Shorten long logger names
        if (logger != null && logger.length() > 36) {
            logger = logger.substring(logger.length() - 36);
        }
        String msg = event.getFormattedMessage() != null ? event.getFormattedMessage() : "";
        Map<String, String> mdc = event.getMDCPropertyMap();
        String reqId = mdc != null ? mdc.get("requestId") : null;
        String reqPrefix = (reqId != null && !reqId.isBlank() && !msg.contains("Request ID:"))
                ? "[req:" + reqId + "] "
                : "";
        StringBuilder sb = new StringBuilder();
        sb.append(ts).append(" [").append(thread).append("] ").append(level).append(" ").append(logger)
          .append(" - ").append(reqPrefix).append(msg);
        IThrowableProxy tp = event.getThrowableProxy();
        if (tp != null) {
            String stack = ThrowableProxyUtil.asString(tp);
            if (stack != null && !stack.isBlank()) {
                sb.append("\n").append(stack.stripTrailing());
            }
        }
        return sb.toString();
    }

    /**
     * Retrieves incremental log stream starting from cursor sinceSeq.
     * If sinceSeq <= 0, returns the initial tail (up to maxLines).
     * If sinceSeq > 0, returns only newly arrived lines since that sequence.
     * If the client cursor falls behind or has an invalid future sequence, returns resyncRequired: true.
     */
    public Map<String, Object> getLogsSince(long sinceSeq, int maxLines, boolean sanitize) {
        ensureAppenderAttached();
        int limit = Math.min(Math.max(maxLines, 1), 500);
        List<String> lines = new ArrayList<>();
        long nextSeq = sinceSeq;

        LogEntry firstEntry = ringBuffer.peekFirst();
        LogEntry lastEntry = ringBuffer.peekLast();
        long oldestSeq = firstEntry != null ? firstEntry.getSequence() : 0L;
        long latestSeq = lastEntry != null ? lastEntry.getSequence() : sequenceCounter.get();

        boolean resyncRequired = false;
        if (sinceSeq > 0) {
            if (sinceSeq > latestSeq) {
                // Client sequence is from the future or previous server run
                resyncRequired = true;
            } else if (oldestSeq > 0 && sinceSeq < oldestSeq - 1) {
                // Client sequence fell behind the bounded ring buffer
                resyncRequired = true;
            }
        }

        if (sinceSeq <= 0 || resyncRequired) {
            // First load or resync: return the latest tail
            List<LogEntry> snapshot = new ArrayList<>(ringBuffer);
            int total = snapshot.size();
            int start = Math.max(0, total - limit);
            for (int i = start; i < total; i++) {
                LogEntry entry = snapshot.get(i);
                lines.add(sanitize ? sanitizeLine(entry.getFormatted()) : entry.getFormatted());
                if (entry.getSequence() > nextSeq) {
                    nextSeq = entry.getSequence();
                }
            }
            // Fallback to devLogService file if ring buffer was empty upon startup
            if (lines.isEmpty()) {
                List<String> fileLines = getRecentLogs(limit);
                for (String fl : fileLines) {
                    lines.add(sanitize ? sanitizeLine(fl) : fl);
                }
                nextSeq = sequenceCounter.get();
            }
        } else {
            // Incremental poll: collect only lines with sequence > sinceSeq
            for (LogEntry entry : ringBuffer) {
                if (entry.getSequence() > sinceSeq) {
                    lines.add(sanitize ? sanitizeLine(entry.getFormatted()) : entry.getFormatted());
                    if (entry.getSequence() > nextSeq) {
                        nextSeq = entry.getSequence();
                    }
                    if (lines.size() >= limit) {
                        break;
                    }
                }
            }
        }

        Map<String, Object> result = new HashMap<>();
        result.put("lines", lines);
        result.put("nextSeq", nextSeq);
        result.put("hasNew", !lines.isEmpty());
        result.put("totalBuffered", ringBuffer.size());
        result.put("resyncRequired", resyncRequired);
        result.put("earliestSeq", oldestSeq);
        result.put("latestSeq", latestSeq);
        return result;
    }

    /**
     * Snapshots the entire in-memory ring buffer (up to MAX_BUFFER_CAPACITY entries)
     * formatted as a single multiline string for on-demand download.
     * Does NOT alter sequenceCounter, ringBuffer, or client cursors.
     */
    public String exportAllBufferedLogs(boolean sanitize) {
        ensureAppenderAttached();
        List<LogEntry> snapshot = new ArrayList<>(ringBuffer);
        if (snapshot.isEmpty()) {
            List<String> fileLines = getRecentLogs(500);
            StringBuilder sb = new StringBuilder(fileLines.size() * 160);
            for (int i = 0; i < fileLines.size(); i++) {
                String line = fileLines.get(i);
                if (sanitize) {
                    line = sanitizeLine(line);
                }
                sb.append(line);
                if (i < fileLines.size() - 1) {
                    sb.append("\n");
                }
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder(snapshot.size() * 160);
        for (int i = 0; i < snapshot.size(); i++) {
            LogEntry entry = snapshot.get(i);
            String formatted = entry.getFormatted();
            if (sanitize) {
                formatted = sanitizeLine(formatted);
            }
            sb.append(formatted);
            if (i < snapshot.size() - 1) {
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    public String sanitizeLine(String line) {
        if (line == null || line.isBlank()) return "";
        String sanitized = MASTER_KEY_PATTERN.matcher(line).replaceAll("***REDACTED_MASTER_KEY***");
        sanitized = SENSITIVE_KEY_PATTERN.matcher(sanitized).replaceAll("$1$2$3: \"***REDACTED***\"");
        sanitized = BEARER_PATTERN.matcher(sanitized).replaceAll("$1***REDACTED***");
        sanitized = JWT_PATTERN.matcher(sanitized).replaceAll("***REDACTED_JWT***");
        sanitized = SESSION_ID_PATTERN.matcher(sanitized).replaceAll("$1***REDACTED_SESSION***");
        sanitized = CARD_NUMBER_PATTERN.matcher(sanitized).replaceAll("****-****-****-****");
        sanitized = JDBC_CRED_PATTERN.matcher(sanitized).replaceAll("$1=***REDACTED***");
        sanitized = TELEGRAM_TOKEN_PATTERN.matcher(sanitized).replaceAll("***REDACTED_TELEGRAM_TOKEN***");
        sanitized = GITHUB_PAT_PATTERN.matcher(sanitized).replaceAll("***REDACTED_PAT***");
        sanitized = HEADER_CRED_PATTERN.matcher(sanitized).replaceAll("$1: ***REDACTED***");
        return sanitized;
    }

    @SuppressWarnings("unchecked")
    public List<String> getRecentLogs(int maxLines) {
        Map<String, Object> status = devLogService.getStatus();
        Object linesObj = status.get("recentLines");
        if (linesObj instanceof List) {
            List<String> lines = (List<String>) linesObj;
            if (lines.size() > maxLines) {
                return lines.subList(lines.size() - maxLines, lines.size());
            }
            return lines;
        }
        return List.of();
    }

    public File getLogFile() {
        return devLogService.getLogFilePath().toFile();
    }

    public Map<String, Object> setVerboseLogging(boolean enable) {
        return devLogService.setEnabled(enable);
    }

    public Map<String, Object> getStatus() {
        return devLogService.getStatus();
    }

    public SseEmitter subscribe(long sinceSeq, boolean sanitize) {
        ensureAppenderAttached();
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L); // 30-min timeout
        LogSubscriber subscriber = new LogSubscriber(emitter, sanitize);
        subscribers.add(subscriber);

        emitter.onCompletion(() -> subscribers.remove(subscriber));
        emitter.onTimeout(() -> {
            emitter.complete();
            subscribers.remove(subscriber);
        });
        emitter.onError(e -> {
            emitter.complete();
            subscribers.remove(subscriber);
        });

        // Replay initial snapshot
        try {
            Map<String, Object> initial = getLogsSince(sinceSeq, 200, sanitize);
            @SuppressWarnings("unchecked")
            List<String> lines = (List<String>) initial.get("lines");
            long nextSeq = initial.get("nextSeq") instanceof Number ? ((Number) initial.get("nextSeq")).longValue() : 0L;
            if (Boolean.TRUE.equals(initial.get("resyncRequired"))) {
                Map<String, Object> resyncPayload = new HashMap<>();
                resyncPayload.put("resyncRequired", true);
                resyncPayload.put("lines", lines != null ? lines : List.of());
                resyncPayload.put("nextSeq", nextSeq);
                emitter.send(SseEmitter.event().name("resync").data(resyncPayload));
            } else if (lines != null && !lines.isEmpty()) {
                Map<String, Object> batchPayload = new HashMap<>();
                batchPayload.put("lines", lines);
                batchPayload.put("nextSeq", nextSeq);
                emitter.send(SseEmitter.event().name("log").data(batchPayload));
            }
        } catch (Exception e) {
            log.debug("Failed to send initial SSE log snapshot: {}", e.getMessage());
        }

        return emitter;
    }

    private void broadcastToSubscribers(LogEntry entry) {
        if (subscribers.isEmpty()) return;
        List<LogSubscriber> dead = new ArrayList<>();
        for (LogSubscriber sub : subscribers) {
            try {
                String line = sub.isSanitize() ? sanitizeLine(entry.getFormatted()) : entry.getFormatted();
                Map<String, Object> payload = new HashMap<>();
                payload.put("seq", entry.getSequence());
                payload.put("formatted", line);
                sub.getEmitter().send(SseEmitter.event().name("log").data(payload));
            } catch (Exception e) {
                dead.add(sub);
            }
        }
        if (!dead.isEmpty()) {
            subscribers.removeAll(dead);
        }
    }

    private static class LogSubscriber {
        private final SseEmitter emitter;
        private final boolean sanitize;

        public LogSubscriber(SseEmitter emitter, boolean sanitize) {
            this.emitter = emitter;
            this.sanitize = sanitize;
        }

        public SseEmitter getEmitter() { return emitter; }
        public boolean isSanitize() { return sanitize; }
    }

    public List<Map<String, Object>> getEntriesByTraceIds(Set<String> traceIds, int maxEntries) {
        if (traceIds == null || traceIds.isEmpty()) return Collections.emptyList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (LogEntry e : ringBuffer) {
            if (e.getTraceId() != null && traceIds.contains(e.getTraceId())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("timestamp", e.getTimestamp());
                m.put("level", e.getLevel());
                m.put("logger", e.getLoggerName());
                m.put("message", com.billing.simple.billsoft.activity.ActivitySanitizer.sanitizeText(e.getMessage()));
                m.put("formatted", com.billing.simple.billsoft.activity.ActivitySanitizer.sanitizeText(e.getFormatted()));
                m.put("traceId", e.getTraceId());
                out.add(m);
                if (out.size() >= maxEntries) break;
            }
        }
        return out;
    }

    public static class LogEntry {
        private final long sequence;
        private final long timestamp;
        private final String level;
        private final String loggerName;
        private final String message;
        private final String formatted;
        private final String traceId;

        public LogEntry(long sequence, long timestamp, String level, String loggerName, String message, String formatted) {
            this(sequence, timestamp, level, loggerName, message, formatted, null);
        }

        public LogEntry(long sequence, long timestamp, String level, String loggerName, String message, String formatted, String traceId) {
            this.sequence = sequence;
            this.timestamp = timestamp;
            this.level = level;
            this.loggerName = loggerName;
            this.message = message;
            this.formatted = formatted;
            this.traceId = traceId;
        }

        public long getSequence() { return sequence; }
        public long getTimestamp() { return timestamp; }
        public String getLevel() { return level; }
        public String getLoggerName() { return loggerName; }
        public String getMessage() { return message; }
        public String getFormatted() { return formatted; }
        public String getTraceId() { return traceId; }
    }
}
