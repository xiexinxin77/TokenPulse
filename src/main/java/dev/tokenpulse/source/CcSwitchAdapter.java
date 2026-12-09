package dev.tokenpulse.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.ingest.FileMeta;
import dev.tokenpulse.ingest.IngestChunk;
import dev.tokenpulse.store.ParseErrorRecord;
import dev.tokenpulse.store.SourceFileState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.sqlite.SQLiteConfig;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Read-only watermark poller for cc-switch SQLite proxy logs (Section 4, 6, 13).
 *
 * <p>Security boundary: opens SQLite strictly in {@code mode=ro} and executes only one fixed query against
 * {@code proxy_request_logs WHERE data_source = 'proxy'}. Sensitive tables ({@code providers}, {@code settings})
 * have zero access paths anywhere in this class.
 */
@Component
public class CcSwitchAdapter implements PollingSourceAdapter {

    public static final String MODULE_ID = "claude-desktop";
    private static final String TARGET_APP_TYPE = "claude-desktop";
    private static final long LOOKBACK_SECONDS = 600L; // 10-minute watermark lookback (Section 6)
    private static final int BUSY_TIMEOUT_MS = 2_000;

    static final String PROXY_QUERY_SQL = """
            SELECT request_id, app_type, model, request_model,
                   input_tokens, output_tokens, cache_read_tokens, cache_creation_tokens,
                   total_cost_usd, latency_ms, first_token_ms, status_code,
                   session_id, created_at, input_token_semantics
            FROM proxy_request_logs
            WHERE data_source = 'proxy' AND created_at > ?
            ORDER BY created_at ASC
            """;

    private static final Logger log = LoggerFactory.getLogger(CcSwitchAdapter.class);

    private final ObjectMapper objectMapper;

    public CcSwitchAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String moduleId() {
        return MODULE_ID;
    }

