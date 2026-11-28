package com.gr2.noc.source.mq;

import com.gr2.noc.source.dto.get.SyncHistoryStreamEvent;
import com.gr2.noc.source.dto.get.SyncRunSummary;
import com.gr2.noc.source.enums.SyncStatus;
import com.gr2.noc.source.enums.SyncTriggerType;
import com.gr2.noc.source.ingest.IngestResult;
import com.gr2.noc.source.model.ExternalSource;
import com.gr2.noc.source.model.SourceSyncRecord;
import com.gr2.noc.source.repository.ExternalSourceRepository;
import com.gr2.noc.source.repository.SourceSyncRecordRepository;
import com.gr2.noc.source.service.SourceSyncRecordEvent;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Aggregates individual RabbitMQ ingestion outcomes per sourceId into micro-batch
 * {@link SourceSyncRecord} entries, flushing whenever either {@code maxBatchSize}
 * or {@code flushIntervalMs} is reached first.
 */
@Component
@Slf4j
public class MqSyncHistoryRecorder {

    private final SourceSyncRecordRepository syncRecordRepository;
    private final ExternalSourceRepository sourceRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final boolean enabled;
    private final long flushIntervalMs;
    private final int maxBatchSize;

    private final Map<String, MutableWindow> pendingWindows = new ConcurrentHashMap<>();

    @Autowired
    public MqSyncHistoryRecorder(
            SourceSyncRecordRepository syncRecordRepository,
            ExternalSourceRepository sourceRepository,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager,
            @Value("${app.sources.mq-history.enabled:true}") boolean enabled,
            @Value("${app.sources.mq-history.flush-interval-ms:5000}") long flushIntervalMs,
            @Value("${app.sources.mq-history.max-batch-size:50}") int maxBatchSize
    ) {
        this(
                syncRecordRepository,
                sourceRepository,
                eventPublisher,
                transactionManager != null ? new TransactionTemplate(transactionManager) : null,
                Clock.systemUTC(),
                enabled,
                flushIntervalMs,
                maxBatchSize
        );
    }

    MqSyncHistoryRecorder(
            SourceSyncRecordRepository syncRecordRepository,
            ExternalSourceRepository sourceRepository,
            ApplicationEventPublisher eventPublisher,
            TransactionTemplate transactionTemplate,
            Clock clock,
            boolean enabled,
            long flushIntervalMs,
            int maxBatchSize
    ) {
        this.syncRecordRepository = syncRecordRepository;
        this.sourceRepository = sourceRepository;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.enabled = enabled;
        this.flushIntervalMs = Math.max(flushIntervalMs, 100L);
        this.maxBatchSize = Math.max(maxBatchSize, 1);
    }

    /**
     * Record a single MQ message outcome for a source; flushes immediately if maxBatchSize is reached.
     */
    public void record(String sourceId, IngestResult result) {
        if (!enabled || sourceId == null || sourceId.isBlank() || result == null) {
            return;
        }
        Instant now = clock.instant();
        AtomicReference<WindowSnapshot> readyToFlush = new AtomicReference<>();

        pendingWindows.compute(sourceId, (id, existing) -> {
            MutableWindow window = existing != null ? existing : new MutableWindow(now);
            window.messageCount++;
            if (result.success()) {
                window.recordsFetched += Math.max(1L, result.recordsIngested());
                window.recordsFailed += Math.max(0, result.recordsFailed());
            } else {
                window.recordsFailed += Math.max(1, result.recordsFailed());
                if (result.message() != null && !result.message().isBlank()) {
                    window.lastErrorMessage = result.message();
                }
            }
            window.lastEventAt = now;

            if (window.messageCount >= maxBatchSize) {
                readyToFlush.set(window.toSnapshot());
                return null;
            }
            return window;
        });

        WindowSnapshot snapshot = readyToFlush.get();
        if (snapshot != null) {
            flushWindow(sourceId, snapshot);
        }
    }

