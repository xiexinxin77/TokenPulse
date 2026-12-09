package dev.tokenpulse.source;

import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.ingest.IngestChunk;
import dev.tokenpulse.store.SourceFileState;

import java.util.function.Consumer;

/**
 * SPI for non-append-file data sources polled by watermark (e.g., SQLite cc-switch proxy logs).
 */
public interface PollingSourceAdapter {

    String moduleId();

    /**
     * Polls new records since {@code savedState} and emits zero or more {@link IngestChunk}s.
     *
     * @return updated checkpoint state
     */
    SourceFileState poll(
            SourceProperties properties,
            SourceFileState savedState,
            int fileIdIfNew,
            Consumer<IngestChunk> chunkConsumer);
}
