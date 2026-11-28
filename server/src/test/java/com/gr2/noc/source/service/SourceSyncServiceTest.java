package com.gr2.noc.source.service;

import com.gr2.noc.source.dto.get.SyncRunSummary;
import com.gr2.noc.source.enums.SourceAuthType;
import com.gr2.noc.source.enums.SourceStatus;
import com.gr2.noc.source.enums.SourceType;
import com.gr2.noc.source.enums.SyncStatus;
import com.gr2.noc.source.enums.SyncTriggerType;
import com.gr2.noc.source.model.ExternalSource;
import com.gr2.noc.source.model.SourceSyncRecord;
import com.gr2.noc.source.repository.ExternalSourceRepository;
import com.gr2.noc.source.repository.SourceSyncRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SourceSyncServiceTest {

    private ExternalSourceRepository sourceRepository;
    private SourceSyncRecordRepository syncRecordRepository;
    private SourceConnector connector;
    private ApplicationEventPublisher eventPublisher;
    private PlatformTransactionManager transactionManager;
    private SourceSyncService service;

    @BeforeEach
    void setUp() {
        sourceRepository = mock(ExternalSourceRepository.class);
        syncRecordRepository = mock(SourceSyncRecordRepository.class);
        connector = mock(SourceConnector.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(inv -> new SimpleTransactionStatus());

        service = new SourceSyncService(
                sourceRepository,
                syncRecordRepository,
                connector,
                eventPublisher,
                transactionManager
        );
    }

    private ExternalSource restSource(Instant lastSyncAt) {
        return ExternalSource.builder()
                .id("DS-SYNC-1")
                .name("Test Source")
                .type(SourceType.REST)
                .status(SourceStatus.ACTIVE)
                .endpointUrl("https://example.com/events")
                .authType(SourceAuthType.NONE)
                .lastSyncAt(lastSyncAt)
                .build();
    }

    @Test
    @DisplayName("Should keep previous lastSyncAt and record counts when sync fails")
    void shouldPreserveLastSyncAtAndRecordCountsOnFailure() {
        Instant previousSyncAt = Instant.parse("2026-11-28T10:00:00Z");
        ExternalSource source = restSource(previousSyncAt);
        AtomicReference<SourceSyncRecord> storedRun = new AtomicReference<>();

        when(sourceRepository.findById("DS-SYNC-1")).thenReturn(Optional.of(source));
        when(syncRecordRepository.existsBySourceIdAndStatus("DS-SYNC-1", SyncStatus.RUNNING)).thenReturn(false);
        when(syncRecordRepository.existsById(any())).thenReturn(false);
        when(syncRecordRepository.save(any(SourceSyncRecord.class))).thenAnswer(inv -> {
            SourceSyncRecord record = inv.getArgument(0);
            storedRun.set(record);
            return record;
        });
        when(syncRecordRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRun.get()));
        when(sourceRepository.save(any(ExternalSource.class))).thenAnswer(inv -> inv.getArgument(0));
        when(connector.fetch(source, previousSyncAt))
                .thenReturn(SyncFetchResult.failed("2/2 thông điệp xử lý thất bại: bad payload", 0, 2));

        SyncRunSummary summary = service.syncNow("DS-SYNC-1", SyncTriggerType.SCHEDULED);

        assertEquals(SyncStatus.FAILED, summary.status());
        assertEquals(0, summary.recordsFetched());
        assertEquals(2, summary.recordsFailed());
        assertEquals(previousSyncAt, source.getLastSyncAt());
        assertEquals(SourceStatus.ERROR, source.getStatus());
        assertEquals(SyncStatus.FAILED, source.getLastSyncStatus());
        assertEquals(1, source.getRetryAttempts());
        assertTrue(source.getLastSyncMessage().contains("2/2"));
    }

    @Test
    @DisplayName("Should keep source ACTIVE, advance lastSyncAt, and persist counts on partial success")
    void shouldKeepSourceActiveAndAdvanceLastSyncAtOnPartialSuccess() {
        Instant previousSyncAt = Instant.parse("2026-11-28T10:00:00Z");
        ExternalSource source = restSource(previousSyncAt);
        source.setRetryAttempts(2);
        AtomicReference<SourceSyncRecord> storedRun = new AtomicReference<>();

        when(sourceRepository.findById("DS-SYNC-1")).thenReturn(Optional.of(source));
        when(syncRecordRepository.existsBySourceIdAndStatus("DS-SYNC-1", SyncStatus.RUNNING)).thenReturn(false);
        when(syncRecordRepository.existsById(any())).thenReturn(false);
        when(syncRecordRepository.save(any(SourceSyncRecord.class))).thenAnswer(inv -> {
            SourceSyncRecord record = inv.getArgument(0);
            storedRun.set(record);
            return record;
        });
        when(syncRecordRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRun.get()));
        when(sourceRepository.save(any(ExternalSource.class))).thenAnswer(inv -> inv.getArgument(0));
        when(connector.fetch(source, previousSyncAt))
                .thenReturn(SyncFetchResult.partialSuccess(3, 1, "1/4 thông điệp xử lý thất bại: invalid field"));

        SyncRunSummary summary = service.syncNow("DS-SYNC-1", SyncTriggerType.MANUAL);

        assertEquals(SyncStatus.SUCCESS, summary.status());
        assertEquals(3, summary.recordsFetched());
        assertEquals(1, summary.recordsFailed());
        assertTrue(summary.message().contains("1/4"));
        assertEquals(SourceStatus.ACTIVE, source.getStatus());
        assertEquals(SyncStatus.SUCCESS, source.getLastSyncStatus());
        assertEquals(0, source.getRetryAttempts());
        assertNotNull(source.getLastSyncAt());
        assertTrue(source.getLastSyncAt().isAfter(previousSyncAt));
        assertTrue(source.getLastSyncMessage().contains("1/4"));
    }

    @Test
    @DisplayName("Should commit start and finish sync state in separate transactions outside connector.fetch")
    void shouldUseSeparateTransactionsAroundConnectorFetch() {
        ExternalSource source = restSource(null);
        AtomicReference<SourceSyncRecord> storedRun = new AtomicReference<>();
        List<SyncStatus> savedStatuses = new ArrayList<>();

        when(sourceRepository.findById("DS-SYNC-1")).thenReturn(Optional.of(source));
        when(syncRecordRepository.existsBySourceIdAndStatus("DS-SYNC-1", SyncStatus.RUNNING)).thenReturn(false);
        when(syncRecordRepository.existsById(any())).thenReturn(false);
        when(syncRecordRepository.save(any(SourceSyncRecord.class))).thenAnswer(inv -> {
            SourceSyncRecord record = inv.getArgument(0);
            savedStatuses.add(record.getStatus());
            storedRun.set(record);
            return record;
        });
        when(syncRecordRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRun.get()));
        when(sourceRepository.save(any(ExternalSource.class))).thenAnswer(inv -> inv.getArgument(0));
        when(connector.fetch(eq(source), eq(null))).thenAnswer(inv -> {
            // Start transaction must have already committed before connector.fetch runs
            verify(transactionManager, times(1)).commit(any());
            assertEquals(SyncStatus.RUNNING, storedRun.get().getStatus());
            return SyncFetchResult.success(5, 0);
        });

        service.syncNow("DS-SYNC-1", SyncTriggerType.MANUAL);

        assertEquals(List.of(SyncStatus.RUNNING, SyncStatus.SUCCESS), savedStatuses);
        InOrder order = inOrder(transactionManager, syncRecordRepository, connector);
        order.verify(transactionManager).getTransaction(any());
        order.verify(syncRecordRepository).save(any(SourceSyncRecord.class));
        order.verify(transactionManager).commit(any());
        order.verify(connector).fetch(source, null);
        order.verify(transactionManager).getTransaction(any());
        order.verify(syncRecordRepository).save(any(SourceSyncRecord.class));
        order.verify(transactionManager).commit(any());
        verify(eventPublisher, times(1)).publishEvent(any(SourceSyncRecordEvent.class));
    }
}
