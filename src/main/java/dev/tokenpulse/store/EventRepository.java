package dev.tokenpulse.store;

import dev.tokenpulse.aggregate.HourlyAggregator;
import dev.tokenpulse.aggregate.SessionSummarizer;
import dev.tokenpulse.anomaly.AnomalyDetector;
import dev.tokenpulse.live.SseHub;
import dev.tokenpulse.pricing.PricingService;
import dev.tokenpulse.source.UsageEvent;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
import org.springframework.stereotype.Repository;

import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Repository
public class EventRepository {

    private static final String CREATE_STAGING_SQL = """
            CREATE TEMP TABLE IF NOT EXISTS _stg_usage_event (
                event_id        VARCHAR,
                ts              TIMESTAMP,
                module          VARCHAR,
                project         VARCHAR,
                cwd             VARCHAR,
                git_branch      VARCHAR,
                session_id      VARCHAR,
                model           VARCHAR,
                request_model   VARCHAR,
                is_subagent     BOOLEAN,
                input_uncached  BIGINT,
                cache_read      BIGINT,
                cache_write     BIGINT,
                cache_write_1h  BIGINT,
                output          BIGINT,
                thinking        BIGINT,
                latency_ms      INTEGER,
                first_token_ms  INTEGER,
                status_code     INTEGER,
                cost_usd        DECIMAL(18, 8),
                cost_source     VARCHAR,
                price_rule      VARCHAR,
                file_id         INTEGER,
                byte_offset     BIGINT,
                line_no         BIGINT,
                line_len        INTEGER,
                ingested_at     TIMESTAMP
            )
            """;

    private static final String MERGE_SQL = """
            INSERT INTO usage_event
            SELECT * FROM _stg_usage_event
            ON CONFLICT (event_id) DO UPDATE SET
                ts = EXCLUDED.ts,
                module = EXCLUDED.module,
                project = EXCLUDED.project,
                cwd = EXCLUDED.cwd,
                git_branch = EXCLUDED.git_branch,
                session_id = EXCLUDED.session_id,
                model = EXCLUDED.model,
                request_model = EXCLUDED.request_model,
                is_subagent = EXCLUDED.is_subagent,
                input_uncached = EXCLUDED.input_uncached,
                cache_read = EXCLUDED.cache_read,
                cache_write = EXCLUDED.cache_write,
                cache_write_1h = EXCLUDED.cache_write_1h,
                output = EXCLUDED.output,
                thinking = EXCLUDED.thinking,
                latency_ms = EXCLUDED.latency_ms,
                first_token_ms = EXCLUDED.first_token_ms,
                status_code = EXCLUDED.status_code,
                cost_usd = EXCLUDED.cost_usd,
                cost_source = EXCLUDED.cost_source,
                price_rule = EXCLUDED.price_rule,
                file_id = EXCLUDED.file_id,
                byte_offset = EXCLUDED.byte_offset,
                line_no = EXCLUDED.line_no,
                line_len = EXCLUDED.line_len,
                ingested_at = EXCLUDED.ingested_at
            WHERE EXCLUDED.output > usage_event.output
               OR (EXCLUDED.output = usage_event.output AND EXCLUDED.ts >= usage_event.ts)
            """;

    private final DuckDbConfig duckDb;
    private final SourceFileRepository sourceFileRepository;
    private final PricingService pricingService;
    private final HourlyAggregator hourlyAggregator;
    private final SessionSummarizer sessionSummarizer;
    private final SseHub sseHub;
    private final AnomalyDetector anomalyDetector;
    private boolean stagingReady = false;

    public EventRepository(
            DuckDbConfig duckDb,
            SourceFileRepository sourceFileRepository,
            PricingService pricingService,
            HourlyAggregator hourlyAggregator,
            SessionSummarizer sessionSummarizer,
            SseHub sseHub,
            AnomalyDetector anomalyDetector) {
        this.duckDb = duckDb;
        this.sourceFileRepository = sourceFileRepository;
        this.pricingService = pricingService;
        this.hourlyAggregator = hourlyAggregator;
        this.sessionSummarizer = sessionSummarizer;
        this.sseHub = sseHub;
        this.anomalyDetector = anomalyDetector;
    }

    /**
     * Atomically commits priced events, refreshes affected hourly/session aggregates,
     * inserts parse error samples, and updates source_file checkpoints in one transaction.
     */
    public int commitBatch(
            List<UsageEvent> events,
            Map<Integer, List<ParseErrorRecord>> parseErrorsByFile,
            Collection<SourceFileState> checkpoints) throws SQLException {
        List<UsageEvent> committedEvents = List.of();
        Set<LocalDateTime> committedHours = Set.of();
        int merged;
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            ensureStagingTable(conn);
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                BatchResult batchResult = upsertAndAggregateInTx((DuckDBConnection) conn, events);
                merged = batchResult.merged();
                committedEvents = batchResult.pricedEvents();
                committedHours = batchResult.dirtyHours();
                if (parseErrorsByFile != null) {
                    for (Map.Entry<Integer, List<ParseErrorRecord>> entry : parseErrorsByFile.entrySet()) {
                        sourceFileRepository.insertParseErrorsInTx(conn, entry.getKey(), entry.getValue());
                    }
                }
                if (checkpoints != null) {
                    for (SourceFileState cp : checkpoints) {
                        sourceFileRepository.upsertInTx(conn, cp);
                    }
                }
                conn.commit();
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

        if (!committedEvents.isEmpty()) {
            sseHub.publishUsageBatch(committedEvents, committedHours);
            anomalyDetector.scheduleIncremental(committedHours, committedEvents);
        }
        if ((parseErrorsByFile != null && !parseErrorsByFile.isEmpty())
                || (checkpoints != null && !checkpoints.isEmpty())) {
            int errCount = parseErrorsByFile == null ? 0 : parseErrorsByFile.values().stream().mapToInt(List::size).sum();
            sseHub.publishSourceStatus(Map.of(
                    "phase", "ingested",
                    "events", committedEvents.size(),
                    "parseErrors", errCount,
                    "ts", AggregateRepository.formatBeijing(Instant.now())));
            if (errCount > 0) {
                anomalyDetector.scheduleUnpricedAndQualityRefresh();
            }
        }
        return merged;
    }