    @Override
    public SourceFileState poll(
            SourceProperties properties,
            SourceFileState savedState,
            int fileIdIfNew,
            Consumer<IngestChunk> chunkConsumer) {

        Path dbPath = properties.resolvedDb();
        Instant now = Instant.now();
        if (dbPath == null) {
            return savedState;
        }
        Path normalized = dbPath.toAbsolutePath().normalize();
        String pathStr = normalized.toString();
        int fileId = savedState != null ? savedState.fileId() : fileIdIfNew;

        if (!Files.isRegularFile(normalized)) {
            if (savedState != null && "missing".equals(savedState.status())) {
                return savedState;
            }
            SourceFileState missing = new SourceFileState(
                    fileId, MODULE_ID, pathStr, "sqlite",
                    savedState != null ? savedState.fileKey() : null,
                    savedState != null ? savedState.size() : 0L,
                    savedState != null ? savedState.mtime() : null,
                    savedState != null ? savedState.byteOffset() : 0L,
                    savedState != null ? savedState.lineNo() : 0L,
                    savedState != null ? savedState.parserStateJson() : null,
                    "missing",
                    savedState != null ? savedState.events() : 0L,
                    savedState != null ? savedState.skipped() : 0L,
                    savedState != null ? savedState.parseErrors() : 0L,
                    now
            );
            chunkConsumer.accept(new IngestChunk(List.of(), List.of(), missing));
            return missing;
        }

        FileMeta meta;
        try {
            meta = FileMeta.read(normalized);
        } catch (Exception ex) {
            return markError(savedState, fileId, pathStr, now, chunkConsumer, ex);
        }

        long prevWatermark = readWatermark(savedState);
        long querySince = prevWatermark > 0L ? Math.max(0L, prevWatermark - LOOKBACK_SECONDS) : Long.MIN_VALUE;

        List<UsageEvent> events = new ArrayList<>();
        List<ParseErrorRecord> errors = new ArrayList<>();
        long maxCreatedAt = prevWatermark;
        long skippedCount = 0L;

        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(BUSY_TIMEOUT_MS);
        String jdbcUrl = "jdbc:sqlite:" + pathStr;

        try (Connection conn = DriverManager.getConnection(jdbcUrl, config.toProperties());
             PreparedStatement ps = conn.prepareStatement(PROXY_QUERY_SQL)) {
            ps.setLong(1, querySince);
            try (ResultSet rs = ps.executeQuery()) {
                long rowNum = 0L;
                while (rs.next()) {
                    rowNum++;
                    long createdAt = rs.getLong("created_at");
                    if (createdAt > maxCreatedAt) {
                        maxCreatedAt = createdAt;
                    }

                    // Section 17 default: keep only app_type = 'claude-desktop' proxy rows; count others as skipped.
                    String appType = trimOrNull(rs.getString("app_type"));
                    if (!TARGET_APP_TYPE.equals(appType)) {
                        skippedCount++;
                        continue;
                    }

                    String requestId = trimOrNull(rs.getString("request_id"));
                    String model = trimOrNull(rs.getString("model"));
                    if (requestId == null || model == null || createdAt <= 0L) {
                        errors.add(new ParseErrorRecord(
                                fileId, rowNum, createdAt, "schema_mismatch",
                                "missing request_id, model, or created_at in proxy_request_logs", now));
                        continue;
                    }

                    long rawInput = Math.max(0L, rs.getLong("input_tokens"));
                    long output = Math.max(0L, rs.getLong("output_tokens"));
                    long cacheRead = Math.max(0L, rs.getLong("cache_read_tokens"));
                    long cacheWrite = Math.max(0L, rs.getLong("cache_creation_tokens"));

                    Integer semantics = getNullableInt(rs, "input_token_semantics");
                    long inputUncached = (semantics != null && semantics == 1)
                            ? Math.max(0L, rawInput - cacheRead)
                            : rawInput;

                    String costRaw = trimOrNull(rs.getString("total_cost_usd"));
                    BigDecimal costUsd = parseBigDecimalOrNull(costRaw);
                    String costSource = costUsd != null ? "proxy" : "unpriced";
                    String priceRule = costUsd != null ? "cc-switch:proxy" : null;

                    String sessionId = trimOrNull(rs.getString("session_id"));
                    if (sessionId == null) {
                        sessionId = requestId;
                    }

                    UsageEvent event = new UsageEvent(
                            "ccs:" + requestId,
                            Instant.ofEpochSecond(createdAt),
                            MODULE_ID,
                            null,
                            null,
                            null,
                            sessionId,
                            model,
                            trimOrNull(rs.getString("request_model")),
                            false,
                            inputUncached,
                            cacheRead,
                            cacheWrite,
                            null,
                            output,
                            null,
                            getNullableInt(rs, "latency_ms"),
                            getNullableInt(rs, "first_token_ms"),
                            getNullableInt(rs, "status_code"),
                            costUsd,
                            costSource,
                            priceRule,
                            fileId,
                            createdAt,
                            rowNum,
                            0,
                            now
                    );
                    events.add(event);
                }
            }
        } catch (SQLException ex) {
            return markError(savedState, fileId, pathStr, now, chunkConsumer, ex);
        }

        ObjectNode stateNode = objectMapper.createObjectNode();
        stateNode.put("lastCreatedAt", maxCreatedAt);

        long totalEvents = (savedState != null ? savedState.events() : 0L) + events.size();
        long totalSkipped = (savedState != null ? savedState.skipped() : 0L) + skippedCount;
        long totalErrors = (savedState != null ? savedState.parseErrors() : 0L) + errors.size();

        SourceFileState updated = new SourceFileState(
                fileId,
                MODULE_ID,
                pathStr,
                "sqlite",
                meta.fileKey(),
                meta.size(),
                meta.mtime(),
                maxCreatedAt,
                savedState != null ? savedState.lineNo() : 0L,
                stateNode.toString(),
                "active",
                totalEvents,
                totalSkipped,
                totalErrors,
                now
        );

        chunkConsumer.accept(new IngestChunk(List.copyOf(events), List.copyOf(errors), updated));
        return updated;
    }

    private SourceFileState markError(
            SourceFileState saved,
            int fileId,
            String pathStr,
            Instant now,
            Consumer<IngestChunk> chunkConsumer,
            Exception ex) {
        log.warn("Could not poll cc-switch SQLite database {}: {}", pathStr, ex.getMessage());
        SourceFileState errState = new SourceFileState(
                fileId,
                MODULE_ID,
                pathStr,
                "sqlite",
                saved != null ? saved.fileKey() : null,
                saved != null ? saved.size() : 0L,
                saved != null ? saved.mtime() : null,
                saved != null ? saved.byteOffset() : 0L,
                saved != null ? saved.lineNo() : 0L,
                saved != null ? saved.parserStateJson() : null,
                "error",
                saved != null ? saved.events() : 0L,
                saved != null ? saved.skipped() : 0L,
                saved != null ? saved.parseErrors() : 0L,
                now
        );
        chunkConsumer.accept(new IngestChunk(List.of(), List.of(), errState));
        return errState;
    }

    private long readWatermark(SourceFileState saved) {
        if (saved == null) {
            return 0L;
        }
        if (saved.parserStateJson() != null && !saved.parserStateJson().isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(saved.parserStateJson());
                JsonNode wm = node.get("lastCreatedAt");
                if (wm != null && wm.isIntegralNumber()) {
                    return wm.asLong();
                }
            } catch (Exception ignored) {
                // fallback to byteOffset below
            }
        }
        return Math.max(0L, saved.byteOffset());
    }

    private static String trimOrNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static Integer getNullableInt(ResultSet rs, String col) throws SQLException {
        Object val = rs.getObject(col);
        return val instanceof Number num ? num.intValue() : null;
    }

    private static BigDecimal parseBigDecimalOrNull(String text) {
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
