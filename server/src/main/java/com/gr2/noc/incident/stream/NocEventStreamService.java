package com.gr2.noc.incident.stream;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages global Server-Sent Events (SSE) subscriptions for real-time incident,
 * alarm, topology, and telemetry push notifications.
 */
@Service
@Slf4j
public class NocEventStreamService {

    public static final String EVENT_CONNECTED = "connected";
    public static final String EVENT_INCIDENT_CREATED = "incident-created";
    public static final String EVENT_INCIDENT_UPDATED = "incident-updated";
    public static final String EVENT_ALARM_ADDED = "alarm-added";
    public static final String EVENT_TOPOLOGY_UPDATED = "topology-updated";
    public static final String EVENT_TELEMETRY_UPDATED = "telemetry-updated";

    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe() {
        SseEmitter emitter = createEmitter();
        emitters.add(emitter);

        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> {
            emitters.remove(emitter);
            emitter.complete();
        });
        emitter.onError(ex -> emitters.remove(emitter));

        try {
            emitter.send(SseEmitter.event()
                    .name(EVENT_CONNECTED)
                    .data(Map.of("status", "connected")));
        } catch (IOException | IllegalStateException e) {
            emitters.remove(emitter);
            emitter.completeWithError(e);
        }
        return emitter;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onNocStreamEvent(NocStreamApplicationEvent event) {
        if (event == null || event.eventName() == null || event.payload() == null) {
            return;
        }
        publish(event.eventName(), event.payload());
    }

    public void publish(String eventName, Object payload) {
        if (eventName == null || eventName.isBlank() || payload == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name(eventName)
                        .data(payload));
            } catch (IOException | IllegalStateException e) {
                log.debug("Removing closed NOC SSE emitter: {}", e.getMessage());
                emitters.remove(emitter);
                try {
                    emitter.completeWithError(e);
                } catch (IllegalStateException ignored) {
                    // Already completed
                }
            }
        }
    }

    public void closeAll() {
        List<SseEmitter> snapshot = List.copyOf(emitters);
        emitters.clear();
        for (SseEmitter emitter : snapshot) {
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // Already completed
            }
        }
    }

    @Scheduled(fixedDelay = 25_000)
    public void sendHeartbeats() {
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().comment("keepalive"));
            } catch (IOException | IllegalStateException e) {
                emitters.remove(emitter);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        closeAll();
    }

    int activeSubscriberCount() {
        return emitters.size();
    }

    protected SseEmitter createEmitter() {
        return new SseEmitter(0L);
    }
}
