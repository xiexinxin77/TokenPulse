package dev.tokenpulse.ingest;

import dev.tokenpulse.config.SourceProperties;
import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.source.PollingSourceAdapter;
import dev.tokenpulse.store.SourceFileRepository;
import dev.tokenpulse.store.SourceFileState;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class PollingScheduler {

    private static final Logger log = LoggerFactory.getLogger(PollingScheduler.class);

    private final List<PollingSourceAdapter> adapters;
    private final TokenPulseProperties properties;
    private final SourceFileRepository sourceFileRepository;
    private final IngestWriter ingestWriter;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentHashMap<String, SourceFileState> stateCache = new ConcurrentHashMap<>();

    public PollingScheduler(
            List<PollingSourceAdapter> adapters,
            TokenPulseProperties properties,
            SourceFileRepository sourceFileRepository,
            IngestWriter ingestWriter) {
        this.adapters = adapters;
        this.properties = properties;
        this.sourceFileRepository = sourceFileRepository;
        this.ingestWriter = ingestWriter;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-poller");
            t.setDaemon(true);
            return t;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!properties.getIngest().isEnabled()) {
            return;
        }
        for (PollingSourceAdapter adapter : adapters) {
            SourceProperties props = properties.getSources().get(adapter.moduleId());
            if (props == null || !props.isEnabled()) {
                continue;
            }
            long periodSeconds = Math.max(10L, props.getPollSeconds());
            scheduler.scheduleWithFixedDelay(
                    () -> safePoll(adapter, props),
                    0L,
                    periodSeconds,
                    TimeUnit.SECONDS);
        }
    }

    /**
     * Synchronously polls all enabled polling adapters and flushes writes to DuckDB.
     */
    public void pollAllNow() {
        for (PollingSourceAdapter adapter : adapters) {
            SourceProperties props = properties.getSources().get(adapter.moduleId());
            if (props == null || !props.isEnabled()) {
                continue;
            }
            safePoll(adapter, props);
        }
        ingestWriter.flush();
    }

    public void clearCache() {
        stateCache.clear();
    }

    private void safePoll(PollingSourceAdapter adapter, SourceProperties props) {
        try {
            Path dbPath = props.resolvedDb();
            if (dbPath == null) {
                return;
            }
            String pathStr = dbPath.toAbsolutePath().normalize().toString();
            SourceFileState saved = loadState(pathStr);
            int fileIdIfNew = saved != null ? saved.fileId() : sourceFileRepository.allocateFileId();
            SourceFileState updated = adapter.poll(props, saved, fileIdIfNew, ingestWriter::enqueue);
            if (updated != null) {
                stateCache.put(pathStr, updated);
            }
        } catch (Exception ex) {
            log.warn("Polling failed for module {}: {}", adapter.moduleId(), ex.getMessage());
        }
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
        scheduler.shutdownNow();
    }
}
