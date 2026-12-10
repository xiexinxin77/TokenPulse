package dev.tokenpulse.anomaly;

import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.live.SseHub;
import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.AggregateRepository;
import dev.tokenpulse.store.DuckDbConfig;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Implements the 6 explainable statistical anomaly rules defined in Section 9:
 * hourly_spike, week_over_week, single_request_outlier, cache_hit_drop,
 * parse_quality, and new_unpriced_model.
 */
@Service
public class AnomalyDetector {

    public static final String RULE_HOURLY_SPIKE = "hourly_spike";
    public static final String RULE_WEEK_OVER_WEEK = "week_over_week";
    public static final String RULE_SINGLE_OUTLIER = "single_request_outlier";
    public static final String RULE_CACHE_DROP = "cache_hit_drop";
    public static final String RULE_PARSE_QUALITY = "parse_quality";
    public static final String RULE_UNPRICED_MODEL = "new_unpriced_model";

    private static final Logger log = LoggerFactory.getLogger(AnomalyDetector.class);
    private static final long P99_CACHE_TTL_MS = 60L * 60L * 1000L;

    private final DuckDbConfig duckDb;
    private final AnomalyRepository anomalyRepository;
    private final TokenPulseProperties properties;
    private final SseHub sseHub;

    private final ConcurrentHashMap<String, CachedP99> p99Cache = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executor;

