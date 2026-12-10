package dev.tokenpulse.anomaly;

import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.EventRepository;
import dev.tokenpulse.store.ParseErrorRecord;
import dev.tokenpulse.store.SourceFileState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tokenpulse.open-browser=false",
        "ingest.enabled=false",
        "sources.claude-code.enabled=false",
        "sources.codex.enabled=false",
        "sources.antigravity.enabled=false",
        "sources.claude-desktop.enabled=false"
})
@AutoConfigureMockMvc
class AnomalyDetectorTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("tokenpulse.data-dir", () -> tempDir.resolve("data").toString());
    }

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private AnomalyDetector anomalyDetector;

    @Autowired
    private AnomalyRepository anomalyRepository;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void detectsAllSixRulesIdempotentlyAndRespectsDismiss() throws Exception {
        // Build 10 days of baseline data ending at a Beijing hour today so all cold-start gates are met.
        LocalDate todayBjt = LocalDate.now(TokenPulseProperties.BEIJING_ZONE);
        Instant targetHourStart = todayBjt.atTime(10, 0)
                .atZone(TokenPulseProperties.BEIJING_ZONE)
                .toInstant();

        List<UsageEvent> events = new ArrayList<>();
        int idx = 0;

        // 10 days prior baseline: 12 requests per day at 10:00 BJT (108 samples so 1 outlier stays above p99)
        for (int d = 9; d >= 1; d--) {
            Instant ts = targetHourStart.minus(d, ChronoUnit.DAYS);
            for (int k = 0; k < 12; k++) {
                events.add(makeEvent(
                        "cc:base-" + (++idx), ts.plusSeconds(k * 10L), "claude-code",
                        "claude-sonnet-4-6", 1_000, 9_000, 0, 500,
                        new BigDecimal("0.09"), "proxy"));
            }
        }

        // Target hour today:
        // - Massive hourly spike (tokens & cost) + single request outlier + cache hit drop (from 90% to 5%, input > 1M)
        // - Week-over-week cost jump: today $18 vs 7d ago ~$1.05 (delta >= $5, ratio >= 2x)
        UsageEvent spikeOutlier = makeEvent(
                "cc:outlier-huge", targetHourStart.plusSeconds(60), "claude-code",
                "claude-sonnet-4-6", 1_400_000, 50_000, 50_000, 200_000,
                new BigDecimal("18.50"), "proxy");
        events.add(spikeOutlier);

        // Unpriced model event
        UsageEvent unpriced = makeEvent(
                "cc:unpriced-1", targetHourStart.plusSeconds(120), "claude-code",
                "mystery-brand-new-model-x", 5_000, 0, 0, 1_000,
                null, "unpriced");
        events.add(unpriced);

        // Source file with > 1% parse errors (20 events, 2 parse errors -> 9.1%)
        SourceFileState sf = new SourceFileState(
                1, "claude-code", tempDir.resolve("bad.jsonl").toString(), "jsonl",
                "k1", 1024L, targetHourStart, 1024L, 22L, null, "active",
                20L, 0L, 2L, targetHourStart);
        List<ParseErrorRecord> errs = List.of(
                new ParseErrorRecord(1, 10, 200, "invalid_json", "bad json", targetHourStart),
                new ParseErrorRecord(1, 11, 300, "missing_field", "missing model", targetHourStart));

        eventRepository.commitBatch(events, Map.of(1, errs), List.of(sf));
        anomalyDetector.awaitIdle();

        LocalDateTime targetUtcHour = LocalDateTime.ofInstant(targetHourStart, ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);
        anomalyDetector.evaluateIncrementalNow(Set.of(targetUtcHour), List.of(spikeOutlier, unpriced));

        List<AnomalyRecord> all = anomalyRepository.findAnomalies(null, true, 100);
        Set<String> rules = all.stream().map(AnomalyRecord::rule).collect(java.util.stream.Collectors.toSet());
        assertThat(rules).containsExactlyInAnyOrder(
                AnomalyDetector.RULE_HOURLY_SPIKE,
                AnomalyDetector.RULE_WEEK_OVER_WEEK,
                AnomalyDetector.RULE_SINGLE_OUTLIER,
                AnomalyDetector.RULE_CACHE_DROP,
                AnomalyDetector.RULE_PARSE_QUALITY,
                AnomalyDetector.RULE_UNPRICED_MODEL
        );

        int countBefore = all.size();
        // Re-running must be idempotent (same row count)
        anomalyDetector.evaluateIncrementalNow(Set.of(targetUtcHour), List.of(spikeOutlier, unpriced));
        assertThat(anomalyRepository.findAnomalies(null, true, 100)).hasSize(countBefore);

        // API list + dismiss + verify dismissed stays hidden even after re-evaluation
        String targetId = all.get(0).anomalyId();
        mockMvc.perform(get("/api/v1/anomalies").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coldStart.spikeReady").value(true))
                .andExpect(jsonPath("$.coldStart.weekOverWeekReady").value(true))
                .andExpect(jsonPath("$.items.length()").value(countBefore));

        mockMvc.perform(post("/api/v1/anomalies/{id}/dismiss", targetId)
                        .header("Host", "127.0.0.1")
                        .header("X-TokenPulse", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dismissed").value(true));

        anomalyDetector.evaluateIncrementalNow(Set.of(targetUtcHour), List.of(spikeOutlier, unpriced));
        mockMvc.perform(get("/api/v1/anomalies").header("Host", "127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(countBefore - 1));
    }

    private static UsageEvent makeEvent(
            String id, Instant ts, String module, String model,
            long inU, long cr, long cw, long out,
            BigDecimal costUsd, String costSource) {
        return new UsageEvent(
                id, ts, module, "TokenPulse", "/tmp/TokenPulse", "main", "sess-1",
                model, null, false, inU, cr, cw, null, out, null,
                null, null, null, costUsd, costSource, null,
                1, 0L, 1L, 100, ts);
    }
}
