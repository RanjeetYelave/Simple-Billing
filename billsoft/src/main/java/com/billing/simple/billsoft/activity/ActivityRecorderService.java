package com.billing.simple.billsoft.activity;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Lightweight, failure-isolated Activity recorder backed by rotating JSONL files.
 * Never touches the business H2 database, never blocks request threads on disk I/O,
 * and never throws exceptions into business workflows.
 */
@Service
public class ActivityRecorderService {

    public static final int QUEUE_CAPACITY = 2048;
    public static final long DEFAULT_MAX_FILE_BYTES = 10L * 1024L * 1024L;   // 10 MB per file
    public static final long DEFAULT_MAX_TOTAL_BYTES = 100L * 1024L * 1024L; // 100 MB total cap
    private static final String CURRENT_FILE = "activity-current.jsonl";
    private static final String ELECTRON_FILE = "activity-electron.jsonl";
    private static final String PREFIX = "activity-";
    private static final String SUFFIX = ".jsonl";

    private final ObjectMapper mapper = new ObjectMapper();
    private final ArrayBlockingQueue<ActivityEvent> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean recordingEnabled = new AtomicBoolean(true);
    private final AtomicLong droppedCount = new AtomicLong(0);
    private final AtomicLong writtenCount = new AtomicLong(0);
    private final Object writeLock = new Object();

    private Path activityDir;
    private long maxFileBytes = DEFAULT_MAX_FILE_BYTES;
    private long maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
    private Thread writerThread;

    public ActivityRecorderService(
            @Value("${rupeecrm.activity.dir:}") String configuredDir,
            @Value("${rupeecrm.activity.max-total-bytes:104857600}") long maxTotalBytes) {
        this.activityDir = resolveActivityDir(configuredDir);
        this.maxTotalBytes = Math.max(1024L * 1024L, maxTotalBytes);
    }

