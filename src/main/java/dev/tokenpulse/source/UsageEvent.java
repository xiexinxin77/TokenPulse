package dev.tokenpulse.source;

import java.math.BigDecimal;
import java.time.Instant;

public record UsageEvent(
        String eventId,
        Instant ts,
        String module,
        String project,
        String cwd,
        String gitBranch,
        String sessionId,
        String model,
        String requestModel,
        boolean isSubagent,
        long inputUncached,
        long cacheRead,
        long cacheWrite,
        Long cacheWrite1h,
        long output,
        Long thinking,
        Integer latencyMs,
        Integer firstTokenMs,
        Integer statusCode,
        BigDecimal costUsd,
        String costSource,
        String priceRule,
        int fileId,
        long byteOffset,
        long lineNo,
        int lineLen,
        Instant ingestedAt
) {
    /**
     * Returns true if {@code candidate} should replace {@code current} on duplicate eventId.
     * Spec Section 4: keep the row with larger output; on tie, keep the row with later (or equal) timestamp.
     */
    public static boolean shouldReplace(UsageEvent current, UsageEvent candidate) {
        if (candidate.output() != current.output()) {
            return candidate.output() > current.output();
        }
        return !candidate.ts().isBefore(current.ts());
    }
}
