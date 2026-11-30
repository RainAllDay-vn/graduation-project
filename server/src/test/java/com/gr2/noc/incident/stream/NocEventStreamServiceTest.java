package com.gr2.noc.incident.stream;

import com.gr2.noc.incident.dto.get.AlarmSummary;
import com.gr2.noc.incident.dto.get.IncidentSummary;
import com.gr2.noc.incident.enums.AlarmType;
import com.gr2.noc.incident.enums.IncidentStatus;
import com.gr2.noc.incident.enums.Severity;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class NocEventStreamServiceTest {

    private static class RecordingEmitter extends SseEmitter {
        final List<Object> sentEvents = new ArrayList<>();
        final AtomicBoolean completed = new AtomicBoolean(false);
        boolean failNextSend = false;

        RecordingEmitter() {
            super(0L);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNextSend) {
                throw new IOException("broken pipe");
            }
            sentEvents.add(builder.build());
        }

        @Override
        public synchronized void complete() {
            completed.set(true);
            super.complete();
        }
    }

    @Test
    void subscribeAndBroadcastEventsToAllActiveSubscribers() {
        List<RecordingEmitter> created = new ArrayList<>();
        NocEventStreamService service = new NocEventStreamService() {
            @Override
            protected SseEmitter createEmitter() {
                RecordingEmitter emitter = new RecordingEmitter();
                created.add(emitter);
                return emitter;
            }
        };

        service.subscribe();
        service.subscribe();

        assertThat(service.activeSubscriberCount()).isEqualTo(2);
        assertThat(created.get(0).sentEvents).hasSize(1);
        assertThat(created.get(1).sentEvents).hasSize(1);

        IncidentSummary summary = IncidentSummary.builder()
                .id("INC-SSE-1")
                .title("Fiber cut")
                .status(IncidentStatus.OPEN)
                .severity(Severity.CRITICAL)
                .primaryDeviceId("AGG-HN-01")
                .openedAt(Instant.now())
                .alarmCount(1)
                .build();

        service.onNocStreamEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_INCIDENT_CREATED,
                new NocStreamPayloads.IncidentStreamPayload(NocEventStreamService.EVENT_INCIDENT_CREATED, summary)
        ));
        service.onNocStreamEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_ALARM_ADDED,
                new NocStreamPayloads.IncidentAlarmStreamPayload(
                        "INC-SSE-1",
                        AlarmSummary.builder()
                                .id("ALM-1")
                                .deviceId("CORE-HN-01")
                                .severity(Severity.ERROR)
                                .alarmType(AlarmType.FAULT_CODE)
                                .faultCode("BGP_FLAP")
                                .message("Flap")
                                .timestamp(Instant.now())
                                .isCurrentIncident(true)
                                .build()
                )
        ));
        service.onNocStreamEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_TOPOLOGY_UPDATED,
                new NocStreamPayloads.TopologyChangeStreamPayload("DEVICE", "AGG-HN-01", "CRITICAL")
        ));

        assertThat(created.get(0).sentEvents).hasSize(4);
        assertThat(created.get(1).sentEvents).hasSize(4);
    }

    @Test
    void removesDeadEmittersAndClosesAllOnShutdown() {
        List<RecordingEmitter> created = new ArrayList<>();
        NocEventStreamService service = new NocEventStreamService() {
            @Override
            protected SseEmitter createEmitter() {
                RecordingEmitter emitter = new RecordingEmitter();
                created.add(emitter);
                return emitter;
            }
        };

        service.subscribe();
        service.subscribe();
        created.get(0).failNextSend = true;

        service.publish(
                NocEventStreamService.EVENT_TOPOLOGY_UPDATED,
                new NocStreamPayloads.TopologyChangeStreamPayload("LINK", "LNK-1", "DOWN")
        );

        assertThat(service.activeSubscriberCount()).isEqualTo(1);
        assertThat(created.get(1).sentEvents).hasSize(2);

        service.shutdown();
        assertThat(service.activeSubscriberCount()).isZero();
        assertThat(created.get(1).completed.get()).isTrue();
    }
}
