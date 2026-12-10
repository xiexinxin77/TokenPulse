package dev.tokenpulse.anomaly;

import java.time.Instant;

public record AnomalyRecord(
        String anomalyId,
        String rule,
        String severity,
        Instant windowStart,
        Instant windowEnd,
        String module,
        String model,
        String metric,
        double observed,
        double expected,
        double score,
        Instant detectedAt,
        boolean dismissed
) {
    public static int severityRank(String severity) {
        if (severity == null) {
            return 0;
        }
        return switch (severity) {
            case "critical" -> 3;
            case "warn" -> 2;
            case "info" -> 1;
            default -> 0;
        };
    }
}
