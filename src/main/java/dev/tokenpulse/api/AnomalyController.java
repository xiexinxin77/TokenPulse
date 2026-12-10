package dev.tokenpulse.api;

import dev.tokenpulse.anomaly.AnomalyDetector;
import dev.tokenpulse.anomaly.AnomalyRecord;
import dev.tokenpulse.anomaly.AnomalyRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class AnomalyController {

    private final AnomalyRepository anomalyRepository;
    private final AnomalyDetector anomalyDetector;

    public AnomalyController(AnomalyRepository anomalyRepository, AnomalyDetector anomalyDetector) {
        this.anomalyRepository = anomalyRepository;
        this.anomalyDetector = anomalyDetector;
    }

    @GetMapping("/anomalies")
    public Map<String, Object> listAnomalies(
            @RequestParam(required = false) String severity,
            @RequestParam(defaultValue = "false") boolean includeDismissed,
            @RequestParam(defaultValue = "50") int limit) throws SQLException {

        List<AnomalyRecord> records = anomalyRepository.findAnomalies(severity, includeDismissed, limit);
        List<Map<String, Object>> items = new ArrayList<>(records.size());
        for (AnomalyRecord r : records) {
            items.add(anomalyDetector.toApiMap(r));
        }

        AnomalyDetector.ColdStartStatus cs = anomalyDetector.coldStartStatus();
        Map<String, Object> coldStart = new LinkedHashMap<>();
        coldStart.put("historyHours", cs.historyHours());
        coldStart.put("spikeReady", cs.spikeReady());
        coldStart.put("weekOverWeekReady", cs.weekOverWeekReady());

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", items);
        res.put("coldStart", coldStart);
        return res;
    }

    @PostMapping("/anomalies/{anomalyId}/dismiss")
    public Map<String, Object> dismiss(@PathVariable String anomalyId) throws SQLException {
        boolean updated = anomalyRepository.dismiss(anomalyId);
        if (!updated) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Anomaly not found: " + anomalyId);
        }
        return Map.of("anomalyId", anomalyId, "dismissed", true);
    }
}
