package dev.tokenpulse.store;

import java.time.Instant;

public record ParseErrorRecord(
        int fileId,
        long lineNo,
        long byteOffset,
        String code,
        String message,
        Instant seenAt
) {
}