    public AnomalyDetector(
            DuckDbConfig duckDb,
            AnomalyRepository anomalyRepository,
            TokenPulseProperties properties,
            SseHub sseHub) {
        this.duckDb = duckDb;
        this.anomalyRepository = anomalyRepository;
        this.properties = properties;
        this.sseHub = sseHub;
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-anomaly");
            t.setDaemon(true);
            return t;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!properties.getAnomaly().isEnabled() || !properties.getIngest().isEnabled()) {
            return;
        }
        scheduleNextMidnightRecompute();
        // Run an initial check after startup backfill has had a few seconds to populate recent data.
        executor.schedule(this::safeEvaluateRecentWindow, 6L, TimeUnit.SECONDS);
    }

    public void scheduleIncremental(Set<LocalDateTime> dirtyHours, List<UsageEvent> newEvents) {
        if (!properties.getAnomaly().isEnabled()) {
            return;
        }
        Set<LocalDateTime> hoursCopy = dirtyHours == null ? Set.of() : Set.copyOf(dirtyHours);
        List<UsageEvent> eventsCopy = newEvents == null ? List.of() : List.copyOf(newEvents);
        executor.execute(() -> {
            try {
                evaluateIncrementalNow(hoursCopy, eventsCopy);
            } catch (Exception ex) {
                log.warn("Incremental anomaly detection failed: {}", ex.getMessage());
            }
        });
    }

    public void scheduleUnpricedAndQualityRefresh() {
        if (!properties.getAnomaly().isEnabled()) {
            return;
        }
        executor.execute(() -> {
            try {
                evaluateUnpricedModels();
                evaluateParseQuality();
            } catch (Exception ex) {
                log.warn("Anomaly metadata refresh failed: {}", ex.getMessage());
            }
        });
    }

    public ColdStartStatus coldStartStatus() throws SQLException {
        Optional<Instant> earliest = anomalyRepository.earliestUsageTimestamp();
        if (earliest.isEmpty()) {
            return new ColdStartStatus(0L, false, false);
        }
        Instant latest = anomalyRepository.latestUsageTimestamp().orElseGet(Instant::now);
        Instant refEnd = latest.isAfter(Instant.now()) ? latest : Instant.now();
        long historyHours = Math.max(0L, Duration.between(earliest.get(), refEnd).toHours());
        boolean spikeReady = historyHours >= properties.getAnomaly().getSpike().getColdStartHours();
        boolean wowReady = historyHours >= properties.getAnomaly().getWeekOverWeek().getColdStartDays() * 24L;
        return new ColdStartStatus(historyHours, spikeReady, wowReady);
    }

    /**
     * Evaluates affected hours, corresponding Beijing days, candidate outlier events,
     * parse quality, and unpriced models synchronously.
     */
    public int evaluateIncrementalNow(Set<LocalDateTime> dirtyHours, List<UsageEvent> newEvents) throws SQLException {
        if (!properties.getAnomaly().isEnabled()) {
            return 0;
        }
        int detected = 0;
        ColdStartStatus cs = coldStartStatus();

        if (dirtyHours != null && !dirtyHours.isEmpty()) {
            // Limit incremental spike/cache checks to the most recent 48 distinct affected hours to keep bulk backfill fast.
            List<LocalDateTime> sortedHours = dirtyHours.stream()
                    .sorted((a, b) -> b.compareTo(a))
                    .limit(48)
                    .toList();

            Set<LocalDate> affectedDays = new LinkedHashSet<>();
            for (LocalDateTime utcHour : sortedHours) {
                Instant hourInstant = utcHour.toInstant(ZoneOffset.UTC);
                affectedDays.add(hourInstant.atZone(TokenPulseProperties.BEIJING_ZONE).toLocalDate());
                if (cs.spikeReady()) {
                    detected += evaluateHourlySpike(utcHour);
                }
                detected += evaluateCacheHitDrop(utcHour);
            }

            if (cs.weekOverWeekReady()) {
                for (LocalDate day : affectedDays) {
                    detected += evaluateWeekOverWeek(day);
                }
            }
        }

        if (newEvents != null && !newEvents.isEmpty()) {
            detected += evaluateSingleRequestOutliers(newEvents);
        }

        detected += evaluateParseQuality();
        detected += evaluateUnpricedModels();
        return detected;
    }

    /**
     * Full recompute for a single Beijing calendar day (used by midnight job and manual evaluation).
     */
    public int evaluateFullDayNow(LocalDate beijingDay) throws SQLException {
        if (!properties.getAnomaly().isEnabled()) {
            return 0;
        }
        Instant dayStart = beijingDay.atStartOfDay(TokenPulseProperties.BEIJING_ZONE).toInstant();
        Set<LocalDateTime> hours = new LinkedHashSet<>();
        for (int h = 0; h < 24; h++) {
            hours.add(LocalDateTime.ofInstant(dayStart.plus(h, ChronoUnit.HOURS), ZoneOffset.UTC)
                    .truncatedTo(ChronoUnit.HOURS));
        }
        // Invalidate p99 cache for fresh daily run
        p99Cache.clear();
        int count = evaluateIncrementalNow(hours, List.of());
        count += evaluateDayOutliersFromDb(dayStart, dayStart.plus(24, ChronoUnit.HOURS));
        return count;
    }

    // Rule 1: Hourly spike (tokens and cost) against preceding 168-hour rolling window
    int evaluateHourlySpike(LocalDateTime targetUtcHour) throws SQLException {
        TokenPulseProperties.SpikeProperties cfg = properties.getAnomaly().getSpike();
        int baselineHours = Math.max(24, cfg.getBaselineHours());
        LocalDateTime baselineStart = targetUtcHour.minusHours(baselineHours);

        Map<String, HourTotals> targetByModule = loadHourlyModuleTotals(targetUtcHour, targetUtcHour.plusHours(1));
        if (targetByModule.isEmpty()) {
            return 0;
        }

        Map<String, List<HourTotals>> baselineByModule = loadHourlySeriesByModule(baselineStart, targetUtcHour);
        Instant winStart = targetUtcHour.toInstant(ZoneOffset.UTC);
        Instant winEnd = targetUtcHour.plusHours(1).toInstant(ZoneOffset.UTC);
        Instant now = Instant.now();
        int count = 0;

        for (Map.Entry<String, HourTotals> entry : targetByModule.entrySet()) {
            String module = entry.getKey();
            HourTotals curr = entry.getValue();
            List<HourTotals> hist = baselineByModule.getOrDefault(module, List.of());

            // Tokens spike check
            if (curr.tokens >= cfg.getMinTokens()) {
                Stats tokStats = computeRollingStats(hist, baselineHours, true);
                if (tokStats.stdDev > 0.0 && curr.tokens >= tokStats.mean * 2.0) {
                    double z = (curr.tokens - tokStats.mean) / tokStats.stdDev;
                    if (z >= cfg.getZ()) {
                        String sev = z >= cfg.getCriticalZ() ? "critical" : "warn";
                        String id = RULE_HOURLY_SPIKE + ":" + module + ":tokens:" + targetUtcHour;
                        recordAndNotify(new AnomalyRecord(
                                id, RULE_HOURLY_SPIKE, sev, winStart, winEnd,
                                module, null, "tokens", curr.tokens, tokStats.mean, z, now, false));
                        count++;
                    }
                }
            }

            // Cost spike check
            if (curr.costUsd >= cfg.getMinCostUsd()) {
                Stats costStats = computeRollingStats(hist, baselineHours, false);
                if (costStats.stdDev > 0.0 && curr.costUsd >= costStats.mean * 2.0) {
                    double z = (curr.costUsd - costStats.mean) / costStats.stdDev;
                    if (z >= cfg.getZ()) {
                        String sev = z >= cfg.getCriticalZ() ? "critical" : "warn";
                        String id = RULE_HOURLY_SPIKE + ":" + module + ":cost:" + targetUtcHour;
                        recordAndNotify(new AnomalyRecord(
                                id, RULE_HOURLY_SPIKE, sev, winStart, winEnd,
                                module, null, "cost", curr.costUsd, costStats.mean, z, now, false));
                        count++;
                    }
                }
            }
        }
        return count;
    }

    // Rule 2: Week-over-week daily total cost jump (>= +100% and delta >= $5)
    int evaluateWeekOverWeek(LocalDate beijingDay) throws SQLException {
        TokenPulseProperties.WeekOverWeekProperties cfg = properties.getAnomaly().getWeekOverWeek();
        Instant dayStart = beijingDay.atStartOfDay(TokenPulseProperties.BEIJING_ZONE).toInstant();
        Instant dayEnd = beijingDay.plusDays(1).atStartOfDay(TokenPulseProperties.BEIJING_ZONE).toInstant();
        Instant prevStart = beijingDay.minusDays(7).atStartOfDay(TokenPulseProperties.BEIJING_ZONE).toInstant();
        Instant prevEnd = beijingDay.minusDays(6).atStartOfDay(TokenPulseProperties.BEIJING_ZONE).toInstant();

        double currCost = loadTotalCostBetween(dayStart, dayEnd);
        double prevCost = loadTotalCostBetween(prevStart, prevEnd);
        double delta = currCost - prevCost;
        if (prevCost > 0.0 && currCost >= prevCost * cfg.getRatio() && delta >= cfg.getMinDeltaUsd()) {
            double ratio = currCost / prevCost;
            String id = RULE_WEEK_OVER_WEEK + ":all:" + beijingDay;
            recordAndNotify(new AnomalyRecord(
                    id, RULE_WEEK_OVER_WEEK, "warn", dayStart, dayEnd,
                    null, null, "cost", currCost, prevCost, ratio, Instant.now(), false));
            return 1;
        }
        return 0;
    }

    // Rule 3: Single request outlier (> 3x 30d p99 per module, cached hourly)
    int evaluateSingleRequestOutliers(Collection<UsageEvent> events) throws SQLException {
        TokenPulseProperties.OutlierProperties cfg = properties.getAnomaly().getOutlier();
        int count = 0;
        Instant now = Instant.now();
        for (UsageEvent e : events) {
            long totalTokens = e.inputUncached() + e.cacheRead() + e.cacheWrite() + e.output();
            if (totalTokens <= 0) {
                continue;
            }
            CachedP99 stats = getOrComputeModuleP99(e.module(), cfg.getWindowDays());
            if (stats.sampleCount < cfg.getMinSamples() || stats.p99Tokens <= 0.0) {
                continue;
            }
            double threshold = stats.p99Tokens * cfg.getP99Multiplier();
            if (totalTokens > threshold) {
                double multiple = totalTokens / stats.p99Tokens;
                String id = RULE_SINGLE_OUTLIER + ":" + e.module() + ":" + sanitizeIdPart(e.eventId());
                recordAndNotify(new AnomalyRecord(
                        id, RULE_SINGLE_OUTLIER, "info", e.ts(), e.ts(),
                        e.module(), e.model(), "tokens", totalTokens, stats.p99Tokens, multiple, now, false));
                count++;
            }
        }
        return count;
    }

    private int evaluateDayOutliersFromDb(Instant from, Instant to) throws SQLException {
        TokenPulseProperties.OutlierProperties cfg = properties.getAnomaly().getOutlier();
        int count = 0;
        Instant now = Instant.now();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT event_id, ts, module, model,
                            (input_uncached + cache_read + cache_write + output) AS total_tokens
                     FROM usage_event
                     WHERE ts >= ? AND ts < ?
                     ORDER BY total_tokens DESC
                     LIMIT 200
                     """)) {
            ps.setObject(1, LocalDateTime.ofInstant(from, ZoneOffset.UTC));
            ps.setObject(2, LocalDateTime.ofInstant(to, ZoneOffset.UTC));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String eventId = rs.getString(1);
                    Instant ts = rs.getObject(2, LocalDateTime.class).toInstant(ZoneOffset.UTC);
                    String module = rs.getString(3);
                    String model = rs.getString(4);
                    long totalTokens = rs.getLong(5);
                    CachedP99 stats = getOrComputeModuleP99(module, cfg.getWindowDays());
                    if (stats.sampleCount >= cfg.getMinSamples()
                            && stats.p99Tokens > 0.0
                            && totalTokens > stats.p99Tokens * cfg.getP99Multiplier()) {
                        String id = RULE_SINGLE_OUTLIER + ":" + module + ":" + sanitizeIdPart(eventId);
                        recordAndNotify(new AnomalyRecord(
                                id, RULE_SINGLE_OUTLIER, "info", ts, ts,
                                module, model, "tokens", totalTokens, stats.p99Tokens,
                                totalTokens / stats.p99Tokens, now, false));
                        count++;
                    }
                }
            }
        }
        return count;
    }

    // Rule 4: Cache hit rate drop (>= 30 percentage points below 7d baseline, hour total input >= 1M)
    int evaluateCacheHitDrop(LocalDateTime targetUtcHour) throws SQLException {
        TokenPulseProperties.CacheDropProperties cfg = properties.getAnomaly().getCacheDrop();
        LocalDateTime baseStart = targetUtcHour.minusDays(cfg.getBaselineDays());

        Map<String, InputTotals> current = loadInputTotalsByModule(targetUtcHour, targetUtcHour.plusHours(1));
        if (current.isEmpty()) {
            return 0;
        }
        Map<String, InputTotals> baseline = loadInputTotalsByModule(baseStart, targetUtcHour);
        Instant winStart = targetUtcHour.toInstant(ZoneOffset.UTC);
        Instant winEnd = targetUtcHour.plusHours(1).toInstant(ZoneOffset.UTC);
        Instant now = Instant.now();
        int count = 0;

        for (Map.Entry<String, InputTotals> entry : current.entrySet()) {
            String module = entry.getKey();
            InputTotals curr = entry.getValue();
            if (curr.totalInput() < cfg.getMinTotalInput()) {
                continue;
            }
            InputTotals base = baseline.get(module);
            if (base == null || base.totalInput() <= 0L) {
                continue;
            }
            double currRate = curr.hitRate();
            double baseRate = base.hitRate();
            double drop = baseRate - currRate;
            if (drop >= cfg.getDropPoints()) {
                String id = RULE_CACHE_DROP + ":" + module + ":" + targetUtcHour;
                recordAndNotify(new AnomalyRecord(
                        id, RULE_CACHE_DROP, "warn", winStart, winEnd,
                        module, null, "cacheHitRate", currRate, baseRate, drop, now, false));
                count++;
            }
        }
        return count;
    }

    // Rule 5: Parse quality (> 1% bad lines per module or unreadable enabled root dir)
    int evaluateParseQuality() throws SQLException {
        TokenPulseProperties.ParseQualityProperties cfg = properties.getAnomaly().getParseQuality();
        int count = 0;
        Instant now = Instant.now();

        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT module, COALESCE(SUM(events), 0), COALESCE(SUM(parse_errors), 0)
                     FROM source_file
                     GROUP BY module
                     """)) {
            while (rs.next()) {
                String module = rs.getString(1);
                long events = rs.getLong(2);
                long errs = rs.getLong(3);
                long denom = events + errs;
                if (denom >= cfg.getMinTotalLines()) {
                    double ratio = (double) errs / (double) denom;
                    if (ratio > cfg.getErrorRatio()) {
                        String id = RULE_PARSE_QUALITY + ":" + module + ":error_ratio";
                        recordAndNotify(new AnomalyRecord(
                                id, RULE_PARSE_QUALITY, "warn", now, now,
                                module, null, "errorRatio", ratio, cfg.getErrorRatio(), ratio / cfg.getErrorRatio(), now, false));
                        count++;
                    }
                }
            }
        }

        for (Map.Entry<String, SourceProperties> entry : properties.getSources().entrySet()) {
            String module = entry.getKey();
            SourceProperties sp = entry.getValue();
            if (!sp.isEnabled()) {
                continue;
            }
            boolean unreadable = false;
            for (Path root : sp.resolvedRoots()) {
                if (Files.exists(root) && !Files.isReadable(root)) {
                    unreadable = true;
                    break;
                }
            }
            Path db = sp.resolvedDb();
            if (db != null && Files.exists(db) && !Files.isReadable(db)) {
                unreadable = true;
            }
            if (unreadable) {
                String id = RULE_PARSE_QUALITY + ":" + module + ":unreadable_dir";
                recordAndNotify(new AnomalyRecord(
                        id, RULE_PARSE_QUALITY, "warn", now, now,
                        module, null, "unreadable", 1.0, 0.0, 1.0, now, false));
                count++;
            }
        }
        return count;
    }

    // Rule 6: New unpriced model
    int evaluateUnpricedModels() throws SQLException {
        int count = 0;
        Instant now = Instant.now();
        Set<String> activeUnpriced = new HashSet<>();

        try (Connection conn = duckDb.openReadConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT model, COUNT(*), MIN(ts), MAX(ts)
                     FROM usage_event
                     WHERE cost_source = 'unpriced'
                     GROUP BY model
                     """)) {
            while (rs.next()) {
                String model = rs.getString(1);
                long reqCount = rs.getLong(2);
                Instant first = rs.getObject(3, LocalDateTime.class).toInstant(ZoneOffset.UTC);
                Instant last = rs.getObject(4, LocalDateTime.class).toInstant(ZoneOffset.UTC);
                activeUnpriced.add(model);

                String id = RULE_UNPRICED_MODEL + ":" + sanitizeIdPart(model);
                recordAndNotify(new AnomalyRecord(
                        id, RULE_UNPRICED_MODEL, "info", first, last,
                        null, model, "unpricedRequests", reqCount, 0.0, reqCount, now, false));
                count++;
            }
        }

        // Remove stale unpriced-model alerts for models that now have prices configured.
        for (AnomalyRecord existing : anomalyRepository.findAnomalies(null, true, 200)) {
            if (RULE_UNPRICED_MODEL.equals(existing.rule())
                    && existing.model() != null
                    && !activeUnpriced.contains(existing.model())) {
                anomalyRepository.deleteByRuleAndKey(RULE_UNPRICED_MODEL, existing.model(), true);
            }
        }
        return count;
    }

    private void recordAndNotify(AnomalyRecord rec) throws SQLException {
        boolean shouldNotify = anomalyRepository.upsertAndShouldNotify(rec);
        if (shouldNotify) {
            sseHub.publishAnomaly(toApiMap(rec));
        }
    }

    public Map<String, Object> toApiMap(AnomalyRecord r) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("anomalyId", r.anomalyId());
        map.put("rule", r.rule());
        map.put("severity", r.severity());
        map.put("windowStart", AggregateRepository.formatBeijing(r.windowStart()));
        map.put("windowEnd", AggregateRepository.formatBeijing(r.windowEnd()));
        map.put("module", r.module());
        map.put("model", r.model());
        map.put("metric", r.metric());
        map.put("observed", r.observed());
        map.put("expected", r.expected());
        map.put("score", Math.round(r.score() * 100.0) / 100.0);
        map.put("detectedAt", AggregateRepository.formatBeijing(r.detectedAt()));
        map.put("dismissed", r.dismissed());
        map.put("title", buildTitle(r));
        map.put("description", buildDescription(r));
        map.put("drill", buildDrillDescriptor(r));
        return map;
    }

    private static String buildTitle(AnomalyRecord r) {
        return switch (r.rule()) {
            case RULE_HOURLY_SPIKE -> ("cost".equals(r.metric()) ? "小时费用突增" : "小时 Token 突增")
                    + (r.module() != null ? " · " + r.module() : "");
            case RULE_WEEK_OVER_WEEK -> "单日费用周同比暴涨";
            case RULE_SINGLE_OUTLIER -> "单请求 Token 离群" + (r.module() != null ? " · " + r.module() : "");
            case RULE_CACHE_DROP -> "缓存命中率骤降" + (r.module() != null ? " · " + r.module() : "");
            case RULE_PARSE_QUALITY -> ("unreadable".equals(r.metric()) ? "数据源目录不可读" : "日志解析错误率偏高")
                    + (r.module() != null ? " · " + r.module() : "");
            case RULE_UNPRICED_MODEL -> "未定价模型 · " + (r.model() != null ? r.model() : "未知");
            default -> r.rule();
        };
    }

    private static String buildDescription(AnomalyRecord r) {
        return switch (r.rule()) {
            case RULE_HOURLY_SPIKE -> "cost".equals(r.metric())
                    ? String.format(Locale.US, "该小时费用 $%.2f，为前 7 天小时均值 $%.2f 的 %.1f 倍（z = %.1f）。",
                            r.observed(), r.expected(), r.expected() > 0 ? r.observed() / r.expected() : 0.0, r.score())
                    : String.format(Locale.US, "该小时消耗 %.0f tokens，显著高于前 7 天小时均值 %.0f（z = %.1f）。",
                            r.observed(), r.expected(), r.score());
            case RULE_WEEK_OVER_WEEK -> String.format(Locale.US, "当天总费用 $%.2f，较上周同一天 $%.2f 增长 %.0f%%。",
                    r.observed(), r.expected(), r.expected() > 0 ? ((r.observed() - r.expected()) / r.expected()) * 100.0 : 0.0);
            case RULE_SINGLE_OUTLIER -> String.format(Locale.US, "单次请求消耗 %.0f tokens，达到近 30 天 p99（%.0f）的 %.1f 倍。",
                    r.observed(), r.expected(), r.score());
            case RULE_CACHE_DROP -> String.format(Locale.US, "该小时缓存命中率 %.1f%%，较近 7 天基线 %.1f%% 下降 %.1f 个百分点。",
                    r.observed() * 100.0, r.expected() * 100.0, r.score() * 100.0);
            case RULE_PARSE_QUALITY -> "unreadable".equals(r.metric())
                    ? "配置的日志目录无读取权限，请检查系统目录访问设置。"
                    : String.format(Locale.US, "坏行占比 %.2f%%，超过 %.1f%% 阈值。", r.observed() * 100.0, r.expected() * 100.0);
            case RULE_UNPRICED_MODEL -> String.format(Locale.US, "共有 %.0f 条请求匹配不到单价，当前按 $0.00 统计，建议前往价格表补充。",
                    r.observed());
            default -> "";
        };
    }

    private static Map<String, Object> buildDrillDescriptor(AnomalyRecord r) {
        Map<String, Object> drill = new LinkedHashMap<>();
        switch (r.rule()) {
            case RULE_HOURLY_SPIKE -> {
                drill.put("type", "requests");
                drill.put("module", r.module());
                drill.put("from", AggregateRepository.formatBeijing(r.windowStart()));
                drill.put("to", AggregateRepository.formatBeijing(r.windowEnd()));
            }
            case RULE_WEEK_OVER_WEEK -> {
                drill.put("type", "overview");
                if (r.windowStart() != null) {
                    String day = r.windowStart().atZone(TokenPulseProperties.BEIJING_ZONE).toLocalDate().toString();
                    drill.put("day", day);
                }
                drill.put("stackBy", "model");
            }
            case RULE_SINGLE_OUTLIER -> {
                drill.put("type", "request");
                String prefix = RULE_SINGLE_OUTLIER + ":" + r.module() + ":";
                String eventId = r.anomalyId() != null && r.anomalyId().startsWith(prefix)
                        ? r.anomalyId().substring(prefix.length())
                        : null;
                drill.put("eventId", eventId);
            }
            case RULE_CACHE_DROP -> {
                drill.put("type", "sessions");
                drill.put("module", r.module());
                drill.put("from", AggregateRepository.formatBeijing(r.windowStart()));
                drill.put("to", AggregateRepository.formatBeijing(r.windowEnd()));
            }
            case RULE_PARSE_QUALITY -> {
                drill.put("type", "sources");
                drill.put("module", r.module());
            }
            case RULE_UNPRICED_MODEL -> {
                drill.put("type", "pricing");
                drill.put("model", r.model());
            }
            default -> drill.put("type", "overview");
        }
        return drill;
    }

    private CachedP99 getOrComputeModuleP99(String module, int windowDays) throws SQLException {
        long nowMs = System.currentTimeMillis();
        CachedP99 cached = p99Cache.get(module);
        if (cached != null && (nowMs - cached.cachedAtMs) < P99_CACHE_TTL_MS) {
            return cached;
        }
        LocalDateTime cutoff = LocalDateTime.ofInstant(
                Instant.now().minus(windowDays, ChronoUnit.DAYS), ZoneOffset.UTC);
        long sampleCount = 0L;
        double p99 = 0.0;
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT COUNT(*),
                            COALESCE(quantile_cont(input_uncached + cache_read + cache_write + output, 0.99), 0)
                     FROM usage_event
                     WHERE module = ? AND ts >= ?
                     """)) {
            ps.setString(1, module);
            ps.setObject(2, cutoff);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    sampleCount = rs.getLong(1);
                    p99 = rs.getDouble(2);
                }
            }
        }
        CachedP99 fresh = new CachedP99(sampleCount, p99, nowMs);
        p99Cache.put(module, fresh);
        return fresh;
    }

    private Map<String, HourTotals> loadHourlyModuleTotals(LocalDateTime fromUtc, LocalDateTime toUtc) throws SQLException {
        Map<String, HourTotals> map = new HashMap<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT module,
                            COALESCE(SUM(input_uncached + cache_read + cache_write + output), 0),
                            COALESCE(SUM(cost_usd), 0)
                     FROM agg_hourly
                     WHERE hour >= ? AND hour < ?
                     GROUP BY module
                     """)) {
            ps.setObject(1, fromUtc);
            ps.setObject(2, toUtc);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(rs.getString(1), new HourTotals(rs.getDouble(2), rs.getDouble(3)));
                }
            }
        }
        return map;
    }

    private Map<String, List<HourTotals>> loadHourlySeriesByModule(LocalDateTime fromUtc, LocalDateTime toUtc)
            throws SQLException {
        Map<String, List<HourTotals>> map = new HashMap<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT module, hour,
                            COALESCE(SUM(input_uncached + cache_read + cache_write + output), 0),
                            COALESCE(SUM(cost_usd), 0)
                     FROM agg_hourly
                     WHERE hour >= ? AND hour < ?
                     GROUP BY module, hour
                     """)) {
            ps.setObject(1, fromUtc);
            ps.setObject(2, toUtc);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                            .add(new HourTotals(rs.getDouble(3), rs.getDouble(4)));
                }
            }
        }
        return map;
    }

    private Map<String, InputTotals> loadInputTotalsByModule(LocalDateTime fromUtc, LocalDateTime toUtc)
            throws SQLException {
        Map<String, InputTotals> map = new HashMap<>();
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT module,
                            COALESCE(SUM(input_uncached), 0),
                            COALESCE(SUM(cache_read), 0),
                            COALESCE(SUM(cache_write), 0)
                     FROM agg_hourly
                     WHERE hour >= ? AND hour < ?
                     GROUP BY module
                     """)) {
            ps.setObject(1, fromUtc);
            ps.setObject(2, toUtc);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(rs.getString(1), new InputTotals(rs.getLong(2), rs.getLong(3), rs.getLong(4)));
                }
            }
        }
        return map;
    }

    private double loadTotalCostBetween(Instant from, Instant to) throws SQLException {
        try (Connection conn = duckDb.openReadConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT COALESCE(SUM(cost_usd), 0)
                     FROM agg_hourly
                     WHERE hour >= ? AND hour < ?
                     """)) {
            ps.setObject(1, LocalDateTime.ofInstant(from, ZoneOffset.UTC));
            ps.setObject(2, LocalDateTime.ofInstant(to, ZoneOffset.UTC));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDouble(1) : 0.0;
            }
        }
    }

    private static String sanitizeIdPart(String raw) {
        return raw == null ? "" : raw.replace('/', '_');
    }

    private static Stats computeRollingStats(List<HourTotals> nonZeroHours, int windowSize, boolean useTokens) {
        double sum = 0.0;
        double sumSq = 0.0;
        for (HourTotals ht : nonZeroHours) {
            double v = useTokens ? ht.tokens : ht.costUsd;
            sum += v;
            sumSq += v * v;
        }
        double mean = sum / windowSize;
        double variance = Math.max(0.0, (sumSq / windowSize) - (mean * mean));
        return new Stats(mean, Math.sqrt(variance));
    }

    private void safeEvaluateRecentWindow() {
        try {
            LocalDate today = LocalDate.now(TokenPulseProperties.BEIJING_ZONE);
            evaluateFullDayNow(today);
            evaluateFullDayNow(today.minusDays(1));
        } catch (Exception ex) {
            log.warn("Initial anomaly scan failed: {}", ex.getMessage());
        }
    }

    private void scheduleNextMidnightRecompute() {
        ZonedDateTime nowBjt = ZonedDateTime.now(TokenPulseProperties.BEIJING_ZONE);
        ZonedDateTime nextRun = nowBjt.toLocalDate().plusDays(1)
                .atTime(0, 5)
                .atZone(TokenPulseProperties.BEIJING_ZONE);
        long delaySeconds = Math.max(60L, Duration.between(nowBjt, nextRun).getSeconds());
        executor.schedule(() -> {
            try {
                LocalDate yesterday = LocalDate.now(TokenPulseProperties.BEIJING_ZONE).minusDays(1);
                int n = evaluateFullDayNow(yesterday);
                log.info("Daily anomaly recompute for {} finished ({} matches checked)", yesterday, n);
            } catch (Exception ex) {
                log.warn("Daily anomaly recompute failed: {}", ex.getMessage());
            } finally {
                scheduleNextMidnightRecompute();
            }
        }, delaySeconds, TimeUnit.SECONDS);
    }

    public void awaitIdle() {
        try {
            executor.submit(() -> {}).get();
        } catch (Exception ignored) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public record ColdStartStatus(long historyHours, boolean spikeReady, boolean weekOverWeekReady) {
    }

    private record CachedP99(long sampleCount, double p99Tokens, long cachedAtMs) {
    }

    private record HourTotals(double tokens, double costUsd) {
    }

    private record Stats(double mean, double stdDev) {
    }

    private record InputTotals(long inputUncached, long cacheRead, long cacheWrite) {
        long totalInput() {
            return inputUncached + cacheRead + cacheWrite;
        }

        double hitRate() {
            long tot = totalInput();
            return tot <= 0L ? 0.0 : (double) cacheRead / (double) tot;
        }
    }
}