    private void ensureStagingTable(Connection conn) throws SQLException {
        if (stagingReady) {
            return;
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(CREATE_STAGING_SQL);
        }
        stagingReady = true;
    }

    private BatchResult upsertAndAggregateInTx(DuckDBConnection conn, List<UsageEvent> events) throws SQLException {
        if (events == null || events.isEmpty()) {
            return new BatchResult(0, List.of(), Set.of());
        }
        // Deduplicate inside batch first and price each event.
        Map<String, UsageEvent> deduped = new LinkedHashMap<>(events.size());
        for (UsageEvent raw : events) {
            UsageEvent priced = pricingService.priceEvent(raw);
            UsageEvent existing = deduped.get(priced.eventId());
            if (existing == null || UsageEvent.shouldReplace(existing, priced)) {
                deduped.put(priced.eventId(), priced);
            }
        }

        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM _stg_usage_event");
        }

        Set<LocalDateTime> dirtyHours = new HashSet<>();
        Set<SessionSummarizer.SessionKey> dirtySessions = new HashSet<>();

        try (DuckDBAppender appender = conn.createAppender("temp", "main", "_stg_usage_event")) {
            for (UsageEvent e : deduped.values()) {
                LocalDateTime utcTs = LocalDateTime.ofInstant(e.ts(), ZoneOffset.UTC);
                dirtyHours.add(utcTs.truncatedTo(ChronoUnit.HOURS));
                dirtySessions.add(new SessionSummarizer.SessionKey(e.module(), e.sessionId()));

                appender.beginRow();
                appendNullableString(appender, e.eventId());
                appender.append(utcTs);
                appendNullableString(appender, e.module());
                appendNullableString(appender, e.project());
                appendNullableString(appender, e.cwd());
                appendNullableString(appender, e.gitBranch());
                appendNullableString(appender, e.sessionId());
                appendNullableString(appender, e.model());
                appendNullableString(appender, e.requestModel());
                appender.append(e.isSubagent());
                appender.append(e.inputUncached());
                appender.append(e.cacheRead());
                appender.append(e.cacheWrite());
                appendNullableLong(appender, e.cacheWrite1h());
                appender.append(e.output());
                appendNullableLong(appender, e.thinking());
                appendNullableInt(appender, e.latencyMs());
                appendNullableInt(appender, e.firstTokenMs());
                appendNullableInt(appender, e.statusCode());
                if (e.costUsd() == null) {
                    appender.appendNull();
                } else {
                    appender.append(e.costUsd().setScale(8, RoundingMode.HALF_UP));
                }
                appendNullableString(appender, e.costSource());
                appendNullableString(appender, e.priceRule());
                appender.append(e.fileId());
                appender.append(e.byteOffset());
                appender.append(e.lineNo());
                appender.append(e.lineLen());
                appendUtc(appender, e.ingestedAt());
                appender.endRow();
            }
        }

        // Also capture pre-existing hour buckets of any conflicting rows so hour-crossing upserts stay exact.
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT DISTINCT date_trunc('hour', u.ts)
                     FROM usage_event u
                     JOIN _stg_usage_event s ON u.event_id = s.event_id
                     """)) {
            while (rs.next()) {
                LocalDateTime oldHour = rs.getObject(1, LocalDateTime.class);
                if (oldHour != null) {
                    dirtyHours.add(oldHour);
                }
            }
        }

        int merged;
        try (Statement stmt = conn.createStatement()) {
            merged = stmt.executeUpdate(MERGE_SQL);
        }

        hourlyAggregator.recomputeHoursInTx(conn, dirtyHours);
        sessionSummarizer.recomputeSessionsInTx(conn, dirtySessions);
        return new BatchResult(merged, List.copyOf(deduped.values()), Set.copyOf(dirtyHours));
    }

    private record BatchResult(int merged, List<UsageEvent> pricedEvents, Set<LocalDateTime> dirtyHours) {
    }

    private static void appendNullableString(DuckDBAppender appender, String value) throws SQLException {
        if (value == null) {
            appender.appendNull();
        } else {
            appender.append(value);
        }
    }

    private static void appendNullableLong(DuckDBAppender appender, Long value) throws SQLException {
        if (value == null) {
            appender.appendNull();
        } else {
            appender.append(value.longValue());
        }
    }

    private static void appendNullableInt(DuckDBAppender appender, Integer value) throws SQLException {
        if (value == null) {
            appender.appendNull();
        } else {
            appender.append(value.intValue());
        }
    }

    private static void appendUtc(DuckDBAppender appender, Instant instant) throws SQLException {
        if (instant == null) {
            appender.appendNull();
        } else {
            appender.append(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
        }
    }
}
