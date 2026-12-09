package dev.tokenpulse.pricing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.tokenpulse.aggregate.HourlyAggregator;
import dev.tokenpulse.aggregate.SessionSummarizer;
import dev.tokenpulse.config.DataDirPermissions;
import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.DuckDbConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

@Service
public class PricingService {

    private static final Logger log = LoggerFactory.getLogger(PricingService.class);
    private static final BigDecimal ZERO_USD = BigDecimal.ZERO.setScale(8, RoundingMode.HALF_UP);

    private static final String CC_SWITCH_PRICING_SQL = """
            SELECT model_id, input_cost_per_million, output_cost_per_million,
                   cache_read_cost_per_million, cache_creation_cost_per_million
            FROM model_pricing
            ORDER BY model_id ASC
            """;

    private final Path pricingPath;
    private final ObjectMapper objectMapper;
    private final DuckDbConfig duckDb;
    private final HourlyAggregator hourlyAggregator;
    private final SessionSummarizer sessionSummarizer;

    private volatile PricingTable currentTable;
    private volatile ModelMatcher currentMatcher;

    public PricingService(
            TokenPulseProperties properties,
            ObjectMapper objectMapper,
            DuckDbConfig duckDb,
            HourlyAggregator hourlyAggregator,
            SessionSummarizer sessionSummarizer) throws IOException {
        this.pricingPath = properties.resolveDataDir().resolve("pricing.json");
        this.objectMapper = objectMapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
        this.duckDb = duckDb;
        this.hourlyAggregator = hourlyAggregator;
        this.sessionSummarizer = sessionSummarizer;

        PricingTable loaded = loadOrSeed(properties);
        this.currentTable = loaded;
        this.currentMatcher = new ModelMatcher(loaded.rules());
    }

    public PricingTable getPricingTable() {
        return currentTable;
    }

    /**
     * Applies local pricing rules to a usage event. Proxy events with existing total_cost_usd keep their proxy cost.
     */
    public UsageEvent priceEvent(UsageEvent event) {
        if ("proxy".equals(event.costSource()) && event.costUsd() != null) {
            return event;
        }
        PricingRule rule = currentMatcher.match(event.model());
        if (rule == null) {
            return new UsageEvent(
                    event.eventId(), event.ts(), event.module(), event.project(), event.cwd(),
                    event.gitBranch(), event.sessionId(), event.model(), event.requestModel(),
                    event.isSubagent(), event.inputUncached(), event.cacheRead(), event.cacheWrite(),
                    event.cacheWrite1h(), event.output(), event.thinking(), event.latencyMs(),
                    event.firstTokenMs(), event.statusCode(), ZERO_USD, "unpriced", null,
                    event.fileId(), event.byteOffset(), event.lineNo(), event.lineLen(), event.ingestedAt()
            );
        }
        BigDecimal cost = ModelMatcher.computeCostUsd(
                rule,
                event.inputUncached(),
                event.cacheRead(),
                event.cacheWrite(),
                event.cacheWrite1h(),
                event.output());
        return new UsageEvent(
                event.eventId(), event.ts(), event.module(), event.project(), event.cwd(),
                event.gitBranch(), event.sessionId(), event.model(), event.requestModel(),
                event.isSubagent(), event.inputUncached(), event.cacheRead(), event.cacheWrite(),
                event.cacheWrite1h(), event.output(), event.thinking(), event.latencyMs(),
                event.firstTokenMs(), event.statusCode(), cost, "computed", rule.match(),
                event.fileId(), event.byteOffset(), event.lineNo(), event.lineLen(), event.ingestedAt()
        );
    }

    /**
     * Validates and persists new pricing.json, then recalculates cost_usd for all non-proxy events
     * via UPDATE ... FROM and rebuilds agg_hourly and session_summary atomically.
     */
    public synchronized RecomputeResult saveAndRecompute(PricingTable input) throws IOException, SQLException {
        PricingTable validated = validateTable(input);
        writePricingFile(validated);
        ModelMatcher matcher = new ModelMatcher(validated.rules());
        this.currentTable = validated;
        this.currentMatcher = matcher;

        int updatedEvents = recomputeAllNonProxyCosts(matcher);
        return new RecomputeResult(validated, updatedEvents);
    }