    /**
     * Periodically flush per-source windows whose age meets or exceeds flushIntervalMs.
     */
    @Scheduled(fixedDelayString = "${app.sources.mq-history.flush-interval-ms:5000}")
    public void flushExpiredWindows() {
        if (!enabled || pendingWindows.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        List<String> sourceIds = new ArrayList<>(pendingWindows.keySet());
        for (String sourceId : sourceIds) {
            AtomicReference<WindowSnapshot> expired = new AtomicReference<>();
            pendingWindows.computeIfPresent(sourceId, (id, window) -> {
                long ageMs = now.toEpochMilli() - window.startedAt.toEpochMilli();
                if (ageMs >= flushIntervalMs) {
                    expired.set(window.toSnapshot());
                    return null;
                }
                return window;
            });
            WindowSnapshot snapshot = expired.get();
            if (snapshot != null) {
                flushWindow(sourceId, snapshot);
            }
        }
    }

    /**
     * Flush any pending events for a single source (e.g. before stopping its MQ consumer).
     */
    public void flushSource(String sourceId) {
        if (!enabled || sourceId == null) {
            return;
        }
        MutableWindow removed = pendingWindows.remove(sourceId);
        if (removed != null && removed.totalCount() > 0) {
            flushWindow(sourceId, removed.toSnapshot());
        }
    }

    /**
     * Flush all remaining source windows gracefully on shutdown.
     */
    @PreDestroy
    public void flushAll() {
        if (!enabled || pendingWindows.isEmpty()) {
            return;
        }
        for (String sourceId : new ArrayList<>(pendingWindows.keySet())) {
            flushSource(sourceId);
        }
    }

    private void flushWindow(String sourceId, WindowSnapshot snapshot) {
        try {
            if (transactionTemplate != null) {
                transactionTemplate.executeWithoutResult(tx -> persistAndPublish(sourceId, snapshot));
            } else {
                persistAndPublish(sourceId, snapshot);
            }
        } catch (Exception e) {
            log.warn("Could not flush MQ sync history batch for source {}: {}", sourceId, e.getMessage());
        }
    }

    private void persistAndPublish(String sourceId, WindowSnapshot snapshot) {
        Instant now = clock.instant();
        SyncStatus batchStatus = (snapshot.recordsFetched() == 0 && snapshot.recordsFailed() > 0)
                ? SyncStatus.FAILED
                : SyncStatus.SUCCESS;

        SourceSyncRecord record = SourceSyncRecord.builder()
                .id(generateRunId())
                .sourceId(sourceId)
                .triggerType(SyncTriggerType.STREAM)
                .status(batchStatus)
                .recordsFetched(snapshot.recordsFetched())
                .recordsFailed(snapshot.recordsFailed())
                .message(snapshot.recordsFailed() > 0 ? snapshot.lastErrorMessage() : null)
                .startedAt(snapshot.startedAt())
                .finishedAt(snapshot.lastEventAt())
                .updatedAt(now)
                .build();
        if (record == null) {
            return;
        }
        SourceSyncRecord saved = syncRecordRepository.save(record);

        ExternalSource source = sourceRepository.findById(sourceId).orElse(null);
        if (source != null) {
            eventPublisher.publishEvent(new SourceSyncRecordEvent(
                    SyncHistoryStreamEvent.builder()
                            .sourceId(sourceId)
                            .record(SyncRunSummary.from(saved))
                            .sourceStatus(source.getStatus())
                            .lastSyncAt(source.getLastSyncAt())
                            .lastSyncStatus(source.getLastSyncStatus())
                            .lastSyncMessage(source.getLastSyncMessage())
                            .build()
            ));
        }
    }

    private String generateRunId() {
        return "SYNC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private static final class MutableWindow {
        private final Instant startedAt;
        private Instant lastEventAt;
        private int messageCount;
        private long recordsFetched;
        private int recordsFailed;
        private String lastErrorMessage;

        private MutableWindow(Instant startedAt) {
            this.startedAt = startedAt;
            this.lastEventAt = startedAt;
        }

        private long totalCount() {
            return messageCount;
        }

        private WindowSnapshot toSnapshot() {
            return new WindowSnapshot(
                    startedAt,
                    lastEventAt,
                    recordsFetched,
                    recordsFailed,
                    lastErrorMessage
            );
        }
    }

    private record WindowSnapshot(
            Instant startedAt,
            Instant lastEventAt,
            long recordsFetched,
            int recordsFailed,
            String lastErrorMessage
    ) {
    }
}
