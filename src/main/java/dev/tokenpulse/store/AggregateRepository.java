package dev.tokenpulse.store;

import dev.tokenpulse.api.QueryFilter;
import dev.tokenpulse.config.TokenPulseProperties;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Repository
public class AggregateRepository {

    private final DuckDbConfig duckDb;

    public AggregateRepository(DuckDbConfig duckDb) {
        this.duckDb = duckDb;
    }

    public Map<String, Object> fetchMeta() throws SQLException {
        List<String> modules = new ArrayList<>();
        List<String> models = new ArrayList<>();
        List<String> projects = new ArrayList<>();
        Instant earliest = null;
        Instant latest = null;

        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT DISTINCT module FROM agg_hourly ORDER BY module")) {
                while (rs.next()) {
                    modules.add(rs.getString(1));
                }
            }
            try (ResultSet rs = stmt.executeQuery("SELECT DISTINCT model FROM agg_hourly ORDER BY model")) {
                while (rs.next()) {
                    models.add(rs.getString(1));
                }
            }
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT DISTINCT project FROM agg_hourly WHERE project <> '' ORDER BY project")) {
                while (rs.next()) {
                    projects.add(rs.getString(1));
                }
            }
            try (ResultSet rs = stmt.executeQuery("SELECT MIN(ts), MAX(ts) FROM usage_event")) {
                if (rs.next()) {
                    earliest = SourceFileRepository.readUtcTimestamp(rs, 1);
                    latest = SourceFileRepository.readUtcTimestamp(rs, 2);
                }
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("modules", modules);
        res.put("models", models);
        res.put("projects", projects);
        res.put("earliestTs", formatBeijing(earliest));
        res.put("latestTs", formatBeijing(latest));
        res.put("timezone", TokenPulseProperties.BEIJING_TIMEZONE_ID);
        return res;
    }

    public OverviewTotals fetchOverviewTotals(QueryFilter filter) throws SQLException {
        boolean hourly = filter.canUseHourlyAggregate();
        List<Object> params = new ArrayList<>();
        String sql;
        if (hourly) {
            StringBuilder sb = new StringBuilder("""
                    SELECT COALESCE(SUM(requests), 0),
                           COALESCE(SUM(input_uncached), 0),
                           COALESCE(SUM(cache_read), 0),
                           COALESCE(SUM(cache_write), 0),
                           COALESCE(SUM(output), 0),
                           COALESCE(SUM(thinking), 0),
                           COALESCE(SUM(cost_usd), 0),
                           COALESCE(SUM(unpriced_requests), 0)
                    FROM agg_hourly
                    WHERE 1=1
                    """);
            appendHourlyFilter(sb, params, filter);
            sql = sb.toString();
        } else {
            StringBuilder sb = new StringBuilder("""
                    SELECT COUNT(*),
                           COALESCE(SUM(input_uncached), 0),
                           COALESCE(SUM(cache_read), 0),
                           COALESCE(SUM(cache_write), 0),
                           COALESCE(SUM(output), 0),
                           COALESCE(SUM(COALESCE(thinking, 0)), 0),
                           COALESCE(SUM(COALESCE(cost_usd, 0)), 0),
                           COALESCE(SUM(CASE WHEN cost_source = 'unpriced' THEN 1 ELSE 0 END), 0)
                    FROM usage_event
                    WHERE 1=1
                    """);
            appendEventFilter(sb, params, filter);
            sql = sb.toString();
        }

        long requests = 0;
        long inputUncached = 0;
        long cacheRead = 0;
        long cacheWrite = 0;
        long output = 0;
        long thinking = 0;
        BigDecimal costUsd = BigDecimal.ZERO;
        long unpricedRequests = 0;
        long sessions = 0;

        try (Connection conn = duckDb.openReadConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bindParams(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        requests = rs.getLong(1);
                        inputUncached = rs.getLong(2);
                        cacheRead = rs.getLong(3);
                        cacheWrite = rs.getLong(4);
                        output = rs.getLong(5);
                        thinking = rs.getLong(6);
                        costUsd = rs.getBigDecimal(7) != null ? rs.getBigDecimal(7) : BigDecimal.ZERO;
                        unpricedRequests = rs.getLong(8);
                    }
                }
            }

            List<Object> sesParams = new ArrayList<>();
            StringBuilder sesSql = new StringBuilder(
                    "SELECT COUNT(DISTINCT module || ':' || session_id) FROM usage_event WHERE 1=1");
            appendEventFilter(sesSql, sesParams, filter);
            try (PreparedStatement ps = conn.prepareStatement(sesSql.toString())) {
                bindParams(ps, sesParams);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        sessions = rs.getLong(1);
                    }
                }
            }
        }

        return new OverviewTotals(
                requests, inputUncached, cacheRead, cacheWrite, output, thinking,
                costUsd.setScale(8, RoundingMode.HALF_UP), unpricedRequests, sessions);
    }

    public List<Map<String, Object>> fetchTimeseries(
            QueryFilter filter, String metric, String bucket, String stackBy) throws SQLException {
        String normalizedBucket = normalizeBucket(bucket, filter);
        String normalizedMetric = normalizeMetric(metric);
        String normalizedStack = normalizeStackBy(stackBy);

        boolean hourly = filter.canUseHourlyAggregate();
        String timeCol = hourly ? "hour" : "ts";
        String bucketExpr = "day".equals(normalizedBucket)
                ? "date_trunc('day', " + timeCol + " + INTERVAL 8 HOUR) - INTERVAL 8 HOUR"
                : "date_trunc('hour', " + timeCol + ")";

        String stackExpr = switch (normalizedStack) {
            case "model" -> "model";
            case "module" -> "module";
            default -> null;
        };

        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT ").append(bucketExpr).append(" AS bucket_ts, ");
        if (stackExpr != null) {
            sb.append(stackExpr).append(" AS series_key, ");
        } else {
            sb.append("'' AS series_key, ");
        }

        if (hourly) {
            sb.append("""
                    COALESCE(SUM(requests), 0),
                    COALESCE(SUM(input_uncached), 0),
                    COALESCE(SUM(cache_read), 0),
                    COALESCE(SUM(cache_write), 0),
                    COALESCE(SUM(output), 0),
                    COALESCE(SUM(cost_usd), 0)
                    FROM agg_hourly
                    WHERE 1=1
                    """);
            appendHourlyFilter(sb, params, filter);
        } else {
            sb.append("""
                    COUNT(*),
                    COALESCE(SUM(input_uncached), 0),
                    COALESCE(SUM(cache_read), 0),
                    COALESCE(SUM(cache_write), 0),
                    COALESCE(SUM(output), 0),
                    COALESCE(SUM(COALESCE(cost_usd, 0)), 0)
                    FROM usage_event
                    WHERE 1=1
                    """);
            appendEventFilter(sb, params, filter);
        }
        sb.append(" GROUP BY 1, 2 ORDER BY 1 ASC, 2 ASC");

        Map<Instant, BucketAccumulator> byBucket = new LinkedHashMap<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement(sb.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Instant bucketTs = SourceFileRepository.readUtcTimestamp(rs, 1);
                    String seriesKey = rs.getString(2);
                    long reqs = rs.getLong(3);
                    long inUncached = rs.getLong(4);
                    long cr = rs.getLong(5);
                    long cw = rs.getLong(6);
                    long out = rs.getLong(7);
                    BigDecimal cost = rs.getBigDecimal(8) != null ? rs.getBigDecimal(8) : BigDecimal.ZERO;

                    BucketAccumulator acc = byBucket.computeIfAbsent(bucketTs, BucketAccumulator::new);
                    acc.requests += reqs;
                    acc.inputUncached += inUncached;
                    acc.cacheRead += cr;
                    acc.cacheWrite += cw;
                    acc.output += out;
                    acc.costUsd = acc.costUsd.add(cost);
                    if (stackExpr != null) {
                        double val = switch (normalizedMetric) {
                            case "cost" -> cost.doubleValue();
                            case "requests" -> (double) reqs;
                            case "cachehitrate" -> computeCacheHitRate(inUncached, cr, cw);
                            default -> (double) (inUncached + cr + cw + out);
                        };
                        acc.series.put(seriesKey, val);
                    }
                }
            }
        }

        List<Map<String, Object>> out = new ArrayList<>(byBucket.size());
        for (BucketAccumulator acc : byBucket.values()) {
            long totalTokens = acc.inputUncached + acc.cacheRead + acc.cacheWrite + acc.output;
            double hitRate = computeCacheHitRate(acc.inputUncached, acc.cacheRead, acc.cacheWrite);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("ts", formatBeijing(acc.ts));
            point.put("requests", acc.requests);
            point.put("totalTokens", totalTokens);
            point.put("inputUncached", acc.inputUncached);
            point.put("cacheRead", acc.cacheRead);
            point.put("cacheWrite", acc.cacheWrite);
            point.put("output", acc.output);
            point.put("costUsd", acc.costUsd.setScale(6, RoundingMode.HALF_UP));
            point.put("cacheHitRate", hitRate);
            if (stackExpr != null) {
                point.put("series", acc.series);
            }
            out.add(point);
        }
        return out;
    }

    public Map<String, Object> fetchBreakdown(
            QueryFilter filter, String dim, String metric, int limit) throws SQLException {
        String normalizedDim = normalizeDim(dim);
        String normalizedMetric = normalizeBreakdownMetric(metric);
        int clampedLimit = Math.max(1, Math.min(limit, 100));
        boolean hourly = filter.canUseHourlyAggregate();

        String dimCol = switch (normalizedDim) {
            case "module" -> "module";
            case "project" -> hourly ? "project" : "COALESCE(project, '')";
            default -> "model";
        };
        String orderCol = switch (normalizedMetric) {
            case "cost" -> "cost_usd DESC";
            case "requests" -> "requests DESC";
            default -> "total_tokens DESC";
        };

        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT ").append(dimCol).append(" AS dim_key, ");
        if (hourly) {
            sb.append("""
                    COALESCE(SUM(requests), 0) AS requests,
                    COALESCE(SUM(input_uncached), 0) AS input_uncached,
                    COALESCE(SUM(cache_read), 0) AS cache_read,
                    COALESCE(SUM(cache_write), 0) AS cache_write,
                    COALESCE(SUM(output), 0) AS output,
                    COALESCE(SUM(input_uncached + cache_read + cache_write + output), 0) AS total_tokens,
                    COALESCE(SUM(cost_usd), 0) AS cost_usd,
                    COALESCE(SUM(unpriced_requests), 0) AS unpriced_requests
                    FROM agg_hourly
                    WHERE 1=1
                    """);
            appendHourlyFilter(sb, params, filter);
        } else {
            sb.append("""
                    COUNT(*) AS requests,
                    COALESCE(SUM(input_uncached), 0) AS input_uncached,
                    COALESCE(SUM(cache_read), 0) AS cache_read,
                    COALESCE(SUM(cache_write), 0) AS cache_write,
                    COALESCE(SUM(output), 0) AS output,
                    COALESCE(SUM(input_uncached + cache_read + cache_write + output), 0) AS total_tokens,
                    COALESCE(SUM(COALESCE(cost_usd, 0)), 0) AS cost_usd,
                    COALESCE(SUM(CASE WHEN cost_source = 'unpriced' THEN 1 ELSE 0 END), 0) AS unpriced_requests
                    FROM usage_event
                    WHERE 1=1
                    """);
            appendEventFilter(sb, params, filter);
        }
        sb.append(" GROUP BY 1 ORDER BY ").append(orderCol).append(" LIMIT ?");
        params.add(clampedLimit);

        List<Map<String, Object>> items = new ArrayList<>();
        double metricSum = 0.0;
        long totalTokensAll = 0L;
        BigDecimal totalCostAll = BigDecimal.ZERO;

        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement(sb.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String rawKey = rs.getString(1);
                    String displayKey = ("project".equals(normalizedDim) && (rawKey == null || rawKey.isEmpty()))
                            ? "未归属"
                            : rawKey;
                    long reqs = rs.getLong(2);
                    long inUncached = rs.getLong(3);
                    long cr = rs.getLong(4);
                    long cw = rs.getLong(5);
                    long out = rs.getLong(6);
                    long totTok = rs.getLong(7);
                    BigDecimal cost = rs.getBigDecimal(8) != null ? rs.getBigDecimal(8) : BigDecimal.ZERO;
                    long unpriced = rs.getLong(9);

                    double metricVal = switch (normalizedMetric) {
                        case "cost" -> cost.doubleValue();
                        case "requests" -> (double) reqs;
                        default -> (double) totTok;
                    };
                    metricSum += metricVal;
                    totalTokensAll += totTok;
                    totalCostAll = totalCostAll.add(cost);

                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("key", displayKey);
                    row.put("requests", reqs);
                    row.put("inputUncached", inUncached);
                    row.put("cacheRead", cr);
                    row.put("cacheWrite", cw);
                    row.put("output", out);
                    row.put("totalTokens", totTok);
                    row.put("costUsd", cost.setScale(6, RoundingMode.HALF_UP));
                    row.put("unpricedRequests", unpriced);
                    row.put("value", metricVal);
                    items.add(row);
                }
            }
        }

        for (Map<String, Object> row : items) {
            double v = ((Number) row.get("value")).doubleValue();
            row.put("share", metricSum > 0 ? round4(v / metricSum) : 0.0);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dim", normalizedDim);
        result.put("metric", normalizedMetric);
        result.put("totalTokens", totalTokensAll);
        result.put("totalCostUsd", totalCostAll.setScale(6, RoundingMode.HALF_UP));
        result.put("items", items);
        return result;
    }

    public Map<String, Object> fetchHeatmap(QueryFilter filter, String metric, String agg) throws SQLException {
        String normalizedMetric = normalizeBreakdownMetric(metric);
        String normalizedAgg = "avg".equalsIgnoreCase(agg) ? "avg" : "sum";
        boolean hourly = filter.canUseHourlyAggregate();
        String timeCol = hourly ? "hour" : "ts";
        String valExpr = switch (normalizedMetric) {
            case "cost" -> hourly ? "SUM(cost_usd)" : "SUM(COALESCE(cost_usd, 0))";
            case "requests" -> hourly ? "SUM(requests)" : "COUNT(*)";
            default -> "SUM(input_uncached + cache_read + cache_write + output)";
        };
        String outerAgg = "avg".equals(normalizedAgg) ? "AVG(slot_val)" : "SUM(slot_val)";

        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("WITH hourly_slots AS (")
                .append("SELECT date_trunc('hour', ").append(timeCol).append(" + INTERVAL 8 HOUR) AS bjt_hour, ")
                .append(valExpr).append(" AS slot_val ")
                .append("FROM ").append(hourly ? "agg_hourly" : "usage_event")
                .append(" WHERE 1=1");
        if (hourly) {
            appendHourlyFilter(sb, params, filter);
        } else {
            appendEventFilter(sb, params, filter);
        }
        sb.append(" GROUP BY 1) ")
                .append("SELECT isodow(bjt_hour) AS dow, extract('hour' FROM bjt_hour) AS hr, ")
                .append(outerAgg).append(" AS val ")
                .append("FROM hourly_slots GROUP BY 1, 2 ORDER BY 1, 2");

        double[][] matrix = new double[7][24];
        double maxVal = 0.0;
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement(sb.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int dow = rs.getInt(1); // 1=Mon .. 7=Sun
                    int hr = rs.getInt(2);  // 0 .. 23
                    double val = rs.getDouble(3);
                    if (dow >= 1 && dow <= 7 && hr >= 0 && hr <= 23) {
                        matrix[dow - 1][hr] = val;
                        if (val > maxVal) {
                            maxVal = val;
                        }
                    }
                }
            }
        }

        List<Map<String, Object>> cells = new ArrayList<>(168);
        for (int d = 0; d < 7; d++) {
            for (int h = 0; h < 24; h++) {
                cells.add(Map.of("dayOfWeek", d + 1, "hour", h, "value", matrix[d][h]));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("metric", normalizedMetric);
        result.put("agg", normalizedAgg);
        result.put("max", maxVal);
        result.put("cells", cells);
        return result;
    }

    public Map<String, Object> fetchRequests(
            QueryFilter filter,
            String sort,
            String order,
            String cursor,
            int limit,
            String sessionId,
            String q) throws SQLException {
        int clampedLimit = Math.max(1, Math.min(limit, 500));
        boolean asc = "asc".equalsIgnoreCase(order);
        String sortKey = sort == null ? "ts" : sort.trim().toLowerCase(Locale.ROOT);
        String sortExpr = switch (sortKey) {
            case "tokens" -> "(input_uncached + cache_read + cache_write + output)";
            case "cost" -> "COALESCE(cost_usd, 0)";
            case "output" -> "output";
            case "latency" -> "COALESCE(latency_ms, -1)";
            case "ts" -> "ts";
            default -> throw new IllegalArgumentException("Invalid sort field: " + sort);
        };

        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder("""
                SELECT event_id, ts, module, project, session_id, model, request_model,
                       is_subagent, input_uncached, cache_read, cache_write, cache_write_1h,
                       output, thinking, latency_ms, first_token_ms, status_code,
                       cost_usd, cost_source, price_rule
                FROM usage_event
                WHERE 1=1
                """);
        appendEventFilter(sb, params, filter);

        if (sessionId != null && !sessionId.isBlank()) {
            sb.append(" AND session_id = ?");
            params.add(sessionId.trim());
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
            sb.append("""
                     AND (LOWER(event_id) LIKE ? OR LOWER(session_id) LIKE ?
                          OR LOWER(model) LIKE ? OR LOWER(COALESCE(project, '')) LIKE ?)
                    """);
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }

        // Cursor pagination for default ts sort (Section 10 & 12)
        int offsetFallback = 0;
        if (cursor != null && !cursor.isBlank()) {
            if ("ts".equals(sortKey)) {
                CursorToken tok = decodeTsCursor(cursor);
                String op = asc ? ">" : "<";
                sb.append(" AND (ts ").append(op).append(" ? OR (ts = ? AND event_id ").append(op).append(" ?))");
                LocalDateTime utc = LocalDateTime.ofInstant(tok.ts(), ZoneOffset.UTC);
                params.add(utc);
                params.add(utc);
                params.add(tok.eventId());
            } else {
                offsetFallback = decodeOffsetCursor(cursor);
            }
        }

        String dir = asc ? "ASC" : "DESC";
        sb.append(" ORDER BY ").append(sortExpr).append(' ').append(dir)
                .append(", event_id ").append(dir)
                .append(" LIMIT ?");
        params.add(clampedLimit + 1);
        if (offsetFallback > 0) {
            sb.append(" OFFSET ?");
            params.add(offsetFallback);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        Instant lastTs = null;
        String lastEventId = null;
        boolean hasMore = false;

        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement(sb.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (items.size() == clampedLimit) {
                        hasMore = true;
                        break;
                    }
                    String eventId = rs.getString(1);
                    Instant ts = SourceFileRepository.readUtcTimestamp(rs, 2);
                    lastTs = ts;
                    lastEventId = eventId;
                    items.add(mapRequestRow(rs, eventId, ts));
                }
            }
        }

        String nextCursor = null;
        if (hasMore && lastEventId != null) {
            nextCursor = "ts".equals(sortKey) && lastTs != null
                    ? encodeTsCursor(lastTs, lastEventId)
                    : encodeOffsetCursor(offsetFallback + clampedLimit);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", items);
        res.put("nextCursor", nextCursor);
        res.put("hasMore", hasMore);
        return res;
    }

    public Optional<RequestDetail> fetchRequestDetail(String eventId) throws SQLException {
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT u.event_id, u.ts, u.module, u.project, u.cwd, u.git_branch,
                            u.session_id, u.model, u.request_model, u.is_subagent,
                            u.input_uncached, u.cache_read, u.cache_write, u.cache_write_1h,
                            u.output, u.thinking, u.latency_ms, u.first_token_ms, u.status_code,
                            u.cost_usd, u.cost_source, u.price_rule,
                            u.file_id, u.byte_offset, u.line_no, u.line_len,
                            f.path, f.kind
                     FROM usage_event u
                     LEFT JOIN source_file f ON u.file_id = f.file_id
                     WHERE u.event_id = ?
                     """)) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Instant ts = SourceFileRepository.readUtcTimestamp(rs, 2);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("eventId", rs.getString(1));
                body.put("ts", formatBeijing(ts));
                body.put("module", rs.getString(3));
                body.put("project", rs.getString(4));
                body.put("cwd", rs.getString(5));
                body.put("gitBranch", rs.getString(6));
                body.put("sessionId", rs.getString(7));
                body.put("model", rs.getString(8));
                body.put("requestModel", rs.getString(9));
                body.put("isSubagent", rs.getBoolean(10));
                long inU = rs.getLong(11);
                long cr = rs.getLong(12);
                long cw = rs.getLong(13);
                long out = rs.getLong(15);
                body.put("inputUncached", inU);
                body.put("cacheRead", cr);
                body.put("cacheWrite", cw);
                body.put("cacheWrite1h", rs.getObject(14));
                body.put("output", out);
                body.put("thinking", rs.getObject(16));
                body.put("totalTokens", inU + cr + cw + out);
                body.put("latencyMs", rs.getObject(17));
                body.put("firstTokenMs", rs.getObject(18));
                body.put("statusCode", rs.getObject(19));
                body.put("costUsd", rs.getBigDecimal(20));
                body.put("costSource", rs.getString(21));
                body.put("priceRule", rs.getString(22));
                body.put("filePath", rs.getString(27));
                body.put("fileKind", rs.getString(28));
                body.put("lineNo", rs.getLong(25));
                body.put("byteOffset", rs.getLong(24));
                body.put("lineLen", rs.getInt(26));

                return Optional.of(new RequestDetail(
                        body,
                        rs.getString(27),
                        rs.getString(28),
                        rs.getLong(24),
                        rs.getLong(25),
                        rs.getInt(26)));
            }
        }
    }

    public List<Map<String, Object>> fetchSessions(
            QueryFilter filter, String sort, String order, int limit) throws SQLException {
        int clampedLimit = Math.max(1, Math.min(limit, 200));
        boolean asc = "asc".equalsIgnoreCase(order);
        String sortKey = sort == null ? "lastTs" : sort.trim();
        String orderCol = switch (sortKey) {
            case "tokens", "totalTokens" -> "total_tokens";
            case "cost", "costUsd" -> "COALESCE(cost_usd, 0)";
            case "requests" -> "requests";
            default -> "last_ts";
        };

        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder("""
                SELECT module, session_id, project, first_ts, last_ts,
                       requests, total_tokens, cost_usd, models
                FROM session_summary
                WHERE last_ts >= ? AND first_ts < ?
                """);
        params.add(LocalDateTime.ofInstant(filter.from(), ZoneOffset.UTC));
        params.add(LocalDateTime.ofInstant(filter.to(), ZoneOffset.UTC));

        if (!filter.modules().isEmpty()) {
            appendInClause(sb, params, "module", filter.modules());
        }
        if (!filter.projects().isEmpty()) {
            appendProjectFilter(sb, params, filter.projects(), false);
        }
        sb.append(" ORDER BY ").append(orderCol).append(asc ? " ASC" : " DESC").append(" LIMIT ?");
        params.add(clampedLimit);

        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement(sb.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("module", rs.getString(1));
                    row.put("sessionId", rs.getString(2));
                    row.put("project", rs.getString(3));
                    row.put("firstTs", formatBeijing(SourceFileRepository.readUtcTimestamp(rs, 4)));
                    row.put("lastTs", formatBeijing(SourceFileRepository.readUtcTimestamp(rs, 5)));
                    row.put("requests", rs.getLong(6));
                    row.put("totalTokens", rs.getLong(7));
                    row.put("costUsd", rs.getBigDecimal(8));
                    row.put("models", readStringArray(rs, 9));
                    items.add(row);
                }
            }
        }
        return items;
    }

    public List<Map<String, Object>> fetchSessionTimeline(String module, String sessionId) throws SQLException {
        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT event_id, ts, module, project, session_id, model, request_model,
                            is_subagent, input_uncached, cache_read, cache_write, cache_write_1h,
                            output, thinking, latency_ms, first_token_ms, status_code,
                            cost_usd, cost_source, price_rule
                     FROM usage_event
                     WHERE module = ? AND session_id = ?
                     ORDER BY ts ASC, event_id ASC
                     """)) {
            ps.setString(1, module);
            ps.setString(2, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String eventId = rs.getString(1);
                    Instant ts = SourceFileRepository.readUtcTimestamp(rs, 2);
                    items.add(mapRequestRow(rs, eventId, ts));
                }
            }
        }
        return items;
    }

    public List<Map<String, Object>> fetchSourcesSummary() throws SQLException {
        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT module,
                            COUNT(*) AS total_files,
                            SUM(CASE WHEN status = 'active' THEN 1 ELSE 0 END) AS active_files,
                            SUM(CASE WHEN status = 'done' THEN 1 ELSE 0 END) AS done_files,
                            SUM(CASE WHEN status = 'missing' THEN 1 ELSE 0 END) AS missing_files,
                            SUM(CASE WHEN status = 'error' THEN 1 ELSE 0 END) AS error_files,
                            COALESCE(SUM(events), 0) AS parsed_events,
                            COALESCE(SUM(skipped), 0) AS skipped_lines,
                            COALESCE(SUM(parse_errors), 0) AS parse_errors,
                            MAX(last_ingested) AS last_ingested
                     FROM source_file
                     GROUP BY module
                     ORDER BY module
                     """)) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("module", rs.getString(1));
                row.put("totalFiles", rs.getLong(2));
                row.put("activeFiles", rs.getLong(3));
                row.put("doneFiles", rs.getLong(4));
                row.put("missingFiles", rs.getLong(5));
                row.put("errorFiles", rs.getLong(6));
                row.put("parsedEvents", rs.getLong(7));
                row.put("skippedLines", rs.getLong(8));
                row.put("parseErrors", rs.getLong(9));
                row.put("lastIngested", formatBeijing(SourceFileRepository.readUtcTimestamp(rs, 10)));
                items.add(row);
            }
        }
        return items;
    }

    public List<Map<String, Object>> fetchSourceErrors(String module, int limit) throws SQLException {
        int clamped = Math.max(1, Math.min(limit, 500));
        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT f.path, e.line_no, e.byte_offset, e.code, e.message, e.seen_at
                     FROM parse_error e
                     JOIN source_file f ON e.file_id = f.file_id
                     WHERE f.module = ?
                     ORDER BY e.seen_at DESC, e.line_no ASC
                     LIMIT ?
                     """)) {
            ps.setString(1, module);
            ps.setInt(2, clamped);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("file", rs.getString(1));
                    row.put("lineNo", rs.getLong(2));
                    row.put("byteOffset", rs.getLong(3));
                    row.put("code", rs.getString(4));
                    row.put("message", rs.getString(5));
                    row.put("seenAt", formatBeijing(SourceFileRepository.readUtcTimestamp(rs, 6)));
                    items.add(row);
                }
            }
        }
        return items;
    }

    public int resetModuleCheckpoints(String module) throws SQLException {
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement delErr = conn.prepareStatement("""
                        DELETE FROM parse_error
                        WHERE file_id IN (SELECT file_id FROM source_file WHERE module = ?)
                        """)) {
                    delErr.setString(1, module);
                    delErr.executeUpdate();
                }
                int updated;
                try (PreparedStatement resetSf = conn.prepareStatement("""
                        UPDATE source_file
                        SET byte_offset = 0, line_no = 0, parser_state = NULL,
                            status = 'active', events = 0, skipped = 0, parse_errors = 0
                        WHERE module = ?
                        """)) {
                    resetSf.setString(1, module);
                    updated = resetSf.executeUpdate();
                }
                conn.commit();
                return updated;
            } catch (SQLException ex) {
                try {
                    conn.rollback();
                } catch (SQLException suppressed) {
                    ex.addSuppressed(suppressed);
                }
                throw ex;
            } finally {
                conn.setAutoCommit(prevAutoCommit);
            }
        }
    }

    public Map<String, Object> search(String q, int limit) throws SQLException {
        String query = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        int clamped = Math.max(1, Math.min(limit, 50));
        if (query.isEmpty()) {
            return Map.of("sessions", List.of(), "requests", List.of(), "projects", List.of(), "models", List.of());
        }
        String like = "%" + query + "%";
        List<Map<String, Object>> sessions = new ArrayList<>();
        List<Map<String, Object>> requests = new ArrayList<>();
        List<String> projects = new ArrayList<>();
        List<String> models = new ArrayList<>();

        try (Connection conn = duckDb.openReadConnection()) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT module, session_id, project, last_ts, total_tokens
                    FROM session_summary
                    WHERE LOWER(session_id) LIKE ? OR LOWER(COALESCE(project, '')) LIKE ?
                    ORDER BY last_ts DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, like);
                ps.setString(2, like);
                ps.setInt(3, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("module", rs.getString(1));
                        row.put("sessionId", rs.getString(2));
                        row.put("project", rs.getString(3));
                        row.put("lastTs", formatBeijing(SourceFileRepository.readUtcTimestamp(rs, 4)));
                        row.put("totalTokens", rs.getLong(5));
                        sessions.add(row);
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT event_id, module, model, ts
                    FROM usage_event
                    WHERE LOWER(event_id) LIKE ?
                    ORDER BY ts DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, like);
                ps.setInt(2, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("eventId", rs.getString(1));
                        row.put("module", rs.getString(2));
                        row.put("model", rs.getString(3));
                        row.put("ts", formatBeijing(SourceFileRepository.readUtcTimestamp(rs, 4)));
                        requests.add(row);
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT DISTINCT project FROM agg_hourly
                    WHERE project <> '' AND LOWER(project) LIKE ?
                    ORDER BY project LIMIT ?
                    """)) {
                ps.setString(1, like);
                ps.setInt(2, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        projects.add(rs.getString(1));
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT DISTINCT model FROM agg_hourly
                    WHERE LOWER(model) LIKE ?
                    ORDER BY model LIMIT ?
                    """)) {
                ps.setString(1, like);
                ps.setInt(2, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        models.add(rs.getString(1));
                    }
                }
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("sessions", sessions);
        res.put("requests", requests);
        res.put("projects", projects);
        res.put("models", models);
        return res;
    }

    private static Map<String, Object> mapRequestRow(ResultSet rs, String eventId, Instant ts) throws SQLException {
        long inU = rs.getLong(9);
        long cr = rs.getLong(10);
        long cw = rs.getLong(11);
        long out = rs.getLong(13);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("eventId", eventId);
        row.put("ts", formatBeijing(ts));
        row.put("module", rs.getString(3));
        row.put("project", rs.getString(4));
        row.put("sessionId", rs.getString(5));
        row.put("model", rs.getString(6));
        row.put("requestModel", rs.getString(7));
        row.put("isSubagent", rs.getBoolean(8));
        row.put("inputUncached", inU);
        row.put("cacheRead", cr);
        row.put("cacheWrite", cw);
        row.put("cacheWrite1h", rs.getObject(12));
        row.put("output", out);
        row.put("thinking", rs.getObject(14));
        row.put("totalTokens", inU + cr + cw + out);
        row.put("latencyMs", rs.getObject(15));
        row.put("firstTokenMs", rs.getObject(16));
        row.put("statusCode", rs.getObject(17));
        row.put("costUsd", rs.getBigDecimal(18));
        row.put("costSource", rs.getString(19));
        row.put("priceRule", rs.getString(20));
        return row;
    }

    private static void appendHourlyFilter(StringBuilder sb, List<Object> params, QueryFilter filter) {
        LocalDateTime fromHour = LocalDateTime.ofInstant(filter.from(), ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);
        Instant toTrunc = filter.to().truncatedTo(ChronoUnit.HOURS);
        LocalDateTime toHour = LocalDateTime.ofInstant(toTrunc, ZoneOffset.UTC);

        sb.append(" AND hour >= ?");
        params.add(fromHour);
        if (filter.to().equals(toTrunc)) {
            sb.append(" AND hour < ?");
        } else {
            sb.append(" AND hour <= ?");
        }
        params.add(toHour);

        if (!filter.modules().isEmpty()) {
            appendInClause(sb, params, "module", filter.modules());
        }
        if (!filter.models().isEmpty()) {
            appendInClause(sb, params, "model", filter.models());
        }
        if (!filter.projects().isEmpty()) {
            appendProjectFilter(sb, params, filter.projects(), true);
        }
    }

    private static void appendEventFilter(StringBuilder sb, List<Object> params, QueryFilter filter) {
        sb.append(" AND ts >= ? AND ts < ?");
        params.add(LocalDateTime.ofInstant(filter.from(), ZoneOffset.UTC));
        params.add(LocalDateTime.ofInstant(filter.to(), ZoneOffset.UTC));

        if (!filter.modules().isEmpty()) {
            appendInClause(sb, params, "module", filter.modules());
        }
        if (!filter.models().isEmpty()) {
            appendInClause(sb, params, "model", filter.models());
        }
        if (!filter.projects().isEmpty()) {
            appendProjectFilter(sb, params, filter.projects(), false);
        }
        if (filter.subagent() == QueryFilter.SubagentMode.MAIN) {
            sb.append(" AND is_subagent = false");
        } else if (filter.subagent() == QueryFilter.SubagentMode.SUBAGENT) {
            sb.append(" AND is_subagent = true");
        }
    }

    private static void appendProjectFilter(
            StringBuilder sb, List<Object> params, List<String> projects, boolean emptyStringUnassigned) {
        List<String> named = new ArrayList<>();
        boolean includeUnassigned = false;
        for (String p : projects) {
            if (QueryFilter.UNASSIGNED_PROJECT.equals(p) || "未归属".equals(p)) {
                includeUnassigned = true;
            } else {
                named.add(p);
            }
        }
        sb.append(" AND (");
        boolean needOr = false;
        if (includeUnassigned) {
            sb.append(emptyStringUnassigned ? "project = ''" : "(project IS NULL OR project = '')");
            needOr = true;
        }
        if (!named.isEmpty()) {
            if (needOr) {
                sb.append(" OR ");
            }
            sb.append("project IN (");
            for (int i = 0; i < named.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append('?');
                params.add(named.get(i));
            }
            sb.append(')');
        }
        sb.append(')');
    }

    private static void appendInClause(StringBuilder sb, List<Object> params, String column, List<String> values) {
        sb.append(" AND ").append(column).append(" IN (");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('?');
            params.add(values.get(i));
        }
        sb.append(')');
    }

    private static void bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static List<String> readStringArray(ResultSet rs, int index) throws SQLException {
        Array arr = rs.getArray(index);
        if (arr == null) {
            return List.of();
        }
        Object raw = arr.getArray();
        if (raw instanceof Object[] objs) {
            return Arrays.stream(objs).map(String::valueOf).toList();
        }
        return List.of();
    }

    public static double computeCacheHitRate(long inputUncached, long cacheRead, long cacheWrite) {
        long totalInput = inputUncached + cacheRead + cacheWrite;
        if (totalInput <= 0L) {
            return 0.0;
        }
        return round4((double) cacheRead / (double) totalInput);
    }

    public static String formatBeijing(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, TokenPulseProperties.BEIJING_ZONE).toString();
    }

    private static double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private static String normalizeBucket(String bucket, QueryFilter filter) {
        if (bucket == null || bucket.isBlank()) {
            long hours = java.time.Duration.between(filter.from(), filter.to()).toHours();
            return hours <= 168 ? "hour" : "day";
        }
        String b = bucket.trim().toLowerCase(Locale.ROOT);
        if ("hour".equals(b) || "day".equals(b)) {
            return b;
        }
        throw new IllegalArgumentException("Invalid bucket: " + bucket);
    }

    private static String normalizeMetric(String metric) {
        if (metric == null || metric.isBlank()) {
            return "tokens";
        }
        String m = metric.trim().toLowerCase(Locale.ROOT);
        return switch (m) {
            case "tokens", "cost", "requests", "cachehitrate" -> m;
            default -> throw new IllegalArgumentException("Invalid metric: " + metric);
        };
    }

    private static String normalizeBreakdownMetric(String metric) {
        if (metric == null || metric.isBlank()) {
            return "tokens";
        }
        String m = metric.trim().toLowerCase(Locale.ROOT);
        return switch (m) {
            case "tokens", "cost", "requests" -> m;
            default -> throw new IllegalArgumentException("Invalid metric: " + metric);
        };
    }

    private static String normalizeStackBy(String stackBy) {
        if (stackBy == null || stackBy.isBlank()) {
            return "tokentype";
        }
        String s = stackBy.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "tokentype", "model", "module", "none" -> s;
            default -> throw new IllegalArgumentException("Invalid stackBy: " + stackBy);
        };
    }

    private static String normalizeDim(String dim) {
        if (dim == null || dim.isBlank()) {
            return "model";
        }
        String d = dim.trim().toLowerCase(Locale.ROOT);
        return switch (d) {
            case "model", "module", "project" -> d;
            default -> throw new IllegalArgumentException("Invalid dim: " + dim);
        };
    }

    private static String encodeTsCursor(Instant ts, String eventId) {
        String raw = "t:" + ts.toEpochMilli() + "|" + eventId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static CursorToken decodeTsCursor(String cursor) {
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!decoded.startsWith("t:")) {
                throw new IllegalArgumentException("Invalid cursor");
            }
            int sep = decoded.indexOf('|');
            long millis = Long.parseLong(decoded.substring(2, sep));
            String eventId = decoded.substring(sep + 1);
            return new CursorToken(Instant.ofEpochMilli(millis), eventId);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid cursor parameter");
        }
    }

    private static String encodeOffsetCursor(int offset) {
        String raw = "o:" + offset;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static int decodeOffsetCursor(String cursor) {
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!decoded.startsWith("o:")) {
                throw new IllegalArgumentException("Invalid cursor");
            }
            int offset = Integer.parseInt(decoded.substring(2));
            if (offset < 0) {
                throw new IllegalArgumentException("Invalid cursor offset");
            }
            return offset;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid cursor parameter");
        }
    }

    private record CursorToken(Instant ts, String eventId) {
    }

    public record OverviewTotals(
            long requests,
            long inputUncached,
            long cacheRead,
            long cacheWrite,
            long output,
            long thinking,
            BigDecimal costUsd,
            long unpricedRequests,
            long sessions
    ) {
        public long totalTokens() {
            return inputUncached + cacheRead + cacheWrite + output;
        }

        public double cacheHitRate() {
            return computeCacheHitRate(inputUncached, cacheRead, cacheWrite);
        }
    }

    public record RequestDetail(
            Map<String, Object> body,
            String filePath,
            String fileKind,
            long byteOffset,
            long lineNo,
            int lineLen
    ) {
    }

    private static final class BucketAccumulator {
        final Instant ts;
        long requests;
        long inputUncached;
        long cacheRead;
        long cacheWrite;
        long output;
        BigDecimal costUsd = BigDecimal.ZERO;
        final Map<String, Double> series = new LinkedHashMap<>();

        BucketAccumulator(Instant ts) {
            this.ts = ts;
        }
    }
}
