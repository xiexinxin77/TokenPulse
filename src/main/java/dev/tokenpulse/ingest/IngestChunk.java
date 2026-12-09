package dev.tokenpulse.ingest;

import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.ParseErrorRecord;
import dev.tokenpulse.store.SourceFileState;

import java.util.List;

public record IngestChunk(
        List<UsageEvent> events,
        List<ParseErrorRecord> parseErrors,
        SourceFileState checkpoint
) {
}