    public List<String> findUnpricedModels() throws SQLException {
        List<String> models = new ArrayList<>();
        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT DISTINCT model
                     FROM usage_event
                     WHERE cost_source = 'unpriced'
                     ORDER BY model ASC
                     """)) {
            while (rs.next()) {
                models.add(rs.getString(1));
            }
        }
        return models;
    }

    private int recomputeAllNonProxyCosts(ModelMatcher matcher) throws SQLException {
        Connection conn = duckDb.writeConnection();
        synchronized (conn) {
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                List<String> models = new ArrayList<>();
                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery(
                             "SELECT DISTINCT model FROM usage_event WHERE cost_source <> 'proxy'")) {
                    while (rs.next()) {
                        models.add(rs.getString(1));
                    }
                }

                try (Statement stmt = conn.createStatement()) {
                    stmt.execute("""
                            CREATE TEMP TABLE IF NOT EXISTS _tmp_model_price (
                                model       VARCHAR PRIMARY KEY,
                                matched     BOOLEAN NOT NULL,
                                price_rule  VARCHAR,
                                p_in        DECIMAL(18, 8),
                                p_out       DECIMAL(18, 8),
                                p_cr        DECIMAL(18, 8),
                                p_cw5m      DECIMAL(18, 8),
                                p_cw1h      DECIMAL(18, 8)
                            )
                            """);
                    stmt.execute("DELETE FROM _tmp_model_price");
                }

                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO _tmp_model_price (model, matched, price_rule, p_in, p_out, p_cr, p_cw5m, p_cw1h)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    for (String model : models) {
                        PricingRule rule = matcher.match(model);
                        ps.setString(1, model);
                        if (rule == null) {
                            ps.setBoolean(2, false);
                            ps.setNull(3, Types.VARCHAR);
                            ps.setBigDecimal(4, ZERO_USD);
                            ps.setBigDecimal(5, ZERO_USD);
                            ps.setBigDecimal(6, ZERO_USD);
                            ps.setBigDecimal(7, ZERO_USD);
                            ps.setBigDecimal(8, ZERO_USD);
                        } else {
                            BigDecimal cw5m = scale8(rule.cacheWrite5m());
                            BigDecimal cw1h = rule.cacheWrite1h() != null ? scale8(rule.cacheWrite1h()) : cw5m;
                            ps.setBoolean(2, true);
                            ps.setString(3, rule.match());
                            ps.setBigDecimal(4, scale8(rule.input()));
                            ps.setBigDecimal(5, scale8(rule.output()));
                            ps.setBigDecimal(6, scale8(rule.cacheRead()));
                            ps.setBigDecimal(7, cw5m);
                            ps.setBigDecimal(8, cw1h);
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                int updated;
                try (Statement stmt = conn.createStatement()) {
                    updated = stmt.executeUpdate("""
                            UPDATE usage_event
                            SET cost_usd = CASE
                                    WHEN p.matched THEN ROUND((
                                        CAST(usage_event.input_uncached AS DECIMAL(38, 8)) * p.p_in
                                        + CAST(usage_event.cache_read AS DECIMAL(38, 8)) * p.p_cr
                                        + CAST(GREATEST(0, usage_event.cache_write - LEAST(usage_event.cache_write, COALESCE(usage_event.cache_write_1h, 0))) AS DECIMAL(38, 8)) * p.p_cw5m
                                        + CAST(LEAST(usage_event.cache_write, COALESCE(usage_event.cache_write_1h, 0)) AS DECIMAL(38, 8)) * p.p_cw1h
                                        + CAST(usage_event.output AS DECIMAL(38, 8)) * p.p_out
                                    ) / 1000000.0, 8)
                                    ELSE CAST(0 AS DECIMAL(18, 8))
                                END,
                                cost_source = CASE WHEN p.matched THEN 'computed' ELSE 'unpriced' END,
                                price_rule = p.price_rule
                            FROM _tmp_model_price p
                            WHERE usage_event.model = p.model
                              AND usage_event.cost_source <> 'proxy'
                            """);
                }

                hourlyAggregator.rebuildAllInTx(conn);
                sessionSummarizer.rebuildAllInTx(conn);
                conn.commit();
                log.info("Recomputed pricing for {} non-proxy events across {} models", updated, models.size());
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

    private PricingTable loadOrSeed(TokenPulseProperties properties) throws IOException {
        if (Files.isRegularFile(pricingPath)) {
            DataDirPermissions.ensureFile600(pricingPath);
            PricingTable table = objectMapper.readValue(pricingPath.toFile(), PricingTable.class);
            return validateTable(table);
        }

        List<PricingRule> seeded = trySeedFromCcSwitch(properties);
        PricingTable initial = new PricingTable(1, seeded);
        writePricingFile(initial);
        if (!seeded.isEmpty()) {
            log.info("Seeded {} model pricing rules from cc-switch into {}", seeded.size(), pricingPath);
        }
        return initial;
    }

    private List<PricingRule> trySeedFromCcSwitch(TokenPulseProperties properties) {
        SourceProperties ccSwitchProps = properties.getSources().get("claude-desktop");
        if (ccSwitchProps == null) {
            return List.of();
        }
        Path dbPath = ccSwitchProps.resolvedDb();
        if (dbPath == null || !Files.isRegularFile(dbPath)) {
            return List.of();
        }

        List<PricingRule> rules = new ArrayList<>();
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(2_000);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath(), config.toProperties());
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(CC_SWITCH_PRICING_SQL)) {
            while (rs.next()) {
                String modelId = rs.getString(1);
                if (modelId == null || modelId.isBlank()) {
                    continue;
                }
                rules.add(new PricingRule(
                        modelId.trim(),
                        parsePrice(rs.getString(2)),
                        parsePrice(rs.getString(3)),
                        parsePrice(rs.getString(4)),
                        parsePrice(rs.getString(5)),
                        null,
                        "cc-switch"
                ));
            }
        } catch (SQLException ex) {
            log.warn("Could not seed pricing from cc-switch {}: {}", dbPath, ex.getMessage());
        }
        return rules;
    }

    private void writePricingFile(PricingTable table) throws IOException {
        DataDirPermissions.ensureDir700(pricingPath.getParent());
        Path tmp = pricingPath.resolveSibling("pricing.json.tmp");
        objectMapper.writeValue(tmp.toFile(), table);
        Files.move(tmp, pricingPath, StandardCopyOption.REPLACE_EXISTING);
        DataDirPermissions.ensureFile600(pricingPath);
    }

    private static PricingTable validateTable(PricingTable table) {
        if (table == null) {
            throw new IllegalArgumentException("Pricing table must not be null");
        }
        int version = Math.max(1, table.version());
        List<PricingRule> cleaned = new ArrayList<>();
        if (table.rules() != null) {
            for (PricingRule r : table.rules()) {
                if (r == null || r.match() == null || r.match().isBlank()) {
                    throw new IllegalArgumentException("Pricing rule match must not be blank");
                }
                assertNonNegative("input", r.input());
                assertNonNegative("output", r.output());
                assertNonNegative("cacheRead", r.cacheRead());
                assertNonNegative("cacheWrite5m", r.cacheWrite5m());
                assertNonNegative("cacheWrite1h", r.cacheWrite1h());
                cleaned.add(new PricingRule(
                        r.match().trim(),
                        r.input() != null ? r.input() : BigDecimal.ZERO,
                        r.output() != null ? r.output() : BigDecimal.ZERO,
                        r.cacheRead() != null ? r.cacheRead() : BigDecimal.ZERO,
                        r.cacheWrite5m() != null ? r.cacheWrite5m() : BigDecimal.ZERO,
                        r.cacheWrite1h(),
                        r.source() != null && !r.source().isBlank() ? r.source().trim() : "manual"
                ));
            }
        }
        return new PricingTable(version, List.copyOf(cleaned));
    }

    private static void assertNonNegative(String field, BigDecimal val) {
        if (val != null && val.signum() < 0) {
            throw new IllegalArgumentException("Pricing field must be non-negative: " + field);
        }
    }

    private static BigDecimal parsePrice(String text) {
        if (text == null || text.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            BigDecimal val = new BigDecimal(text.trim());
            return val.signum() < 0 ? BigDecimal.ZERO : val;
        } catch (NumberFormatException ex) {
            return BigDecimal.ZERO;
        }
    }

    private static BigDecimal scale8(BigDecimal val) {
        return (val == null ? BigDecimal.ZERO : val).setScale(8, RoundingMode.HALF_UP);
    }

    public record RecomputeResult(PricingTable pricing, int updatedEvents) {
    }
}
