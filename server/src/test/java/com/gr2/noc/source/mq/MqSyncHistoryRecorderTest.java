package com.gr2.noc.source.mq;

import com.gr2.noc.source.enums.SourceStatus;
import com.gr2.noc.source.enums.SourceType;
import com.gr2.noc.source.enums.SyncStatus;
import com.gr2.noc.source.enums.SyncTriggerType;
import com.gr2.noc.source.ingest.IngestResult;
import com.gr2.noc.source.model.ExternalSource;
import com.gr2.noc.source.model.SourceSyncRecord;
import com.gr2.noc.source.repository.ExternalSourceRepository;
import com.gr2.noc.source.repository.SourceSyncRecordRepository;
import com.gr2.noc.source.service.SourceSyncRecordEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MqSyncHistoryRecorderTest {

    @Mock
    private SourceSyncRecordRepository syncRecordRepository;

    @Mock
    private ExternalSourceRepository sourceRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private MutableClock clock;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-28T10:00:00Z"));
        lenient().when(syncRecordRepository.save(any(SourceSyncRecord.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void flushesPerSourceWhenBatchSizeReachedWithoutAffectingOtherSources() {
        when(sourceRepository.findById("DS-MQ-1")).thenReturn(Optional.of(mqSource("DS-MQ-1")));
        when(sourceRepository.findById("DS-MQ-2")).thenReturn(Optional.of(mqSource("DS-MQ-2")));

        MqSyncHistoryRecorder recorder = new MqSyncHistoryRecorder(
                syncRecordRepository,
                sourceRepository,
                eventPublisher,
                null,
                clock,
                true,
                5000L,
                3
        );

        recorder.record("DS-MQ-1", IngestResult.success(1));
        recorder.record("DS-MQ-2", IngestResult.success(4));
        recorder.record("DS-MQ-1", IngestResult.success(2));

        // Neither source has hit maxBatchSize=3 yet
        verify(syncRecordRepository, never()).save(any());

        clock.advanceSeconds(1);
        recorder.record("DS-MQ-1", IngestResult.failed("Malformed payload"));

        ArgumentCaptor<SourceSyncRecord> recordCaptor = ArgumentCaptor.forClass(SourceSyncRecord.class);
        verify(syncRecordRepository, times(1)).save(recordCaptor.capture());

        SourceSyncRecord saved = recordCaptor.getValue();
        assertThat(saved.getSourceId()).isEqualTo("DS-MQ-1");
        assertThat(saved.getTriggerType()).isEqualTo(SyncTriggerType.STREAM);
        assertThat(saved.getStatus()).isEqualTo(SyncStatus.SUCCESS);
        assertThat(saved.getRecordsFetched()).isEqualTo(3);
        assertThat(saved.getRecordsFailed()).isEqualTo(1);
        assertThat(saved.getMessage()).isEqualTo("Malformed payload");

        ArgumentCaptor<SourceSyncRecordEvent> eventCaptor = ArgumentCaptor.forClass(SourceSyncRecordEvent.class);
        verify(eventPublisher, times(1)).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().payload().sourceId()).isEqualTo("DS-MQ-1");
        assertThat(eventCaptor.getValue().payload().record().recordsFetched()).isEqualTo(3);

        // Flush remaining source explicitly
        recorder.flushSource("DS-MQ-2");
        verify(syncRecordRepository, times(2)).save(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getSourceId()).isEqualTo("DS-MQ-2");
        assertThat(recordCaptor.getValue().getRecordsFetched()).isEqualTo(4);
    }

    @Test
    void flushesExpiredWindowsAfterIntervalAndMarksAllFailedAsFailed() {
        when(sourceRepository.findById("DS-MQ-ERR")).thenReturn(Optional.of(mqSource("DS-MQ-ERR")));

        MqSyncHistoryRecorder recorder = new MqSyncHistoryRecorder(
                syncRecordRepository,
                sourceRepository,
                eventPublisher,
                null,
                clock,
                true,
                5000L,
                50
        );

        recorder.record("DS-MQ-ERR", IngestResult.failed("Invalid JSON"));
        recorder.record("DS-MQ-ERR", IngestResult.failed("Missing deviceId"));

        // Too early (only 2 seconds elapsed) -> should remain buffered
        clock.advanceSeconds(2);
        recorder.flushExpiredWindows();
        verify(syncRecordRepository, never()).save(any());

        // Advance past flushIntervalMs=5000 -> should flush as FAILED
        clock.advanceSeconds(4);
        recorder.flushExpiredWindows();

        ArgumentCaptor<SourceSyncRecord> recordCaptor = ArgumentCaptor.forClass(SourceSyncRecord.class);
        verify(syncRecordRepository, times(1)).save(recordCaptor.capture());
        SourceSyncRecord saved = recordCaptor.getValue();
        assertThat(saved.getSourceId()).isEqualTo("DS-MQ-ERR");
        assertThat(saved.getTriggerType()).isEqualTo(SyncTriggerType.STREAM);
        assertThat(saved.getStatus()).isEqualTo(SyncStatus.FAILED);
        assertThat(saved.getRecordsFetched()).isZero();
        assertThat(saved.getRecordsFailed()).isEqualTo(2);
        assertThat(saved.getMessage()).isEqualTo("Missing deviceId");
        verify(eventPublisher, times(1)).publishEvent(any(SourceSyncRecordEvent.class));
    }

    private ExternalSource mqSource(String id) {
        return ExternalSource.builder()
                .id(id)
                .name("MQ " + id)
                .type(SourceType.MQ)
                .brokerAddress("localhost:5672")
                .topic("mock.mq.events")
                .status(SourceStatus.ACTIVE)
                .lastSyncStatus(SyncStatus.SUCCESS)
                .lastSyncAt(clock.instant())
                .build();
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advanceSeconds(long seconds) {
            current.updateAndGet(t -> t.plusSeconds(seconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
