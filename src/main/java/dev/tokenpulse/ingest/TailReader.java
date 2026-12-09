package dev.tokenpulse.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.source.LineParser;
import dev.tokenpulse.source.LineRef;
import dev.tokenpulse.source.LineResult;
import dev.tokenpulse.source.SourceAdapter;
import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.ParseErrorRecord;
import dev.tokenpulse.store.SourceFileState;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class TailReader {

    public static final int DEFAULT_CHUNK_EVENTS = 5_000;
    private static final int READ_BUFFER_SIZE = 64 * 1024;

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final long tailTimeoutSeconds;
    private final int maxEventsPerChunk;

    public TailReader(ObjectMapper objectMapper, Clock clock, long tailTimeoutSeconds) {
        this(objectMapper, clock, tailTimeoutSeconds, DEFAULT_CHUNK_EVENTS);
    }

    public TailReader(ObjectMapper objectMapper, Clock clock, long tailTimeoutSeconds, int maxEventsPerChunk) {
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.tailTimeoutSeconds = tailTimeoutSeconds;
        this.maxEventsPerChunk = maxEventsPerChunk;
    }

    /**
     * Incrementally reads complete lines from {@code state.byteOffset()} in read-only mode.
     * Emits one or more {@link IngestChunk}s with updated checkpoints and returns the final state.
     */
    public SourceFileState readIncremental(
            SourceAdapter adapter,
            Path file,
            SourceFileState state,
            FileMeta meta,
            Consumer<IngestChunk> chunkConsumer) throws IOException {

        JsonNode savedParserState = parseSavedState(state.parserStateJson());
        LineParser parser = adapter.open(file, savedParserState);

        long currentOffset = state.byteOffset();
        long currentLineNo = state.lineNo();
        long totalEvents = state.events();
        long totalSkipped = state.skipped();
        long totalErrors = state.parseErrors();

        List<UsageEvent> pendingEvents = new ArrayList<>();
        List<ParseErrorRecord> pendingErrors = new ArrayList<>();

        ByteArrayOutputStream lineBytes = new ByteArrayOutputStream(1024);
        long lineStartOffset = currentOffset;
        boolean emittedAny = false;

        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            channel.position(currentOffset);
            ByteBuffer buf = ByteBuffer.allocate(READ_BUFFER_SIZE);

            while (true) {
                buf.clear();
                int bytesRead = channel.read(buf);
                if (bytesRead <= 0) {
                    break;
                }
                buf.flip();
                byte[] arr = buf.array();
                int limit = buf.limit();
                int chunkStart = 0;

                for (int i = 0; i < limit; i++) {
                    if (arr[i] == '\n') {
                        if (i > chunkStart) {
                            lineBytes.write(arr, chunkStart, i - chunkStart);
                        }
                        long rawLineBytesWithNewline = lineBytes.size() + 1L;
                        byte[] raw = lineBytes.toByteArray();
                        int payloadLen = stripTrailingCarriageReturn(raw);
                        String lineStr = new String(raw, 0, payloadLen, StandardCharsets.UTF_8);

                        currentLineNo++;
                        LineRef ref = new LineRef(file, state.fileId(), lineStartOffset, currentLineNo, payloadLen);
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
                                        state.fileId(), currentLineNo, lineStartOffset,
                                        res.errorCode(), res.errorMessage(), now));
                            }
                        }

                        currentOffset = lineStartOffset + rawLineBytesWithNewline;
                        lineStartOffset = currentOffset;
                        lineBytes.reset();
                        chunkStart = i + 1;

                        if (pendingEvents.size() >= maxEventsPerChunk) {
                            SourceFileState midState = buildState(
                                    state, meta, currentOffset, currentLineNo, parser.state(),
                                    totalEvents, totalSkipped, totalErrors, now);
                            chunkConsumer.accept(new IngestChunk(
                                    List.copyOf(pendingEvents),
                                    List.copyOf(pendingErrors),
                                    midState));
                            pendingEvents.clear();
                            pendingErrors.clear();
                            emittedAny = true;
                        }
                    }
                }
                if (chunkStart < limit) {
                    lineBytes.write(arr, chunkStart, limit - chunkStart);
                }
            }
        }

        Instant now = clock.instant();
        // Handle incomplete trailing bytes without a newline
        if (lineBytes.size() > 0 && isTailTimedOut(meta.mtime(), now)) {
            byte[] raw = lineBytes.toByteArray();
            int payloadLen = stripTrailingCarriageReturn(raw);
            String tailStr = new String(raw, 0, payloadLen, StandardCharsets.UTF_8);

            currentLineNo++;
            LineRef ref = new LineRef(file, state.fileId(), lineStartOffset, currentLineNo, payloadLen);
            LineResult res = parser.parse(tailStr, ref);
            switch (res.kind()) {
                case EVENT -> {
                    pendingEvents.add(res.event());
                    totalEvents++;
                }
                case SKIP -> totalSkipped++;
                case ERROR -> {
                    totalErrors++;
                    pendingErrors.add(new ParseErrorRecord(
                            state.fileId(), currentLineNo, lineStartOffset,
                            "truncated_tail", "incomplete trailing line timed out", now));
                }
            }
            currentOffset = lineStartOffset + raw.length;
        }

        SourceFileState finalState = buildState(
                state, meta, currentOffset, currentLineNo, parser.state(),
                totalEvents, totalSkipped, totalErrors, now);

        boolean stateChanged = currentOffset != state.byteOffset()
                || currentLineNo != state.lineNo()
                || meta.size() != state.size()
                || !sameKey(meta.fileKey(), state.fileKey())
                || !"active".equals(state.status());

        if (!pendingEvents.isEmpty() || !pendingErrors.isEmpty() || stateChanged || !emittedAny) {
            chunkConsumer.accept(new IngestChunk(
                    List.copyOf(pendingEvents),
                    List.copyOf(pendingErrors),
                    finalState));
        }

        return finalState;
    }

    private boolean isTailTimedOut(Instant mtime, Instant now) {
        if (mtime == null) {
            return false;
        }
        return Duration.between(mtime, now).getSeconds() >= tailTimeoutSeconds;
    }

    private JsonNode parseSavedState(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (IOException ex) {
            return null;
        }
    }

    private SourceFileState buildState(
            SourceFileState base,
            FileMeta meta,
            long byteOffset,
            long lineNo,
            JsonNode parserState,
            long events,
            long skipped,
            long parseErrors,
            Instant now) {
        String parserStateJson = parserState == null || parserState.isNull() ? null : parserState.toString();
        return new SourceFileState(
                base.fileId(),
                base.module(),
                base.path(),
                base.kind(),
                meta.fileKey(),
                meta.size(),
                meta.mtime(),
                byteOffset,
                lineNo,
                parserStateJson,
                "active",
                events,
                skipped,
                parseErrors,
                now
        );
    }

    private static int stripTrailingCarriageReturn(byte[] raw) {
        int len = raw.length;
        if (len > 0 && raw[len - 1] == '\r') {
            return len - 1;
        }
        return len;
    }

    private static boolean sameKey(String a, String b) {
        if (a == null) {
            return b == null;
        }
        return a.equals(b);
    }
}
