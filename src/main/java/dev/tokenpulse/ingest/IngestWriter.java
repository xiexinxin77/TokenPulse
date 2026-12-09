package dev.tokenpulse.ingest;

import dev.tokenpulse.source.UsageEvent;
import dev.tokenpulse.store.EventRepository;
import dev.tokenpulse.store.ParseErrorRecord;
import dev.tokenpulse.store.SourceFileState;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Component
public class IngestWriter {

    private static final Logger log = LoggerFactory.getLogger(IngestWriter.class);
    private static final int MAX_BATCH_EVENTS = 5_000;
    private static final long FLUSH_INTERVAL_MS = 500L;
    private static final int QUEUE_CAPACITY = 256;

    private final EventRepository eventRepository;
    private final BlockingQueue<QueueItem> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Thread writerThread;
    private volatile Consumer<List<SourceFileState>> failureCallback;

    public IngestWriter(EventRepository eventRepository) {
        this.eventRepository = eventRepository;
        this.writerThread = new Thread(this::runLoop, "tokenpulse-ingest-writer");
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    public void setFailureCallback(Consumer<List<SourceFileState>> failureCallback) {
        this.failureCallback = failureCallback;
    }

    public void enqueue(IngestChunk chunk) {
        if (!running.get()) {
            return;
        }
        try {
            queue.put(new QueueItem(chunk, null));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    public void enqueueMissing(SourceFileState missingState) {
        enqueue(new IngestChunk(List.of(), List.of(), missingState));
    }

    /**
     * Blocks until all items currently in the writer queue have been committed to DuckDB.
     */
    public void flush() {
        if (!running.get() && queue.isEmpty()) {
            return;
        }
        CompletableFuture<Void> barrier = new CompletableFuture<>();
        try {
            queue.put(new QueueItem(null, barrier));
            barrier.get(30, TimeUnit.SECONDS);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Failed to flush ingest writer", ex);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        try {
            queue.offer(new QueueItem(null, new CompletableFuture<>()), 5, TimeUnit.SECONDS);
            writerThread.join(10_000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void runLoop() {
        List<UsageEvent> events = new ArrayList<>();
        Map<Integer, List<ParseErrorRecord>> errorsByFile = new LinkedHashMap<>();
        Map<Integer, SourceFileState> checkpoints = new LinkedHashMap<>();
        List<CompletableFuture<Void>> barriers = new ArrayList<>();
        long batchStartNanos = 0L;

        while (running.get() || !queue.isEmpty()) {
            try {
                boolean hasPending = !events.isEmpty() || !errorsByFile.isEmpty() || !checkpoints.isEmpty();
                long waitMs = hasPending
                        ? Math.max(1L, FLUSH_INTERVAL_MS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - batchStartNanos))
                        : FLUSH_INTERVAL_MS;

                QueueItem item = queue.poll(waitMs, TimeUnit.MILLISECONDS);
                if (item != null) {
                    if (item.chunk() != null) {
                        if (!hasPending) {
                            batchStartNanos = System.nanoTime();
                        }
                        accumulate(item.chunk(), events, errorsByFile, checkpoints);
                    }
                    if (item.barrier() != null) {
                        barriers.add(item.barrier());
                    }
                    // Drain immediately available items up to batch threshold
                    while (events.size() < MAX_BATCH_EVENTS) {
                        QueueItem next = queue.poll();
                        if (next == null) {
                            break;
                        }
                        if (next.chunk() != null) {
                            if (events.isEmpty() && errorsByFile.isEmpty() && checkpoints.isEmpty()) {
                                batchStartNanos = System.nanoTime();
                            }
                            accumulate(next.chunk(), events, errorsByFile, checkpoints);
                        }
                        if (next.barrier() != null) {
                            barriers.add(next.barrier());
                        }
                    }
                }

                boolean pendingNow = !events.isEmpty() || !errorsByFile.isEmpty() || !checkpoints.isEmpty();
                boolean timeElapsed = pendingNow
                        && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - batchStartNanos) >= FLUSH_INTERVAL_MS;
                boolean shouldCommit = events.size() >= MAX_BATCH_EVENTS
                        || timeElapsed
                        || !barriers.isEmpty()
                        || (!running.get() && queue.isEmpty());

                if (shouldCommit) {
                    if (pendingNow) {
                        commitPending(events, errorsByFile, checkpoints);
                    }
                    completeBarriers(barriers, null);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ex) {
                log.error("Unexpected error in ingest writer loop: {}", ex.getMessage());
                completeBarriers(barriers, ex);
            }
        }
    }

    private void accumulate(
            IngestChunk chunk,
            List<UsageEvent> events,
            Map<Integer, List<ParseErrorRecord>> errorsByFile,
            Map<Integer, SourceFileState> checkpoints) {
        if (!chunk.events().isEmpty()) {
            events.addAll(chunk.events());
        }
        if (!chunk.parseErrors().isEmpty()) {
            int fileId = chunk.checkpoint().fileId();
            errorsByFile.computeIfAbsent(fileId, k -> new ArrayList<>()).addAll(chunk.parseErrors());
        }
        checkpoints.put(chunk.checkpoint().fileId(), chunk.checkpoint());
    }

    private void commitPending(
            List<UsageEvent> events,
            Map<Integer, List<ParseErrorRecord>> errorsByFile,
            Map<Integer, SourceFileState> checkpoints) {
        List<SourceFileState> cpSnapshot = new ArrayList<>(checkpoints.values());
        try {
            eventRepository.commitBatch(events, errorsByFile, cpSnapshot);
        } catch (SQLException ex) {
            log.error("Failed to commit ingest batch ({} events, {} files): {}",
                    events.size(), cpSnapshot.size(), ex.getMessage());
            Consumer<List<SourceFileState>> cb = failureCallback;
            if (cb != null) {
                cb.accept(cpSnapshot);
            }
        } finally {
            events.clear();
            errorsByFile.clear();
            checkpoints.clear();
        }
    }

    private static void completeBarriers(List<CompletableFuture<Void>> barriers, Throwable error) {
        if (barriers.isEmpty()) {
            return;
        }
        for (CompletableFuture<Void> barrier : barriers) {
            if (error == null) {
                barrier.complete(null);
            } else {
                barrier.completeExceptionally(error);
            }
        }
        barriers.clear();
    }

    private record QueueItem(IngestChunk chunk, CompletableFuture<Void> barrier) {
    }
}
