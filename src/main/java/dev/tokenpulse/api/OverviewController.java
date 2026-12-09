package dev.tokenpulse.api;

import dev.tokenpulse.store.AggregateRepository;
import dev.tokenpulse.store.AggregateRepository.OverviewTotals;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class OverviewController {

    private final AggregateRepository aggregateRepository;

    public OverviewController(AggregateRepository aggregateRepository) {
        this.aggregateRepository = aggregateRepository;
    }

    @GetMapping("/meta")
    public Map<String, Object> meta() throws SQLException {
        return aggregateRepository.fetchMeta();
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) List<String> modules,
            @RequestParam(required = false) List<String> models,
            @RequestParam(required = false) List<String> projects,
            @RequestParam(required = false) String subagent) throws SQLException {

        QueryFilter filter = QueryFilter.parse(from, to, modules, models, projects, subagent);
        OverviewTotals curr = aggregateRepository.fetchOverviewTotals(filter);
        OverviewTotals prev = aggregateRepository.fetchOverviewTotals(filter.previousPeriod());
        List<Map<String, Object>> series = aggregateRepository.fetchTimeseries(filter, "tokens", null, "none");

        List<Long> totalSpark = new ArrayList<>(series.size());
        List<Long> inputSpark = new ArrayList<>(series.size());
        List<Long> outputSpark = new ArrayList<>(series.size());
        List<Long> cacheReadSpark = new ArrayList<>(series.size());
        List<Long> cacheWriteSpark = new ArrayList<>(series.size());
        List<BigDecimal> costSpark = new ArrayList<>(series.size());
        for (Map<String, Object> pt : series) {
            totalSpark.add(((Number) pt.get("totalTokens")).longValue());
            inputSpark.add(((Number) pt.get("inputUncached")).longValue());
            outputSpark.add(((Number) pt.get("output")).longValue());
            cacheReadSpark.add(((Number) pt.get("cacheRead")).longValue());
            cacheWriteSpark.add(((Number) pt.get("cacheWrite")).longValue());
            costSpark.add((BigDecimal) pt.get("costUsd"));
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalTokens", metricEntry(curr.totalTokens(), prev.totalTokens(), totalSpark));
        metrics.put("inputUncached", metricEntry(curr.inputUncached(), prev.inputUncached(), inputSpark));
        metrics.put("output", metricEntry(curr.output(), prev.output(), outputSpark));
        metrics.put("cacheRead", metricEntry(curr.cacheRead(), prev.cacheRead(), cacheReadSpark));
        metrics.put("cacheWrite", metricEntry(curr.cacheWrite(), prev.cacheWrite(), cacheWriteSpark));

        Map<String, Object> costMetric = metricEntry(
                curr.costUsd().setScale(6, RoundingMode.HALF_UP),
                prev.costUsd().setScale(6, RoundingMode.HALF_UP),
                costSpark);
        costMetric.put("unpricedRequests", curr.unpricedRequests());
        metrics.put("costUsd", costMetric);

        metrics.put("requests", metricEntry(curr.requests(), prev.requests(), null));
        metrics.put("cacheHitRate", metricEntry(curr.cacheHitRate(), prev.cacheHitRate(), null));
        metrics.put("sessions", metricEntry(curr.sessions(), prev.sessions(), null));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("range", Map.of("from", filter.fromIsoBeijing(), "to", filter.toIsoBeijing()));
        res.put("metrics", metrics);
        return res;
    }

    @GetMapping("/timeseries")
    public Map<String, Object> timeseries(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) List<String> modules,
            @RequestParam(required = false) List<String> models,
            @RequestParam(required = false) List<String> projects,
            @RequestParam(required = false) String subagent,
            @RequestParam(defaultValue = "tokens") String metric,
            @RequestParam(required = false) String bucket,
            @RequestParam(defaultValue = "tokenType") String stackBy,
            @RequestParam(required = false) String compare) throws SQLException {

        QueryFilter filter = QueryFilter.parse(from, to, modules, models, projects, subagent);
        List<Map<String, Object>> points = aggregateRepository.fetchTimeseries(filter, metric, bucket, stackBy);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("range", Map.of("from", filter.fromIsoBeijing(), "to", filter.toIsoBeijing()));
        res.put("metric", metric);
        res.put("stackBy", stackBy);
        res.put("points", points);
        if ("prev".equalsIgnoreCase(compare)) {
            QueryFilter prevFilter = filter.previousPeriod();
            res.put("previousRange", Map.of("from", prevFilter.fromIsoBeijing(), "to", prevFilter.toIsoBeijing()));
            res.put("previousPoints", aggregateRepository.fetchTimeseries(prevFilter, metric, bucket, "none"));
        }
        return res;
    }

    @GetMapping("/breakdown")
    public Map<String, Object> breakdown(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) List<String> modules,
            @RequestParam(required = false) List<String> models,
            @RequestParam(required = false) List<String> projects,
            @RequestParam(required = false) String subagent,
            @RequestParam(defaultValue = "model") String dim,
            @RequestParam(defaultValue = "cost") String metric,
            @RequestParam(defaultValue = "20") int limit) throws SQLException {

        QueryFilter filter = QueryFilter.parse(from, to, modules, models, projects, subagent);
        return aggregateRepository.fetchBreakdown(filter, dim, metric, limit);
    }

    @GetMapping("/heatmap")
    public Map<String, Object> heatmap(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) List<String> modules,
            @RequestParam(required = false) List<String> models,
            @RequestParam(required = false) List<String> projects,
            @RequestParam(required = false) String subagent,
            @RequestParam(defaultValue = "tokens") String metric,
            @RequestParam(defaultValue = "sum") String agg) throws SQLException {

        QueryFilter filter = QueryFilter.parse(from, to, modules, models, projects, subagent);
        return aggregateRepository.fetchHeatmap(filter, metric, agg);
    }

    @GetMapping("/search")
    public Map<String, Object> search(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "20") int limit) throws SQLException {
        return aggregateRepository.search(q, limit);
    }

    private static Map<String, Object> metricEntry(Number value, Number prev, List<?> spark) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("value", value);
        map.put("prev", prev);
        double currD = value == null ? 0.0 : value.doubleValue();
        double prevD = prev == null ? 0.0 : prev.doubleValue();
        Double changeRate = prevD > 0.0 ? Math.round(((currD - prevD) / prevD) * 10_000.0) / 10_000.0 : null;
        map.put("changeRate", changeRate);
        if (spark != null) {
            map.put("spark", spark);
        }
        return map;
    }
}
