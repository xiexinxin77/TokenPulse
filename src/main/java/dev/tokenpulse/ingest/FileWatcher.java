package dev.tokenpulse.ingest;

import dev.tokenpulse.config.TokenPulseProperties;
import dev.tokenpulse.source.SourceAdapter;
import io.methvin.watcher.DirectoryChangeEvent;
import io.methvin.watcher.DirectoryWatcher;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Component("tokenPulseFileWatcher")
public class FileWatcher {

    private static final Logger log = LoggerFactory.getLogger(FileWatcher.class);

    private final FileIngestRunner ingestRunner;
    private final long debounceMillis;
    private final ScheduledExecutorService debouncer;
    private final ExecutorService watcherExecutor;
    private final ConcurrentHashMap<Path, ScheduledFuture<?>> pendingDebounces = new ConcurrentHashMap<>();

    private volatile Map<Path, List<SourceAdapter>> watchedRoots = Collections.emptyMap();
    private volatile DirectoryWatcher activeWatcher;

    public FileWatcher(FileIngestRunner ingestRunner, TokenPulseProperties properties) {
        this.ingestRunner = ingestRunner;
        this.debounceMillis = Math.max(50L, properties.getIngest().getDebounceMillis());
        this.debouncer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-watch-debounce");
            t.setDaemon(true);
            return t;
        });
        this.watcherExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-fs-watcher");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Ensures all existing root directories in {@code rootToAdapters} are being watched via macOS FSEvents.
     * Rebuilds the underlying DirectoryWatcher only when the set of existing root directories changes.
     */
    public synchronized void ensureWatching(Map<Path, List<SourceAdapter>> rootToAdapters) {
        Map<Path, List<SourceAdapter>> existing = new LinkedHashMap<>();
        for (Map.Entry<Path, List<SourceAdapter>> entry : rootToAdapters.entrySet()) {
            Path root = entry.getKey().toAbsolutePath().normalize();
            if (Files.isDirectory(root)) {
                existing.put(root, List.copyOf(entry.getValue()));
            }
        }
        Set<Path> newSet = existing.keySet();
        if (newSet.equals(watchedRoots.keySet()) && (activeWatcher != null || newSet.isEmpty())) {
            this.watchedRoots = existing;
            return;
        }

        closeWatcherQuietly();
        this.watchedRoots = existing;
        if (newSet.isEmpty()) {
            return;
        }

        try {
            DirectoryWatcher watcher = DirectoryWatcher.builder()
                    .paths(new ArrayList<>(newSet))
                    .fileHashing(false)
                    .listener(this::onDirectoryEvent)
                    .build();
            this.activeWatcher = watcher;
            watcher.watchAsync(watcherExecutor);
            log.info("Started macOS FSEvents watcher on {} root(s): {}", newSet.size(), newSet);
        } catch (IOException ex) {
            log.warn("Failed to start DirectoryWatcher on {}: {}", newSet, ex.getMessage());
        }
    }

    private void onDirectoryEvent(DirectoryChangeEvent event) {
        if (event.isDirectory()) {
            return;
        }
        Path path = event.path();
        if (path == null) {
            return;
        }
        Path normalized = path.toAbsolutePath().normalize();
        SourceAdapter matched = matchAdapter(normalized);
        if (matched == null) {
            return;
        }
        scheduleDebounced(matched, normalized);
    }

    private SourceAdapter matchAdapter(Path file) {
        for (Map.Entry<Path, List<SourceAdapter>> entry : watchedRoots.entrySet()) {
            if (file.startsWith(entry.getKey())) {
                for (SourceAdapter adapter : entry.getValue()) {
                    if (adapter.accepts(file)) {
                        return adapter;
                    }
                }
            }
        }
        return null;
    }

    private void scheduleDebounced(SourceAdapter adapter, Path file) {
        ScheduledFuture<?> prev = pendingDebounces.remove(file);
        if (prev != null) {
            prev.cancel(false);
        }
        ScheduledFuture<?> next = debouncer.schedule(() -> {
            pendingDebounces.remove(file);
            ingestRunner.submit(adapter, file);
        }, debounceMillis, TimeUnit.MILLISECONDS);
        pendingDebounces.put(file, next);
    }

    private void closeWatcherQuietly() {
        DirectoryWatcher current = this.activeWatcher;
        this.activeWatcher = null;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ex) {
                log.warn("Error closing DirectoryWatcher: {}", ex.getMessage());
            }
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        closeWatcherQuietly();
        for (ScheduledFuture<?> future : pendingDebounces.values()) {
            future.cancel(false);
        }
        pendingDebounces.clear();
        debouncer.shutdownNow();
        watcherExecutor.shutdownNow();
    }
}
