package dev.tokenpulse.store;

import java.time.Instant;

public record SourceFileState(
        int fileId,
        String module,
        String path,
        String kind,
        String fileKey,
        long size,
        Instant mtime,
        long byteOffset,
        long lineNo,
        String parserStateJson,
        String status,
        long events,
        long skipped,
        long parseErrors,
        Instant lastIngested
) {
    public SourceFileState withMissing(Instant now) {
        return new SourceFileState(
                fileId,
                module,
                path,
                kind,
                fileKey,
                size,
                mtime,
                byteOffset,
                lineNo,
                parserStateJson,
                "missing",
                events,
                skipped,
                parseErrors,
                now
        );
    }

    public SourceFileState resetForReread(String newFileKey, long newSize, Instant newMtime) {
        return new SourceFileState(
                fileId,
                module,
                path,
                kind,
                newFileKey,
                newSize,
                newMtime,
                0L,
                0L,
                null,
                "active",
                events,
                skipped,
                parseErrors,
                lastIngested
        );
    }
}
