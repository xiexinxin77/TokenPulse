package dev.tokenpulse.anomaly;

import dev.tokenpulse.store.DuckDbConfig;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class AnomalyRepository {

    private final DuckDbConfig duckDb;

    public AnomalyRepository(DuckDbConfig duckDb) {
        this.duckDb = duckDb;
    }

    /**
     * Upserts an anomaly idempotently while preserving an existing {@code dismissed = true} flag.
     * Returns {@code true} if the anomaly is new or escalated in severity and not dismissed.
     */
    public boolean upsertAndShouldNotify(AnomalyRecord record) throws SQLException {
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            String prevSeverity = null;
            boolean prevDismissed = false;
            boolean existed = false;

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT severity, dismissed FROM anomaly WHERE anomaly_id = ?")) {
                ps.setString(1, record.anomalyId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        existed = true;
                        prevSeverity = rs.getString(1);
                        prevDismissed = rs.getBoolean(2);
                    }
                }
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO anomaly (
                        anomaly_id, rule, severity, window_start, window_end,
                        module, model, metric, observed, expected, score, detected_at, dismissed
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false)
                    ON CONFLICT (anomaly_id) DO UPDATE SET
                        severity = EXCLUDED.severity,
                        window_start = EXCLUDED.window_start,
                        window_end = EXCLUDED.window_end,
                        module = EXCLUDED.module,
                        model = EXCLUDED.model,
                        metric = EXCLUDED.metric,
                        observed = EXCLUDED.observed,
                        expected = EXCLUDED.expected,
                        score = EXCLUDED.score,
                        detected_at = EXCLUDED.detected_at
                    """)) {
                ps.setString(1, record.anomalyId());
                ps.setString(2, record.rule());
                ps.setString(3, record.severity());
                setTimestamp(ps, 4, record.windowStart());
                setTimestamp(ps, 5, record.windowEnd());
                setNullableString(ps, 6, record.module());
                setNullableString(ps, 7, record.model());
                setNullableString(ps, 8, record.metric());
                ps.setDouble(9, record.observed());
                ps.setDouble(10, record.expected());
                ps.setDouble(11, record.score());
                setTimestamp(ps, 12, record.detectedAt());
                ps.executeUpdate();
            }

            if (prevDismissed) {
                return false;
            }
            if (!existed) {
                return true;
            }
            return AnomalyRecord.severityRank(record.severity()) > AnomalyRecord.severityRank(prevSeverity);
        }
    }

    public boolean dismiss(String anomalyId) throws SQLException {
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE anomaly SET dismissed = true WHERE anomaly_id = ?")) {
                ps.setString(1, anomalyId);
                return ps.executeUpdate() > 0;
            }
        }
    }

    public void deleteByRuleAndKey(String rule, String modelOrModule, boolean matchModel) throws SQLException {
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            String col = matchModel ? "model" : "module";
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM anomaly WHERE rule = ? AND " + col + " = ?")) {
                ps.setString(1, rule);
                ps.setString(2, modelOrModule);
                ps.executeUpdate();
            }
        }
    }

    public List<AnomalyRecord> findAnomalies(String severity, boolean includeDismissed, int limit) throws SQLException {
        int clamped = Math.max(1, Math.min(limit, 200));
        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder("""
                SELECT anomaly_id, rule, severity, window_start, window_end,
                       module, model, metric, observed, expected, score, detected_at, dismissed
                FROM anomaly
                WHERE 1=1
                """);
        if (!includeDismissed) {
            sb.append(" AND dismissed = false");
        }
        if (severity != null && !severity.isBlank()) {
            sb.append(" AND severity = ?");
            params.add(severity.trim().toLowerCase());
        }
        sb.append("""
                 ORDER BY CASE severity WHEN 'critical' THEN 3 WHEN 'warn' THEN 2 WHEN 'info' THEN 1 ELSE 0 END DESC,
                          detected_at DESC
                 LIMIT ?
                """);
        params.add(clamped);

        List<AnomalyRecord> out = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement(sb.toString())) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AnomalyRecord(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3),
                            readUtcTimestamp(rs, 4),
                            readUtcTimestamp(rs, 5),
                            rs.getString(6),
                            rs.getString(7),
                            rs.getString(8),
                            rs.getDouble(9),
                            rs.getDouble(10),
                            rs.getDouble(11),
                            readUtcTimestamp(rs, 12),
                            rs.getBoolean(13)
                    ));
                }
            }
        }
        return out;
    }

    public Optional<Instant> earliestUsageTimestamp() throws SQLException {
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT MIN(ts) FROM usage_event");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return Optional.ofNullable(readUtcTimestamp(rs, 1));
            }
        }
        return Optional.empty();
    }

    public Optional<Instant> latestUsageTimestamp() throws SQLException {
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT MAX(ts) FROM usage_event");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return Optional.ofNullable(readUtcTimestamp(rs, 1));
            }
        }
        return Optional.empty();
    }

    private static Instant readUtcTimestamp(ResultSet rs, int idx) throws SQLException {
        LocalDateTime ldt = rs.getObject(idx, LocalDateTime.class);
        return ldt == null ? null : ldt.toInstant(ZoneOffset.UTC);
    }

    private static void setTimestamp(PreparedStatement ps, int idx, Instant instant) throws SQLException {
        if (instant == null) {
            ps.setNull(idx, Types.TIMESTAMP);
        } else {
            ps.setObject(idx, LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
        }
    }

    private static void setNullableString(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }
}
