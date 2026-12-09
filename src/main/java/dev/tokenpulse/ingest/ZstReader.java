package dev.tokenpulse.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.luben.zstd.ZstdInputStream;
import dev.tokenpulse.source.LineParser;
import dev.tokenpulse.source.LineRef;
import dev.tokenpulse.source.LineResult;
import dev.tokenpulse.source.SourceAdapter;
import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.ParseErrorRecord;
import dev.tokenpulse.store.SourceFileState;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Streaming read-only reader for archived {@code .jsonl.zst} files (Section 6).
 * Tracks decompressed byte offsets and marks the file checkpoint as {@code done} upon completion.
 */
public class ZstReader {

    private static final int READ_BUFFER_SIZE = 64 * 1024;
    private static final int MAX_EVENTS_PER_CHUNK = 5_000;

    private final Clock clock;

    public ZstReader(Clock clock) {
        this.clock = clock;
    }

    public SourceFileState readArchive(
            SourceAdapter adapter,
            Path file,
            SourceFileState baseState,
            FileMeta meta,
            Consumer<IngestChunk> chunkConsumer) throws IOException {

        LineParser parser = adapter.open(file, null);

        long decompressedOffset = 0L;
        long lineNo = 0L;
        long totalEvents = 0L;
        long totalSkipped = 0L;
        long totalErrors = 0L;

        List<UsageEvent> pendingEvents = new ArrayList<>();
        List<ParseErrorRecord> pendingErrors = new ArrayList<>();
        ByteArrayOutputStream lineBytes = new ByteArrayOutputStream(1024);
        long lineStartOffset = 0L;

        try (InputStream rawIn = new BufferedInputStream(Files.newInputStream(file, StandardOpenOption.READ));
             ZstdInputStream zstIn = new ZstdInputStream(rawIn)) {
            byte[] buf = new byte[READ_BUFFER_SIZE];
            int bytesRead;
            while ((bytesRead = zstIn.read(buf)) != -1) {
                int chunkStart = 0;
                for (int i = 0; i < bytesRead; i++) {
                    if (buf[i] == '\n') {
                        if (i > chunkStart) {
                            lineBytes.write(buf, chunkStart, i - chunkStart);
                        }
                        long rawLineBytesWithNewline = lineBytes.size() + 1L;
                        byte[] raw = lineBytes.toByteArray();
                        int payloadLen = stripTrailingCr(raw);
                        String lineStr = new String(raw, 0, payloadLen, StandardCharsets.UTF_8);

                        lineNo++;
                        LineRef ref = new LineRef(file, baseState.fileId(), lineStartOffset, lineNo, payloadLen);
                        LineResult res = parser.parse(lineStr, ref);
                        Instant now = clock.instant();

                        switch (res.kind()) {
                            case EVENT -> {
                                pendingEvents.add(res.event());
                                totalEvents++;
                            }
                            case SKIP -> totalSkipped++;
                            case ERROR -> {
                                totalErrors++;
                                pendingErrors.add(new ParseErrorRecord(
                                        baseState.fileId(), lineNo, lineStartOffset,
                                        res.errorCode(), res.errorMessage(), now));
                            }
                        }

                        decompressedOffset = lineStartOffset + rawLineBytesWithNewline;
                        lineStartOffset = decompressedOffset;
                        lineBytes.reset();
                        chunkStart = i + 1;

                        if (pendingEvents.size() >= MAX_EVENTS_PER_CHUNK) {
                            SourceFileState midState = buildState(
                                    baseState, meta, decompressedOffset, lineNo, parser.state(),
                                    "active", totalEvents, totalSkipped, totalErrors, now);
                            chunkConsumer.accept(new IngestChunk(
                                    List.copyOf(pendingEvents),
                                    List.copyOf(pendingErrors),
                                    midState));
                            pendingEvents.clear();
                            pendingErrors.clear();
                        }
                    }
                }
                if (chunkStart < bytesRead) {
                    lineBytes.write(buf, chunkStart, bytesRead - chunkStart);
                }
            }
        }

        // Handle final line if archive does not end with a trailing newline.
        if (lineBytes.size() > 0) {
            byte[] raw = lineBytes.toByteArray();
            int payloadLen = stripTrailingCr(raw);
            String lineStr = new String(raw, 0, payloadLen, StandardCharsets.UTF_8);

            lineNo++;
            LineRef ref = new LineRef(file, baseState.fileId(), lineStartOffset, lineNo, payloadLen);
            LineResult res = parser.parse(lineStr, ref);
            Instant now = clock.instant();
            switch (res.kind()) {
                case EVENT -> {
                    pendingEvents.add(res.event());
                    totalEvents++;
                }
                case SKIP -> totalSkipped++;
                case ERROR -> {
                    totalErrors++;
                    pendingErrors.add(new ParseErrorRecord(
                            baseState.fileId(), lineNo, lineStartOffset,
                            res.errorCode(), res.errorMessage(), now));
                }
            }
            decompressedOffset = lineStartOffset + raw.length;
        }

        Instant now = clock.instant();
        SourceFileState doneState = buildState(
                baseState, meta, decompressedOffset, lineNo, parser.state(),
                "done", totalEvents, totalSkipped, totalErrors, now);

        chunkConsumer.accept(new IngestChunk(
                List.copyOf(pendingEvents),
                List.copyOf(pendingErrors),
                doneState));

        return doneState;
    }

    private static SourceFileState buildState(
            SourceFileState base,
            FileMeta meta,
            long decompressedOffset,
            long lineNo,
            JsonNode parserState,
            String status,
            long events,
            long skipped,
            long parseErrors,
            Instant now) {
        String parserStateJson = parserState == null || parserState.isNull() ? null : parserState.toString();
        return new SourceFileState(
                base.fileId(),
                base.module(),
                base.path(),
                "zst",
                meta.fileKey(),
                meta.size(),
                meta.mtime(),
                decompressedOffset,
                lineNo,
                parserStateJson,
                status,
                events,
                skipped,
                parseErrors,
                now
        );
    }

    private static int stripTrailingCr(byte[] raw) {
        int len = raw.length;
        if (len > 0 && raw[len - 1] == '\r') {
            return len - 1;
        }
        return len;
    }
}