    private static Path resolveActivityDir(String configuredDir) {
        if (configuredDir != null && !configuredDir.isBlank()) {
            return Paths.get(configuredDir.trim());
        }
        String dataDir = System.getProperty("RUPEECRM_DATA_DIR");
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = System.getenv("RUPEECRM_DATA_DIR");
        }
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = "./data";
        }
        return Paths.get(dataDir, "diagnostics", "activity");
    }

    public void setLimitsForTesting(Path dir, long maxFileBytes, long maxTotalBytes) {
        this.activityDir = dir;
        this.maxFileBytes = Math.max(1024L, maxFileBytes);
        this.maxTotalBytes = Math.max(this.maxFileBytes * 2L, maxTotalBytes);
    }

    @PostConstruct
    public void start() {
        try {
            Files.createDirectories(activityDir);
            detectAndMarkAbruptShutdown();
        } catch (Throwable ignored) {
        }
        if (running.compareAndSet(false, true)) {
            writerThread = new Thread(this::runWriterLoop, "rupeecrm-activity-writer");
            writerThread.setDaemon(true);
            writerThread.start();
        }
        recordLifecycle("ApplicationStartup", "SUCCESS", "Backend Activity recorder initialized");
    }

    @PreDestroy
    public void stop() {
        recordLifecycle("ApplicationShutdown", "SUCCESS", "Backend graceful shutdown initiated");
        running.set(false);
        if (writerThread != null) {
            writerThread.interrupt();
            try {
                writerThread.join(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        drainRemaining();
    }

    public boolean isRecordingEnabled() {
        return recordingEnabled.get();
    }

    public void setRecordingEnabled(boolean enabled) {
        this.recordingEnabled.set(enabled);
    }

    public long getDroppedCount() {
        return droppedCount.get();
    }

    public long getWrittenCount() {
        return writtenCount.get();
    }

    public Path getActivityDir() {
        return activityDir;
    }

    public void record(ActivityEvent event) {
        if (event == null || !recordingEnabled.get()) return;
        try {
            if (event.getEventId() == null || event.getEventId().isBlank()) {
                event.setEventId(ActivityContext.newEventId());
            }
            if (event.getTraceId() == null || event.getTraceId().isBlank()) {
                String tid = ActivityContext.currentTraceId();
                event.setTraceId(tid != null ? tid : ActivityContext.newTraceId());
            }
            long now = event.getTimestampMs() > 0 ? event.getTimestampMs() : System.currentTimeMillis();
            event.setTimestampMs(now);
            if (event.getTimestampIso() == null) {
                event.setTimestampIso(Instant.ofEpochMilli(now).toString());
            }
            if (event.getSource() == null) {
                event.setSource("BACKEND");
            }
            if (event.getThreadName() == null) {
                event.setThreadName(Thread.currentThread().getName());
            }

            ActivityEvent safe = ActivitySanitizer.sanitizeEventCopy(event);
            if (!queue.offer(safe)) {
                // Bounded queue saturation policy: preferentially drop non-error events to preserve failures
                if (isHighPriority(safe)) {
                    ActivityEvent head = queue.peek();
                    if (head != null && !isHighPriority(head)) {
                        queue.poll();
                        droppedCount.incrementAndGet();
                        if (queue.offer(safe)) return;
                    }
                }
                droppedCount.incrementAndGet();
            }
        } catch (Throwable ignored) {
        }
    }

    public void recordLifecycle(String operation, String status, String message) {
        ActivityEvent evt = new ActivityEvent();
        evt.setEventId(ActivityContext.newEventId());
        evt.setTraceId(ActivityContext.newTraceId());
        evt.setSource("BACKEND");
        evt.setCategory("LIFECYCLE");
        evt.setComponent("RupeeCRMBackend");
        evt.setOperation(operation);
        evt.setStatus(status);
        evt.setErrorMessage("FAILURE".equals(status) ? message : null);
        if (message != null) {
            evt.setMetadata(Map.of("message", ActivitySanitizer.sanitizeText(message)));
        }
        record(evt);
    }

    private static boolean isHighPriority(ActivityEvent evt) {
        if (evt == null) return false;
        String st = evt.getStatus();
        return "FAILURE".equals(st) || "ROLLBACK".equals(st) || "INCOMPLETE".equals(st) || "WARNING".equals(st);
    }

    private void runWriterLoop() {
        while (running.get() || !queue.isEmpty()) {
            try {
                ActivityEvent evt = queue.poll(250, TimeUnit.MILLISECONDS);
                if (evt != null) {
                    List<ActivityEvent> batch = new ArrayList<>(32);
                    batch.add(evt);
                    queue.drainTo(batch, 31);
                    writeBatch(batch);
                }
            } catch (InterruptedException e) {
                if (!running.get()) break;
            } catch (Throwable ignored) {
            }
        }
    }

    public void flushSync() {
        drainRemaining();
    }

    private void drainRemaining() {
        try {
            List<ActivityEvent> batch = new ArrayList<>();
            queue.drainTo(batch);
            if (!batch.isEmpty()) {
                writeBatch(batch);
            }
        } catch (Throwable ignored) {
        }
    }

    private void writeBatch(List<ActivityEvent> batch) {
        if (batch == null || batch.isEmpty()) return;
        synchronized (writeLock) {
            try {
                Files.createDirectories(activityDir);
                Path current = activityDir.resolve(CURRENT_FILE);
                if (Files.exists(current) && Files.size(current) >= maxFileBytes) {
                    rotateFiles(current);
                }
                try (BufferedWriter writer = Files.newBufferedWriter(
                        current, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    for (ActivityEvent evt : batch) {
                        writer.write(mapper.writeValueAsString(evt));
                        writer.newLine();
                        writtenCount.incrementAndGet();
                    }
                }
                enforceTotalSizeCap();
            } catch (Throwable ignored) {
                // Diagnostic storage failure must never throw or create recursive logging
            }
        }
    }

    private void rotateFiles(Path current) throws IOException {
        String rotatedName = PREFIX + System.currentTimeMillis() + SUFFIX;
        Files.move(current, activityDir.resolve(rotatedName), StandardCopyOption.REPLACE_EXISTING);
    }

    private void enforceTotalSizeCap() {
        try {
            List<Path> files = listActivityFilesOldestFirst();
            long total = 0L;
            for (Path p : files) {
                total += Files.size(p);
            }
            for (Path p : files) {
                if (total <= maxTotalBytes) break;
                String name = p.getFileName().toString();
                if (CURRENT_FILE.equals(name) || ELECTRON_FILE.equals(name)) continue;
                long sz = Files.size(p);
                if (Files.deleteIfExists(p)) {
                    total -= sz;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void detectAndMarkAbruptShutdown() {
        Path current = activityDir.resolve(CURRENT_FILE);
        if (!Files.exists(current)) return;
        try {
            List<ActivityEvent> tail = readTailEvents(current, 50);
            if (tail.isEmpty()) return;
            boolean cleanShutdownFound = tail.stream()
                    .anyMatch(e -> "ApplicationShutdown".equals(e.getOperation()) && "LIFECYCLE".equals(e.getCategory()));
            if (!cleanShutdownFound) {
                ActivityEvent last = tail.get(tail.size() - 1);
                if (!"ApplicationStartup".equals(last.getOperation())) {
                    ActivityEvent marker = new ActivityEvent();
                    marker.setEventId(ActivityContext.newEventId());
                    marker.setTraceId(last.getTraceId() != null ? last.getTraceId() : ActivityContext.newTraceId());
                    marker.setParentEventId(last.getEventId());
                    marker.setSource("BACKEND");
                    marker.setCategory("LIFECYCLE");
                    marker.setComponent("CrashRecovery");
                    marker.setOperation("IncompleteTraceDetected");
                    marker.setStatus("INCOMPLETE");
                    marker.setIncomplete(true);
                    marker.setErrorMessage("Previous backend session did not record a clean shutdown; trace '"
                            + marker.getTraceId() + "' may be incomplete.");
                    writeBatch(List.of(marker));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private List<Path> listActivityFilesOldestFirst() throws IOException {
        if (!Files.exists(activityDir)) return Collections.emptyList();
        try (var stream = Files.list(activityDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith(PREFIX) && n.endsWith(SUFFIX);
                    })
                    .sorted(Comparator.comparingLong(p -> {
                        try { return Files.getLastModifiedTime(p).toMillis(); }
                        catch (IOException e) { return 0L; }
                    }))
                    .collect(Collectors.toList());
        }
    }

    private List<ActivityEvent> readTailEvents(Path file, int maxLines) {
        List<ActivityEvent> out = new ArrayList<>();
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            int start = Math.max(0, lines.size() - maxLines);
            for (int i = start; i < lines.size(); i++) {
                ActivityEvent evt = parseLineSafely(lines.get(i));
                if (evt != null) out.add(evt);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private ActivityEvent parseLineSafely(String line) {
        if (line == null || line.isBlank()) return null;
        try {
            return mapper.readValue(line.trim(), ActivityEvent.class);
        } catch (Throwable ignored) {
            return null; // Gracefully ignore partially written line after abrupt crash
        }
    }

    public List<ActivityEvent> readRecentEvents(int maxEvents) {
        List<ActivityEvent> all = new ArrayList<>();
        try {
            List<Path> files = listActivityFilesOldestFirst();
            // Read newest files first until we collect enough
            for (int i = files.size() - 1; i >= 0 && all.size() < maxEvents; i--) {
                List<String> lines = Files.readAllLines(files.get(i), StandardCharsets.UTF_8);
                for (int j = lines.size() - 1; j >= 0 && all.size() < maxEvents; j--) {
                    ActivityEvent evt = parseLineSafely(lines.get(j));
                    if (evt != null) all.add(evt);
                }
            }
        } catch (Throwable ignored) {
        }
        all.sort(Comparator.comparingLong(ActivityEvent::getTimestampMs).reversed());
        return all;
    }

    public Map<String, Object> queryEvents(
            String filter,
            String status,
            String search,
            Long sinceMs,
            int page,
            int size) {
        List<ActivityEvent> recent = readRecentEvents(2000);
        String q = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";
        String f = filter != null ? filter.trim().toUpperCase(Locale.ROOT) : "ALL";
        String st = status != null ? status.trim().toUpperCase(Locale.ROOT) : "ALL";

        List<ActivityEvent> filtered = recent.stream().filter(e -> {
            if (sinceMs != null && sinceMs > 0 && e.getTimestampMs() < sinceMs) return false;
            if (!"ALL".equals(st) && !st.equalsIgnoreCase(e.getStatus())) return false;
            if (!matchesFilter(e, f)) return false;
            if (!q.isEmpty() && !matchesSearch(e, q)) return false;
            return true;
        }).collect(Collectors.toList());

        long errorCount = filtered.stream()
                .filter(e -> "FAILURE".equals(e.getStatus()) || "ROLLBACK".equals(e.getStatus()) || "INCOMPLETE".equals(e.getStatus()))
                .count();
        OptionalDouble avgDur = filtered.stream()
                .filter(e -> e.getDurationMs() != null && e.getDurationMs() >= 0)
                .mapToLong(ActivityEvent::getDurationMs)
                .average();

        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(200, size));
        int from = Math.min(safePage * safeSize, filtered.size());
        int to = Math.min(from + safeSize, filtered.size());

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("events", filtered.subList(from, to));
        res.put("totalCount", filtered.size());
        res.put("errorCount", errorCount);
        res.put("avgDurationMs", avgDur.isPresent() ? Math.round(avgDur.getAsDouble()) : 0L);
        res.put("page", safePage);
        res.put("size", safeSize);
        res.put("recordingEnabled", recordingEnabled.get());
        res.put("droppedCount", droppedCount.get());
        res.put("storageBytes", computeTotalStorageBytes());
        return res;
    }

    public List<ActivityEvent> getTraceEvents(String traceId) {
        if (traceId == null || traceId.isBlank()) return Collections.emptyList();
        return readRecentEvents(3000).stream()
                .filter(e -> traceId.equals(e.getTraceId()))
                .sorted(Comparator.comparingLong(ActivityEvent::getTimestampMs))
                .collect(Collectors.toList());
    }

    public long computeTotalStorageBytes() {
        try {
            long total = 0L;
            for (Path p : listActivityFilesOldestFirst()) {
                total += Files.size(p);
            }
            return total;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public void clearAll() {
        synchronized (writeLock) {
            queue.clear();
            try {
                for (Path p : listActivityFilesOldestFirst()) {
                    Files.deleteIfExists(p);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean matchesFilter(ActivityEvent e, String f) {
        if ("ALL".equals(f) || f.isEmpty()) return true;
        return switch (f) {
            case "REQUESTS" -> "REQUEST".equalsIgnoreCase(e.getCategory());
            case "ERRORS" -> "FAILURE".equalsIgnoreCase(e.getStatus())
                    || "ROLLBACK".equalsIgnoreCase(e.getStatus())
                    || "INCOMPLETE".equalsIgnoreCase(e.getStatus());
            case "WARNINGS" -> "WARNING".equalsIgnoreCase(e.getStatus());
            case "BACKGROUND" -> "BACKGROUND".equalsIgnoreCase(e.getCategory());
            case "FRONTEND" -> "FRONTEND".equalsIgnoreCase(e.getSource());
            case "BACKEND" -> "BACKEND".equalsIgnoreCase(e.getSource());
            case "ELECTRON" -> "ELECTRON".equalsIgnoreCase(e.getSource());
            default -> true;
        };
    }

    private static boolean matchesSearch(ActivityEvent e, String q) {
        return contains(e.getOperation(), q)
                || contains(e.getEndpoint(), q)
                || contains(e.getComponent(), q)
                || contains(e.getTraceId(), q)
                || contains(e.getEventId(), q)
                || contains(e.getErrorMessage(), q)
                || contains(e.getExceptionClass(), q);
    }

    private static boolean contains(String val, String q) {
        return val != null && val.toLowerCase(Locale.ROOT).contains(q);
    }
}
