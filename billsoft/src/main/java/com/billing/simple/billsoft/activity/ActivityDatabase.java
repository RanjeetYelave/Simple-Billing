package com.billing.simple.billsoft.activity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

/**
 * Dedicated local H2 database for Activity diagnostics, completely isolated from the business H2 database.
 * Uses indexed queries and batched inserts; never participates in business transactions.
 */
public class ActivityDatabase {

    private static final int DEFAULT_MAX_ROWS = 50_000;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Path dbDir;
    private HikariDataSource dataSource;
    private volatile boolean available = false;
    private volatile String lastError = null;
    private int maxRows = DEFAULT_MAX_ROWS;

    public ActivityDatabase(Path activityDir) {
        this.dbDir = activityDir;
    }

    public void setMaxRowsForTesting(int maxRows) {
        this.maxRows = Math.max(10, maxRows);
    }

    public synchronized boolean init() {
        try {
            Files.createDirectories(dbDir);
            Path dbBase = dbDir.resolve("activity_db").toAbsolutePath();
            HikariConfig cfg = new HikariConfig();
            cfg.setPoolName("rupeecrm-activity-db");
            cfg.setDriverClassName("org.h2.Driver");
            cfg.setJdbcUrl("jdbc:h2:file:" + dbBase + ";DB_CLOSE_DELAY=-1");
            cfg.setUsername("sa");
            cfg.setPassword("");
            cfg.setMaximumPoolSize(2);
            cfg.setMinimumIdle(1);
            HikariDataSource ds = new HikariDataSource(cfg);
            try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
                st.execute("""
                    CREATE TABLE IF NOT EXISTS activity_events (
                        seq BIGINT PRIMARY KEY,
                        event_id VARCHAR(64) NOT NULL,
                        trace_id VARCHAR(64) NOT NULL,
                        parent_event_id VARCHAR(64),
                        group_id VARCHAR(64),
                        operation_group VARCHAR(128),
                        timestamp_ms BIGINT NOT NULL,
                        timestamp_iso VARCHAR(48),
                        source VARCHAR(24),
                        category VARCHAR(32),
                        component VARCHAR(128),
                        operation VARCHAR(256),
                        method VARCHAR(16),
                        endpoint VARCHAR(512),
                        status VARCHAR(24),
                        http_status INT,
                        duration_ms BIGINT,
                        error_message VARCHAR(2048),
                        payload_json CLOB
                    )
                    """);
                st.execute("CREATE INDEX IF NOT EXISTS idx_act_ts_seq ON activity_events(timestamp_ms DESC, seq DESC)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_act_trace ON activity_events(trace_id)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_act_status ON activity_events(status)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_act_comp ON activity_events(component)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_act_group ON activity_events(group_id)");
            }
            this.dataSource = ds;
            this.available = true;
            this.lastError = null;
            return true;
        } catch (Throwable ex) {
            this.available = false;
            this.lastError = ex.getMessage();
            return false;
        }
    }

    public boolean isAvailable() {
        return available && dataSource != null;
    }

    public String getLastError() {
        return lastError;
    }

    public long getMaxSequence() {
        if (!isAvailable()) return 0L;
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(seq), 0) FROM activity_events")) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (Throwable ex) {
            return 0L;
        }
    }

    public boolean insertBatch(List<ActivityEvent> batch) {
        if (!isAvailable() || batch == null || batch.isEmpty()) return false;
        String sql = """
            MERGE INTO activity_events (
                seq, event_id, trace_id, parent_event_id, group_id, operation_group,
                timestamp_ms, timestamp_iso, source, category, component, operation,
                method, endpoint, status, http_status, duration_ms, error_message, payload_json
            ) KEY(seq) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            conn.setAutoCommit(false);
            for (ActivityEvent e : batch) {
                ps.setLong(1, e.getSequence());
                ps.setString(2, trunc(e.getEventId(), 64));
                ps.setString(3, trunc(e.getTraceId(), 64));
                ps.setString(4, trunc(e.getParentEventId(), 64));
                ps.setString(5, trunc(e.getGroupId(), 64));
                ps.setString(6, trunc(e.getOperationGroup(), 128));
                ps.setLong(7, e.getTimestampMs());
                ps.setString(8, trunc(e.getTimestampIso(), 48));
                ps.setString(9, trunc(e.getSource(), 24));
                ps.setString(10, trunc(e.getCategory(), 32));
                ps.setString(11, trunc(e.getComponent(), 128));
                ps.setString(12, trunc(e.getOperation(), 256));
                ps.setString(13, trunc(e.getMethod(), 16));
                ps.setString(14, trunc(e.getEndpoint(), 512));
                ps.setString(15, trunc(e.getStatus(), 24));
                if (e.getHttpStatus() != null) ps.setInt(16, e.getHttpStatus()); else ps.setNull(16, Types.INTEGER);
                if (e.getDurationMs() != null) ps.setLong(17, e.getDurationMs()); else ps.setNull(17, Types.BIGINT);
                ps.setString(18, trunc(e.getErrorMessage(), 2048));
                ps.setString(19, mapper.writeValueAsString(e));
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
            enforceRetention(conn);
            available = true;
            lastError = null;
            return true;
        } catch (Throwable ex) {
            available = false;
            lastError = ex.getMessage();
            return false;
        }
    }

    private void enforceRetention(Connection conn) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM activity_events")) {
            if (rs.next()) {
                long count = rs.getLong(1);
                if (count > maxRows) {
                    long toDelete = count - maxRows;
                    // Preferentially keep recent error/crash records by pruning oldest non-error rows first
                    try (PreparedStatement del = conn.prepareStatement(
                            "DELETE FROM activity_events WHERE seq IN (" +
                                    "SELECT seq FROM activity_events ORDER BY " +
                                    "CASE WHEN status IN ('FAILURE','ROLLBACK','INCOMPLETE') THEN 1 ELSE 0 END ASC, " +
                                    "timestamp_ms ASC, seq ASC LIMIT ?)")) {
                        del.setLong(1, toDelete);
                        del.executeUpdate();
                        conn.commit();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public Map<String, Object> queryEvents(
            String filter, String status, String search, Long sinceMs, Long afterSeq, int page, int size) {
        if (!isAvailable()) return null;
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (sinceMs != null && sinceMs > 0) {
            where.append(" AND timestamp_ms >= ?");
            params.add(sinceMs);
        }
        if (afterSeq != null && afterSeq > 0) {
            where.append(" AND seq > ?");
            params.add(afterSeq);
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            where.append(" AND UPPER(status) = ?");
            params.add(status.trim().toUpperCase(Locale.ROOT));
        }
        String f = filter != null ? filter.trim().toUpperCase(Locale.ROOT) : "ALL";
        switch (f) {
            case "REQUESTS" -> where.append(" AND UPPER(category) = 'REQUEST'");
            case "ERRORS" -> where.append(" AND UPPER(status) IN ('FAILURE','ROLLBACK','INCOMPLETE')");
            case "WARNINGS" -> where.append(" AND UPPER(status) = 'WARNING'");
            case "BACKGROUND" -> where.append(" AND UPPER(category) = 'BACKGROUND'");
            case "FRONTEND" -> where.append(" AND UPPER(source) = 'FRONTEND'");
            case "BACKEND" -> where.append(" AND UPPER(source) = 'BACKEND'");
            case "ELECTRON" -> where.append(" AND UPPER(source) = 'ELECTRON'");
            default -> {}
        }
        if (search != null && !search.isBlank()) {
            String like = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(operation) LIKE ? OR LOWER(endpoint) LIKE ? OR LOWER(component) LIKE ? " +
                    "OR LOWER(trace_id) LIKE ? OR LOWER(event_id) LIKE ? OR LOWER(error_message) LIKE ?)");
            for (int i = 0; i < 6; i++) params.add(like);
        }

        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(200, size));

        try (Connection conn = dataSource.getConnection()) {
            long totalCount = 0L;
            long errorCount = 0L;
            long avgDurationMs = 0L;
            long latestSeq = 0L;

            String aggSql = "SELECT COUNT(*), " +
                    "COALESCE(SUM(CASE WHEN UPPER(status) IN ('FAILURE','ROLLBACK','INCOMPLETE') THEN 1 ELSE 0 END), 0), " +
                    "COALESCE(ROUND(AVG(CASE WHEN duration_ms >= 0 THEN duration_ms END)), 0), " +
                    "COALESCE(MAX(seq), 0) FROM activity_events" + where;
            try (PreparedStatement ps = conn.prepareStatement(aggSql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        totalCount = rs.getLong(1);
                        errorCount = rs.getLong(2);
                        avgDurationMs = rs.getLong(3);
                        latestSeq = rs.getLong(4);
                    }
                }
            }

            List<ActivityEvent> events = new ArrayList<>();
            String pageSql = "SELECT payload_json FROM activity_events" + where +
                    " ORDER BY timestamp_ms DESC, seq DESC LIMIT ? OFFSET ?";
            try (PreparedStatement ps = conn.prepareStatement(pageSql)) {
                List<Object> pageParams = new ArrayList<>(params);
                pageParams.add(safeSize);
                pageParams.add((long) safePage * safeSize);
                bind(ps, pageParams);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String json = rs.getString(1);
                        if (json != null) {
                            events.add(mapper.readValue(json, ActivityEvent.class));
                        }
                    }
                }
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("events", events);
            res.put("totalCount", totalCount);
            res.put("errorCount", errorCount);
            res.put("avgDurationMs", avgDurationMs);
            res.put("latestSeq", latestSeq);
            res.put("page", safePage);
            res.put("size", safeSize);
            return res;
        } catch (Throwable ex) {
            available = false;
            lastError = ex.getMessage();
            return null;
        }
    }

    public List<ActivityEvent> getTraceEvents(String traceId) {
        if (!isAvailable() || traceId == null || traceId.isBlank()) return null;
        List<ActivityEvent> out = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT payload_json FROM activity_events WHERE trace_id = ? ORDER BY timestamp_ms ASC, seq ASC")) {
            ps.setString(1, traceId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String json = rs.getString(1);
                    if (json != null) out.add(mapper.readValue(json, ActivityEvent.class));
                }
            }
            return out;
        } catch (Throwable ex) {
            return null;
        }
    }

    public List<ActivityEvent> readRecentEvents(int maxEvents) {
        if (!isAvailable()) return null;
        List<ActivityEvent> out = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT payload_json FROM activity_events ORDER BY timestamp_ms DESC, seq DESC LIMIT ?")) {
            ps.setInt(1, Math.max(1, maxEvents));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String json = rs.getString(1);
                    if (json != null) out.add(mapper.readValue(json, ActivityEvent.class));
                }
            }
            return out;
        } catch (Throwable ex) {
            return null;
        }
    }

    public List<ActivityEvent> findLastEvents(int limit) {
        return readRecentEvents(limit);
    }

    public void clearAll() {
        if (!isAvailable()) return;
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement()) {
            st.execute("TRUNCATE TABLE activity_events");
            conn.commit();
        } catch (Throwable ignored) {
        }
    }

    public void shutdown() {
        if (dataSource != null) {
            try (Connection conn = dataSource.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("SHUTDOWN");
            } catch (Throwable ignored) {
            }
            try {
                dataSource.close();
            } catch (Throwable ignored) {
            }
            available = false;
        }
    }

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static String trunc(String val, int max) {
        if (val == null) return null;
        return val.length() <= max ? val : val.substring(0, max);
    }
}
