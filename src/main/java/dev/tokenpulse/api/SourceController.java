package dev.tokenpulse.api;

import dev.tokenpulse.anomaly.AnomalyDetector;
import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.ingest.FileIngestRunner;
import dev.tokenpulse.ingest.PollingScheduler;
import dev.tokenpulse.ingest.ReconcileScanner;
import dev.tokenpulse.live.SseHub;
import dev.tokenpulse.pricing.PricingService;
import dev.tokenpulse.pricing.PricingTable;
import dev.tokenpulse.store.AggregateRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class SourceController {

    private final AggregateRepository aggregateRepository;
    private final TokenPulseProperties properties;
    private final PricingService pricingService;
    private final FileIngestRunner ingestRunner;
    private final ReconcileScanner reconcileScanner;
    private final PollingScheduler pollingScheduler;
    private final SseHub sseHub;
    private final AnomalyDetector anomalyDetector;

    public SourceController(
            AggregateRepository aggregateRepository,
            TokenPulseProperties properties,
            PricingService pricingService,
            FileIngestRunner ingestRunner,
            ReconcileScanner reconcileScanner,
            PollingScheduler pollingScheduler,
            SseHub sseHub,
            AnomalyDetector anomalyDetector) {
        this.aggregateRepository = aggregateRepository;
        this.properties = properties;
        this.pricingService = pricingService;
        this.ingestRunner = ingestRunner;
        this.reconcileScanner = reconcileScanner;
        this.pollingScheduler = pollingScheduler;
        this.sseHub = sseHub;
        this.anomalyDetector = anomalyDetector;
    }

    @GetMapping("/sources")
    public Map<String, Object> listSources() throws SQLException {
        Map<String, Map<String, Object>> dbByModule = new LinkedHashMap<>();
        for (Map<String, Object> row : aggregateRepository.fetchSourcesSummary()) {
            dbByModule.put((String) row.get("module"), row);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, SourceProperties> entry : properties.getSources().entrySet()) {
            String module = entry.getKey();
            SourceProperties sp = entry.getValue();
            Map<String, Object> db = dbByModule.get(module);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("module", module);
            item.put("enabled", sp.isEnabled());
            item.put("roots", sp.getRoots());
            item.put("db", sp.getDb());
            item.put("totalFiles", db != null ? db.get("totalFiles") : 0L);
            item.put("activeFiles", db != null ? db.get("activeFiles") : 0L);
            item.put("doneFiles", db != null ? db.get("doneFiles") : 0L);
            item.put("missingFiles", db != null ? db.get("missingFiles") : 0L);
            item.put("errorFiles", db != null ? db.get("errorFiles") : 0L);
            item.put("parsedEvents", db != null ? db.get("parsedEvents") : 0L);
            item.put("skippedLines", db != null ? db.get("skippedLines") : 0L);
            item.put("parseErrors", db != null ? db.get("parseErrors") : 0L);
            item.put("lastIngested", db != null ? db.get("lastIngested") : null);
            result.add(item);
        }
        return Map.of("items", result);
    }

    @GetMapping("/sources/{module}/errors")
    public Map<String, Object> sourceErrors(
            @PathVariable String module,
            @RequestParam(defaultValue = "100") int limit) throws SQLException {
        List<Map<String, Object>> items = aggregateRepository.fetchSourceErrors(module, limit);
        return Map.of("module", module, "items", items);
    }

    @PostMapping("/sources/{module}/rescan")
    public Map<String, Object> rescan(@PathVariable String module) throws SQLException {
        if (!properties.getSources().containsKey(module)) {
            throw new IllegalArgumentException("Unknown source module: " + module);
        }
        int resetFiles = aggregateRepository.resetModuleCheckpoints(module);
        ingestRunner.clearCache();
        pollingScheduler.clearCache();
        reconcileScanner.reconcileNow();
        pollingScheduler.pollAllNow();
        ingestRunner.awaitIdleAndFlush();
        sseHub.publishSourceStatus(Map.of("phase", "rescanned", "module", module, "resetFiles", resetFiles));
        sseHub.publishAggregatesRebuilt("rescan:" + module);
        return Map.of("module", module, "resetFiles", resetFiles, "status", "rescanned");
    }

    @GetMapping("/pricing")
    public Map<String, Object> getPricing() throws SQLException {
        PricingTable table = pricingService.getPricingTable();
        List<String> unpricedModels = pricingService.findUnpricedModels();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("version", table.version());
        res.put("rules", table.rules());
        res.put("unpricedModels", unpricedModels);
        return res;
    }

    @PutMapping("/pricing")
    public Map<String, Object> updatePricing(@RequestBody PricingTable table) throws IOException, SQLException {
        PricingService.RecomputeResult result = pricingService.saveAndRecompute(table);
        anomalyDetector.scheduleUnpricedAndQualityRefresh();
        sseHub.publishAggregatesRebuilt("pricing-updated");
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("version", result.pricing().version());
        res.put("rules", result.pricing().rules());
        res.put("updatedEvents", result.updatedEvents());
        res.put("unpricedModels", pricingService.findUnpricedModels());
        return res;
    }
}
