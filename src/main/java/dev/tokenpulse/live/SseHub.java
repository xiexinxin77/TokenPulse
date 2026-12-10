package dev.tokenpulse.live;

import dev.tokenpulse.store.AggregateRepository;
import dev.tokenpulse.source.UsageEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Manages live SSE subscriptions on {@code /api/v1/stream} with 15-second heartbeat comments,
 * capped {@code usage} batches (max 200 items per commit), {@code aggregates-updated},
 * {@code source-status}, and {@code anomaly} events (Section 10).
 */
@Component
public class SseHub implements SmartLifecycle {

    public static final int MAX_USAGE_EVENTS_PER_BATCH = 200;
    private static final long HEARTBEAT_SECONDS = 15L;
    private static final Logger log = LoggerFactory.getLogger(SseHub.class);

    private final CopyOnWriteArrayList<ClientSubscription> clients = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService heartbeatExecutor;
    private volatile boolean running = true;

    public SseHub() {
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tokenpulse-sse-heartbeat");
            t.setDaemon(true);
            return t;
        });
        this.heartbeatExecutor.scheduleAtFixedRate(
                this::sendHeartbeats,
                HEARTBEAT_SECONDS,
                HEARTBEAT_SECONDS,
                TimeUnit.SECONDS);
    }

    public SseEmitter register(Collection<String> moduleFilter) {
        SseEmitter emitter = new SseEmitter(0L);
        Set<String> modules = normalizeModules(moduleFilter);
        ClientSubscription sub = new ClientSubscription(emitter, modules);
        clients.add(sub);

        emitter.onCompletion(() -> clients.remove(sub));
        emitter.onTimeout(() -> {
            clients.remove(sub);
            emitter.complete();
        });
        emitter.onError(ex -> clients.remove(sub));

        try {
            emitter.send(SseEmitter.event().comment("connected"));
        } catch (IOException ex) {
            clients.remove(sub);
        }
        return emitter;
    }

    public int subscriberCount() {
        return clients.size();
    }

    public void publishUsageBatch(List<UsageEvent> events, Set<LocalDateTime> dirtyHours) {
        if (clients.isEmpty() || events == null || events.isEmpty()) {
            return;
        }

        for (ClientSubscription sub : clients) {
            List<Map<String, Object>> matching = new ArrayList<>();
            int totalMatching = 0;
            Set<String> touchedModules = new LinkedHashSet<>();

            for (UsageEvent e : events) {
                if (!sub.acceptsModule(e.module())) {
                    continue;
                }
                totalMatching++;
                touchedModules.add(e.module());
                if (matching.size() < MAX_USAGE_EVENTS_PER_BATCH) {
                    matching.add(toUsageSummary(e));
                }
            }

            if (totalMatching == 0) {
                continue;
            }

            Map<String, Object> usagePayload = new LinkedHashMap<>();
            usagePayload.put("items", matching);
            usagePayload.put("totalCount", totalMatching);
            usagePayload.put("truncated", totalMatching > matching.size());
            sendToClient(sub, "usage", usagePayload);

            Map<String, Object> aggPayload = buildAggregatesPayload(dirtyHours, touchedModules, totalMatching);
            sendToClient(sub, "aggregates-updated", aggPayload);
        }
    }

    public void publishAggregatesRebuilt(String reason) {
        if (clients.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fullRebuild", true);
        payload.put("reason", reason);
        payload.put("ts", AggregateRepository.formatBeijing(Instant.now()));
        broadcast("aggregates-updated", payload);
    }

    public void publishSourceStatus(Map<String, Object> payload) {
        if (clients.isEmpty() || payload == null) {
            return;
        }
        broadcast("source-status", payload);
    }

    public void publishAnomaly(Map<String, Object> payload) {
        if (clients.isEmpty() || payload == null) {
            return;
        }
        broadcast("anomaly", payload);
    }

    private void broadcast(String eventName, Map<String, Object> payload) {
        for (ClientSubscription sub : clients) {
            sendToClient(sub, eventName, payload);
        }
    }

    private void sendToClient(ClientSubscription sub, String eventName, Map<String, Object> payload) {
        try {
            synchronized (sub) {
                sub.emitter.send(SseEmitter.event().name(eventName).data(payload));
            }
        } catch (IOException | IllegalStateException ex) {
            clients.remove(sub);
            log.debug("Removed disconnected SSE subscriber during {}: {}", eventName, ex.getMessage());
        }
    }

    private void sendHeartbeats() {
        for (ClientSubscription sub : clients) {
            try {
                synchronized (sub) {
                    sub.emitter.send(SseEmitter.event().comment("heartbeat"));
                }
            } catch (IOException | IllegalStateException ex) {
                clients.remove(sub);
            }
        }
    }

    static Map<String, Object> toUsageSummary(UsageEvent e) {
        long totalTokens = e.inputUncached() + e.cacheRead() + e.cacheWrite() + e.output();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("eventId", e.eventId());
        row.put("ts", AggregateRepository.formatBeijing(e.ts()));
        row.put("module", e.module());
        row.put("project", e.project());
        row.put("sessionId", e.sessionId());
        row.put("model", e.model());
        row.put("isSubagent", e.isSubagent());
        row.put("inputUncached", e.inputUncached());
        row.put("cacheRead", e.cacheRead());
        row.put("cacheWrite", e.cacheWrite());
        row.put("output", e.output());
        row.put("totalTokens", totalTokens);
        row.put("costUsd", e.costUsd() != null ? e.costUsd().setScale(6, RoundingMode.HALF_UP) : null);
        row.put("costSource", e.costSource());
        return row;
    }

    static Map<String, Object> buildAggregatesPayload(
            Set<LocalDateTime> dirtyHours, Set<String> modules, int count) {
        LocalDateTime minHour = null;
        LocalDateTime maxHour = null;
        if (dirtyHours != null) {
            for (LocalDateTime h : dirtyHours) {
                if (minHour == null || h.isBefore(minHour)) {
                    minHour = h;
                }
                if (maxHour == null || h.isAfter(maxHour)) {
                    maxHour = h;
                }
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", minHour != null ? AggregateRepository.formatBeijing(minHour.toInstant(ZoneOffset.UTC)) : null);
        payload.put("to", maxHour != null ? AggregateRepository.formatBeijing(maxHour.plusHours(1).toInstant(ZoneOffset.UTC)) : null);
        payload.put("modules", List.copyOf(modules));
        payload.put("count", count);
        payload.put("fullRebuild", false);
        return payload;
    }

    private static Set<String> normalizeModules(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            for (String part : item.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    set.add(trimmed);
                }
            }
        }
        return Set.copyOf(set);
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        completeAllClients();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Stop before WebServerGracefulShutdownLifecycle so open SSE streams never block Ctrl+C shutdown.
        return Integer.MAX_VALUE;
    }

    private void completeAllClients() {
        for (ClientSubscription sub : clients) {
            try {
                sub.emitter.complete();
            } catch (Exception ignored) {
                // ignore on shutdown
            }
        }
        clients.clear();
    }

    @PreDestroy
    public void shutdown() {
        running = false;
        heartbeatExecutor.shutdownNow();
        completeAllClients();
    }

    private static final class ClientSubscription {
        final SseEmitter emitter;
        final Set<String> modules;

        ClientSubscription(SseEmitter emitter, Set<String> modules) {
            this.emitter = emitter;
            this.modules = modules;
        }

        boolean acceptsModule(String module) {
            return modules.isEmpty() || (module != null && modules.contains(module));
        }
    }
}
