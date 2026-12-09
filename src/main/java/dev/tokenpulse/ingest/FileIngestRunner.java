package dev.tokenpulse.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.source.SourceAdapter;
import dev.tokenpulse.store.SourceFileRepository;
import dev.tokenpulse.store.SourceFileState;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class FileIngestRunner {

    private static final Logger log = LoggerFactory.getLogger(FileIngestRunner.class);

    private final SourceFileRepository sourceFileRepository;
    private final IngestWriter ingestWriter;
    private final TailReader tailReader;
    private final ZstReader zstReader;
    private final ExecutorService readerPool;
    private final Clock clock;

    private final ConcurrentHashMap<String, SourceFileState> stateCache = new ConcurrentHashMap<>();
    private final Set<Path> inFlight = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<Path, SourceAdapter> dirtyPaths = new ConcurrentHashMap<>();
    private final AtomicInteger activeTasks = new AtomicInteger(0);
    private final Object idleMonitor = new Object();

    public FileIngestRunner(
            SourceFileRepository sourceFileRepository,
            IngestWriter ingestWriter,
            ObjectMapper objectMapper,
            TokenPulseProperties properties) {
        this.sourceFileRepository = sourceFileRepository;
        this.ingestWriter = ingestWriter;
        this.clock = Clock.systemUTC();
        this.tailReader = new TailReader(
                objectMapper,
                this.clock,
                properties.getIngest().getTailTimeoutSeconds());
        this.zstReader = new ZstReader(this.clock);

        int threads = Math.max(1, properties.getIngest().getReaderThreads());
        AtomicInteger seq = new AtomicInteger(1);
        this.readerPool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "tokenpulse-reader-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });

        // On DB commit failure, evict cached checkpoints so next reconcile retries from DB state.
        this.ingestWriter.setFailureCallback(failedCheckpoints -> {
            for (SourceFileState cp : failedCheckpoints) {
                stateCache.remove(cp.path());
            }
        });
    }

    /**
     * Submits a file for incremental reading. Guarantees at most one reader thread touches a given file at once.
     */
    public void submit(SourceAdapter adapter, Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        if (!inFlight.add(normalized)) {
            dirtyPaths.put(normalized, adapter);
            return;
        }
        activeTasks.incrementAndGet();
        readerPool.execute(() -> runSerialized(adapter, normalized));
    }

    /**
     * Marks a previously tracked file as missing (called when reconcile notices a file disappeared).
     */
    public void markMissing(String pathStr) {
        try {
            SourceFileState saved = loadState(pathStr);
            if (saved != null && !"missing".equals(saved.status())) {
                SourceFileState missing = saved.withMissing(clock.instant());
                stateCache.put(pathStr, missing);
                ingestWriter.enqueueMissing(missing);
            }
        } catch (SQLException ex) {
            log.warn("Failed to mark missing file {}: {}", pathStr, ex.getMessage());
        }
    }

    /**
     * Clears in-memory checkpoint cache (useful for crash-recovery tests where DB holds committed state).
     */
    public void clearCache() {
        stateCache.clear();
    }

    /**
     * Blocks until all submitted file reads finish and all resulting batches are committed to DuckDB.
     */
    public void awaitIdleAndFlush() {
        synchronized (idleMonitor) {
            while (activeTasks.get() > 0) {
                try {
                    idleMonitor.wait(50);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        ingestWriter.flush();
    }

    /**
     * Synchronous processing helper for deterministic single-file tests.
     */
    public SourceFileState processFileNow(SourceAdapter adapter, Path file, TailReader customReader)
            throws IOException, SQLException {
        Path normalized = file.toAbsolutePath().normalize();
        return processFileInternal(adapter, normalized, customReader != null ? customReader : this.tailReader);
    }

    private void runSerialized(SourceAdapter adapter, Path file) {
        SourceAdapter currentAdapter = adapter;
        try {
            while (true) {
                try {
                    processFileInternal(currentAdapter, file, tailReader);
                } catch (Exception ex) {
                    log.warn("Failed reading file {}: {}", file, ex.getMessage());
                }
                SourceAdapter nextAdapter = dirtyPaths.remove(file);
                if (nextAdapter == null) {
                    break;
                }
                currentAdapter = nextAdapter;
            }
        } finally {
            inFlight.remove(file);
            // Re-check dirtyPaths in case an event arrived between remove() and inFlight.remove()
            SourceAdapter raced = dirtyPaths.remove(file);
            if (raced != null) {
                submit(raced, file);
            }
            if (activeTasks.decrementAndGet() == 0) {
                synchronized (idleMonitor) {
                    idleMonitor.notifyAll();
                }
            }
        }
    }

    private SourceFileState processFileInternal(SourceAdapter adapter, Path file, TailReader reader)
            throws IOException, SQLException {
        String pathStr = file.toString();
        SourceFileState saved = loadState(pathStr);

        if (!Files.isRegularFile(file)) {
            if (saved != null && !"missing".equals(saved.status())) {
                SourceFileState missing = saved.withMissing(clock.instant());
                stateCache.put(pathStr, missing);
                ingestWriter.enqueueMissing(missing);
                return missing;
            }
            return saved;
        }

        FileMeta meta = FileMeta.read(file);
        String kind = adapter.kind(file);

        if ("zst".equals(kind)) {
            if (saved != null
                    && "done".equals(saved.status())
                    && saved.size() == meta.size()
                    && Objects.equals(saved.mtime(), meta.mtime())
                    && Objects.equals(saved.fileKey(), meta.fileKey())) {
                return saved;
            }
            SourceFileState base = saved != null
                    ? saved.resetForReread(meta.fileKey(), meta.size(), meta.mtime())
                    : new SourceFileState(
                            sourceFileRepository.allocateFileId(),
                            adapter.moduleId(),
                            pathStr,
                            "zst",
                            meta.fileKey(),
                            meta.size(),
                            meta.mtime(),
                            0L,
                            0L,
                            null,
                            "active",
                            0L,
                            0L,
                            0L,
                            null
                    );
            SourceFileState done = zstReader.readArchive(adapter, file, base, meta, ingestWriter::enqueue);
            stateCache.put(pathStr, done);
            return done;
        }

        SourceFileState effective;
        if (saved == null) {
            int fileId = sourceFileRepository.allocateFileId();
            effective = new SourceFileState(
                    fileId,
                    adapter.moduleId(),
                    pathStr,
                    kind,
                    meta.fileKey(),
                    meta.size(),
                    meta.mtime(),
                    0L,
                    0L,
                    null,
                    "active",
                    0L,
                    0L,
                    0L,
                    null
            );
        } else if (!Objects.equals(saved.fileKey(), meta.fileKey()) || meta.size() < saved.byteOffset()) {
            // File replaced (inode changed) or truncated/rewritten -> reset offset and parser state.
            effective = saved.resetForReread(meta.fileKey(), meta.size(), meta.mtime());
        } else if (meta.size() == saved.byteOffset() && "active".equals(saved.status())) {
            return saved;
        } else {
            effective = saved;
        }

        SourceFileState updated = reader.readIncremental(adapter, file, effective, meta, ingestWriter::enqueue);
        stateCache.put(pathStr, updated);
        return updated;
    }

    private SourceFileState loadState(String pathStr) throws SQLException {
        SourceFileState cached = stateCache.get(pathStr);
        if (cached != null) {
            return cached;
        }
        Optional<SourceFileState> fromDb = sourceFileRepository.findByPath(pathStr);
        if (fromDb.isPresent()) {
            stateCache.put(pathStr, fromDb.get());
            return fromDb.get();
        }
        return null;
    }

    @PreDestroy
    public void shutdown() {
        readerPool.shutdown();
        try {
            if (!readerPool.awaitTermination(5, TimeUnit.SECONDS)) {
                readerPool.shutdownNow();
            }
        } catch (InterruptedException ex) {
            readerPool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
