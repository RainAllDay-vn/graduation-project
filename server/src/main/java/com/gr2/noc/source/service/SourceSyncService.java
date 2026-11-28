package com.gr2.noc.source.service;

import com.gr2.noc.source.dto.get.SyncHistoryPage;
import com.gr2.noc.source.dto.get.SyncHistoryStreamEvent;
import com.gr2.noc.source.dto.get.SyncRunSummary;
import com.gr2.noc.source.dto.get.TestConnectionResult;
import com.gr2.noc.source.enums.SourceStatus;
import com.gr2.noc.source.enums.SourceType;
import com.gr2.noc.source.enums.SyncStatus;
import com.gr2.noc.source.enums.SyncTriggerType;
import com.gr2.noc.source.model.ExternalSource;
import com.gr2.noc.source.model.SourceSyncRecord;
import com.gr2.noc.source.repository.ExternalSourceRepository;
import com.gr2.noc.source.repository.SourceSyncRecordRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

@Service
public class SourceSyncService {

    private static final int MAX_HISTORY_PAGE_SIZE = 100;

    private final ExternalSourceRepository sourceRepository;
    private final SourceSyncRecordRepository syncRecordRepository;
    private final SourceConnector connector;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;

    public SourceSyncService(
            ExternalSourceRepository sourceRepository,
            SourceSyncRecordRepository syncRecordRepository,
            SourceConnector connector,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager
    ) {
        this.sourceRepository = sourceRepository;
        this.syncRecordRepository = syncRecordRepository;
        this.connector = connector;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public void assertSourceExists(String id) {
        findSource(id);
    }

    public TestConnectionResult testConnection(String id) {
        ExternalSource source = findSource(id);
        return connector.testConnection(source);
    }

    public SyncHistoryPage getSyncHistory(String id, int page, int size) {
        ExternalSource source = findSource(id);
        int safePage = Math.max(page, 0);
        int effectiveSize = Math.min(Math.max(size, 1), MAX_HISTORY_PAGE_SIZE);
        Page<SourceSyncRecord> recordPage = syncRecordRepository.findPageBySourceIdLatestFirst(
                source.getId(),
                PageRequest.of(safePage, effectiveSize)
        );
        return SyncHistoryPage.from(recordPage);
    }

    public SyncRunSummary syncNow(String id, SyncTriggerType trigger) {
        SyncRunContext context = transactionTemplate.execute(status -> startSyncRun(id, trigger));
        if (context == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create sync run");
        }

        SyncFetchResult result;
        try {
            result = connector.fetch(context.source(), context.since());
        } catch (Exception e) {
            result = SyncFetchResult.failed("Lỗi không xác định khi đồng bộ: " + e.getMessage());
        }
        SyncFetchResult finalResult = result != null
                ? result
                : SyncFetchResult.failed("Lỗi không xác định khi đồng bộ");
        Instant finishedAt = Instant.now();

        SyncRunSummary summary = transactionTemplate.execute(
                status -> finishSyncRun(context.source().getId(), context.runId(), finalResult, finishedAt));
        if (summary == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to finalize sync run");
        }
        return summary;
    }

    private SyncRunContext startSyncRun(String id, SyncTriggerType trigger) {
        ExternalSource source = findSource(id);
        if (source.getType() == SourceType.MQ) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Message queue sources stream continuously and do not support re-sync from scratch"
            );
        }
        if (syncRecordRepository.existsBySourceIdAndStatus(source.getId(), SyncStatus.RUNNING)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A sync is already running for this source"
            );
        }

        Instant startedAt = Instant.now();
        SourceSyncRecord run = SourceSyncRecord.builder()
                .id(generateRunId())
                .sourceId(source.getId())
                .triggerType(trigger != null ? trigger : SyncTriggerType.MANUAL)
                .status(SyncStatus.RUNNING)
                .startedAt(startedAt)
                .updatedAt(startedAt)
                .build();
        if (run == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create sync run");
        }
        syncRecordRepository.save(run);
        return new SyncRunContext(source, run.getId(), source.getLastSyncAt());
    }

    private SyncRunSummary finishSyncRun(
            String sourceId,
            String runId,
            SyncFetchResult result,
            Instant finishedAt
    ) {
        ExternalSource source = findSource(sourceId);
        SourceSyncRecord run = syncRecordRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Sync run not found with ID: " + runId));

        run.setRecordsFetched(result.recordsFetched());
        run.setRecordsFailed(result.recordsFailed());
        run.setMessage(result.message());
        run.setFinishedAt(finishedAt);
        run.setUpdatedAt(finishedAt);

        if (result.success()) {
            run.setStatus(SyncStatus.SUCCESS);
            source.setStatus(SourceStatus.ACTIVE);
            source.setLastSyncAt(finishedAt);
            source.setLastSyncStatus(SyncStatus.SUCCESS);
            source.setLastSyncMessage(result.message());
            source.setRetryAttempts(0);
        } else {
            run.setStatus(SyncStatus.FAILED);
            source.setStatus(SourceStatus.ERROR);
            source.setLastSyncStatus(SyncStatus.FAILED);
            source.setLastSyncMessage(result.message());
            source.setRetryAttempts(source.getRetryAttempts() + 1);
        }

        syncRecordRepository.save(run);
        sourceRepository.save(source);
        SyncRunSummary summary = SyncRunSummary.from(run);
        eventPublisher.publishEvent(new SourceSyncRecordEvent(
                SyncHistoryStreamEvent.builder()
                        .sourceId(source.getId())
                        .record(summary)
                        .sourceStatus(source.getStatus())
                        .lastSyncAt(source.getLastSyncAt())
                        .lastSyncStatus(source.getLastSyncStatus())
                        .lastSyncMessage(source.getLastSyncMessage())
                        .build()
        ));
        return summary;
    }

    private record SyncRunContext(ExternalSource source, String runId, Instant since) {
    }

    private ExternalSource findSource(String id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Source id is required");
        }
        return sourceRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Data source not found with ID: " + id));
    }

    private String generateRunId() {
        String candidate;
        do {
            candidate = "SYNC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        } while (syncRecordRepository.existsById(candidate));
        return candidate;
    }
}
