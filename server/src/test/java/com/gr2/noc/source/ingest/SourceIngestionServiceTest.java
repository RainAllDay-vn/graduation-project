package com.gr2.noc.source.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gr2.noc.incident.dto.create.CreateIncidentRequest;
import com.gr2.noc.incident.dto.get.IncidentDetails;
import com.gr2.noc.incident.enums.IncidentStatus;
import com.gr2.noc.incident.enums.Severity;
import com.gr2.noc.incident.model.Alarm;
import com.gr2.noc.incident.model.Incident;
import com.gr2.noc.incident.repository.AlarmRepository;
import com.gr2.noc.incident.repository.IncidentRepository;
import com.gr2.noc.incident.service.IncidentService;
import com.gr2.noc.service.enums.ServiceStatus;
import com.gr2.noc.service.service.NetworkServiceService;
import com.gr2.noc.telemetry.dto.create.RecordDeviceTelemetrySnapshotRequest;
import com.gr2.noc.telemetry.enums.OperStatus;
import com.gr2.noc.telemetry.service.TelemetryService;
import com.gr2.noc.topology.dto.get.DeviceDetails;
import com.gr2.noc.topology.enums.DeviceLayer;
import com.gr2.noc.topology.enums.DeviceStatus;
import com.gr2.noc.topology.service.TopologyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SourceIngestionServiceTest {

    private TelemetryService telemetryService;
    private IncidentService incidentService;
    private IncidentRepository incidentRepository;
    private AlarmRepository alarmRepository;
    private TopologyService topologyService;
    private NetworkServiceService networkServiceService;
    private SourceIngestionService ingestionService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        telemetryService = mock(TelemetryService.class);
        incidentService = mock(IncidentService.class);
        incidentRepository = mock(IncidentRepository.class);
        alarmRepository = mock(AlarmRepository.class);
        topologyService = mock(TopologyService.class);
        networkServiceService = mock(NetworkServiceService.class);
        ingestionService = new SourceIngestionService(
                telemetryService,
                incidentService,
                incidentRepository,
                alarmRepository,
                topologyService,
                networkServiceService,
                objectMapper
        );
    }

    @Test
    void shouldIngestTelemetrySnapshot() {
        String raw = """
                {
                  "type": "telemetry.snapshot",
                  "occurredAt": "2026-11-17T10:00:00Z",
                  "payload": {
                    "deviceId": "DEV-MQ-1",
                    "operStatus": "DEGRADED",
                    "cpuPercent": 91.5,
                    "temperatureCelsius": 71.0
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertTrue(result.success());
        assertEquals(1, result.recordsIngested());
        ArgumentCaptor<RecordDeviceTelemetrySnapshotRequest> captor =
                ArgumentCaptor.forClass(RecordDeviceTelemetrySnapshotRequest.class);
        verify(telemetryService).recordSnapshot(eq("DEV-MQ-1"), captor.capture());
        assertEquals(OperStatus.DEGRADED, captor.getValue().operStatus());
        assertEquals(91.5, captor.getValue().cpuPercent());
        assertEquals(71.0, captor.getValue().temperatureCelsius());
    }

    @Test
    void shouldRejectUnsupportedTelemetryPointsMessage() {
        String raw = """
                {
                  "type": "telemetry.points",
                  "payload": {
                    "deviceId": "DEV-MQ-1",
                    "metricName": "CPU",
                    "unit": "%",
                    "points": [
                      {"timestamp": "2026-11-17T10:00:00Z", "value": 42.0}
                    ]
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertFalse(result.success());
        verify(telemetryService, never()).recordSnapshot(anyString(), any());
    }

    @Test
    void shouldAttachAlarmToOpenIncident() {
        String raw = """
                {
                  "type": "alarm",
                  "payload": {
                    "deviceId": "DEV-MQ-1",
                    "faultCode": "BGP_FLAP",
                    "severity": "CRITICAL",
                    "message": "BGP session flapping"
                  }
                }
                """;
        Incident openIncident = Incident.builder()
                .id("INC-1")
                .status(IncidentStatus.INVESTIGATING)
                .build();
        when(incidentRepository.findByPrimaryDeviceIdOrderByCreatedAtDesc("DEV-MQ-1"))
                .thenReturn(List.of(openIncident));

        IngestResult result = ingestionService.ingest(raw);

        assertTrue(result.success());
        ArgumentCaptor<Alarm> captor = ArgumentCaptor.forClass(Alarm.class);
        verify(alarmRepository).save(captor.capture());
        assertEquals(openIncident, captor.getValue().getIncident());
        assertEquals("BGP_FLAP", captor.getValue().getFaultCode());
        assertEquals(Severity.CRITICAL, captor.getValue().getSeverity());
        assertTrue(captor.getValue().isCurrentIncident());
        verify(incidentService, never()).createIncident(any());
    }

    @Test
    void shouldCreateIncidentWhenNoOpenIncidentExists() {
        String raw = """
                {
                  "type": "alarm",
                  "payload": {
                    "deviceId": "DEV-MQ-2",
                    "faultCode": "OPTICS_TEMP_HIGH"
                  }
                }
                """;
        when(incidentRepository.findByPrimaryDeviceIdOrderByCreatedAtDesc("DEV-MQ-2"))
                .thenReturn(List.of());
        Incident created = Incident.builder()
                .id("INC-MQ-1")
                .status(IncidentStatus.OPEN)
                .build();
        when(incidentService.createIncident(any())).thenReturn(IncidentDetails.builder()
                .id("INC-MQ-1")
                .status(IncidentStatus.OPEN)
                .build());
        when(incidentRepository.findById("INC-MQ-1")).thenReturn(Optional.of(created));

        IngestResult result = ingestionService.ingest(raw);

        assertTrue(result.success());
        ArgumentCaptor<CreateIncidentRequest> captor = ArgumentCaptor.forClass(CreateIncidentRequest.class);
        verify(incidentService).createIncident(captor.capture());
        assertTrue(captor.getValue().title().contains("OPTICS_TEMP_HIGH"));
        assertTrue(captor.getValue().title().contains("DEV-MQ-2"));
        assertEquals(IncidentStatus.OPEN, captor.getValue().status());
        assertEquals(Severity.WARNING, captor.getValue().severity());
        verify(alarmRepository).save(any(Alarm.class));
    }

    @Test
    void shouldIngestParsedJsonNode() throws Exception {
        com.fasterxml.jackson.databind.JsonNode root = new ObjectMapper().readTree("""
                {"type":"telemetry.snapshot","payload":{"deviceId":"DEV-NODE-1","operStatus":"UP"}}
                """);

        IngestResult result = ingestionService.ingest(root);

        assertTrue(result.success());
        assertEquals(1, result.recordsIngested());
        verify(telemetryService).recordSnapshot(eq("DEV-NODE-1"), any());
    }

    @Test
    void shouldFailOnUnknownType() {
        IngestResult result = ingestionService.ingest("{\"type\":\"topology.link\",\"payload\":{}}");

        assertFalse(result.success());
        assertTrue(result.message().contains("Loại thông điệp không hỗ trợ"));
    }

    @Test
    void shouldFailOnMalformedJson() {
        IngestResult result = ingestionService.ingest("{not json");

        assertFalse(result.success());
        assertTrue(result.message().contains("Lỗi xử lý thông điệp"));
    }

    @Test
    void shouldFailOnMissingPayload() {
        IngestResult result = ingestionService.ingest("{\"type\":\"alarm\"}");

        assertFalse(result.success());
        assertTrue(result.message().contains("payload"));
    }

    @Test
    void shouldFailOnMissingRequiredField() {
        String raw = "{\"type\":\"telemetry.snapshot\",\"payload\":{\"operStatus\":\"UP\"}}";

        IngestResult result = ingestionService.ingest(raw);

        assertFalse(result.success());
        assertTrue(result.message().contains("deviceId"));
    }

    @Test
    void shouldFailOnBlankMessage() {
        IngestResult result = ingestionService.ingest("   ");

        assertFalse(result.success());
        assertTrue(result.message().contains("rỗng"));
    }

    @Test
    void shouldFailOnInvalidOperStatus() {
        String raw = """
                {"type":"telemetry.snapshot","payload":{"deviceId":"DEV-MQ-1","operStatus":"WARPED"}}
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertFalse(result.success());
        assertTrue(result.message().contains("operStatus"));
    }

    @Test
    void shouldDispatchNodeLinkAndServiceHandlers() {
        assertTrue(ingestionService.ingest("""
                {"type":"node.discovered","payload":{"id":"EDGE-1","name":"Edge 1","layer":"AGGREGATION"}}
                """).success());
        verify(topologyService).upsertDevice(
                argThat(arg -> "EDGE-1".equals(arg.id()) && arg.layer() == DeviceLayer.AGGREGATION));

        assertTrue(ingestionService.ingest("""
                {"type":"node.status","payload":{"id":"EDGE-1","status":"DEGRADED","accessErrorCount":2}}
                """).success());
        verify(topologyService).updateDeviceStatus(eq("EDGE-1"),
                argThat(arg -> arg.status() == DeviceStatus.DEGRADED
                        && Integer.valueOf(2).equals(arg.accessErrorCount())));

        assertTrue(ingestionService.ingest("""
                {"type":"link.discovered","payload":{
                  "linkId":"LNK-1","sourceDeviceId":"EDGE-1","targetDeviceId":"CORE-01",
                  "sourcePort":"et-0/0/1","targetPort":"et-0/0/2"
                }}
                """).success());
        verify(topologyService).upsertLink(argThat(arg -> "LNK-1".equals(arg.linkId())));

        assertTrue(ingestionService.ingest("""
                {"type":"link.status","payload":{"linkId":"LNK-1","operStatus":"DOWN"}}
                """).success());
        verify(topologyService).updateLinkStatus(eq("LNK-1"), argThat(arg -> "DOWN".equals(arg.operStatus())));

        assertTrue(ingestionService.ingest("""
                {"type":"service.discovered","payload":{
                  "id":"SVC-1","name":"Transit","type":"INTERNET_TRANSIT","dependentDeviceIds":["EDGE-1"]
                }}
                """).success());
        verify(networkServiceService).upsertService(argThat(arg -> "SVC-1".equals(arg.id())));

        assertTrue(ingestionService.ingest("""
                {"type":"service.status","payload":{"id":"SVC-1","status":"OUTAGE"}}
                """).success());
        verify(networkServiceService).updateServiceStatus("SVC-1", ServiceStatus.OUTAGE);

        assertTrue(ingestionService.ingest("""
                {"type":"service.dependency","payload":{"id":"SVC-1","dependentDeviceIds":["CORE-01"]}}
                """).success());
        verify(networkServiceService).syncDependencies("SVC-1", List.of("CORE-01"));

        assertTrue(ingestionService.ingest("""
                {"type":"link.removed","payload":{"linkId":"LNK-1","hardDelete":true}}
                """).success());
        verify(topologyService).removeLink("LNK-1", true);

        assertTrue(ingestionService.ingest("""
                {"type":"node.removed","payload":{"id":"EDGE-1"}}
                """).success());
        verify(topologyService).removeDevice("EDGE-1", false);
    }

    @Test
    void shouldOrderBatchDependenciesBeforeExecution() throws Exception {
        com.fasterxml.jackson.databind.JsonNode array = objectMapper.readTree("""
                [
                  {"type":"node.removed","payload":{"id":"OLD-1"}},
                  {"type":"link.removed","payload":{"linkId":"OLD-LNK"}},
                  {"type":"telemetry.snapshot","payload":{"deviceId":"EDGE-1","operStatus":"UP"}},
                  {"type":"service.status","payload":{"id":"SVC-1","status":"OPERATIONAL"}},
                  {"type":"link.discovered","payload":{
                    "linkId":"LNK-1","sourceDeviceId":"EDGE-1","targetDeviceId":"CORE-01",
                    "sourcePort":"p1","targetPort":"p2"
                  }},
                  {"type":"service.discovered","payload":{"id":"SVC-1","name":"Svc","type":"VOIP"}},
                  {"type":"node.discovered","payload":{"id":"EDGE-1","name":"Edge 1","layer":"ACCESS"}}
                ]
                """);
        List<com.fasterxml.jackson.databind.JsonNode> batch = new java.util.ArrayList<>();
        array.forEach(batch::add);

        List<IngestResult> results = ingestionService.ingestBatch(batch);

        assertEquals(7, results.size());
        assertTrue(results.stream().allMatch(IngestResult::success));

        InOrder order = inOrder(topologyService, networkServiceService, telemetryService);
        order.verify(topologyService).upsertDevice(any());
        order.verify(topologyService).upsertLink(any());
        order.verify(networkServiceService).upsertService(any());
        order.verify(networkServiceService).updateServiceStatus("SVC-1", ServiceStatus.OPERATIONAL);
        order.verify(telemetryService).recordSnapshot(eq("EDGE-1"), any());
        order.verify(topologyService).removeLink("OLD-LNK", false);
        order.verify(topologyService).removeDevice("OLD-1", false);
    }

    @Test
    void shouldIngestIncidentReportedWithNestedAlarmsAndResolveRegionFromDevice() {
        when(topologyService.getDeviceById("AGG-HN-01")).thenReturn(DeviceDetails.builder()
                .id("AGG-HN-01")
                .name("AGG Hà Nội 01")
                .layer(DeviceLayer.AGGREGATION)
                .region("Miền Bắc - Hà Nội")
                .status(DeviceStatus.CRITICAL)
                .build());

        String raw = """
                {
                  "type": "incident.reported",
                  "occurredAt": "2026-11-30T07:05:00Z",
                  "payload": {
                    "title": "Mất tín hiệu quang liên kết CORE-AGG Hà Nội",
                    "description": "Công suất RX suy hao mạnh kèm quá nhiệt SFP",
                    "alarms": [
                      {
                        "deviceId": "AGG-HN-01",
                        "faultCode": "OPTICS_RX_POWER_LOW",
                        "severity": "CRITICAL",
                        "message": "RX power -34.2 dBm"
                      },
                      {
                        "faultCode": "OPTICS_TEMP_HIGH",
                        "severity": "ERROR",
                        "message": "SFP temperature 82 C"
                      }
                    ]
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertTrue(result.success());
        assertEquals(1, result.recordsIngested());
        ArgumentCaptor<CreateIncidentRequest> captor = ArgumentCaptor.forClass(CreateIncidentRequest.class);
        verify(incidentService).createIncident(captor.capture());
        CreateIncidentRequest req = captor.getValue();
        assertTrue(req.id().startsWith("INC-SRC-"));
        assertEquals("Mất tín hiệu quang liên kết CORE-AGG Hà Nội", req.title());
        assertEquals("AGG-HN-01", req.primaryDeviceId());
        assertEquals("Miền Bắc - Hà Nội", req.region());
        assertEquals(Severity.CRITICAL, req.severity());
        assertEquals(IncidentStatus.OPEN, req.status());
        assertEquals(2, req.alarms().size());
        assertEquals("AGG-HN-01", req.alarms().get(1).deviceId());
    }

    @Test
    void shouldRejectIncidentReportedWhenPrimaryDeviceMissingInNeo4j() {
        when(topologyService.getDeviceById("MISSING-01"))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Device not found"));

        String raw = """
                {
                  "type": "incident.reported",
                  "payload": {
                    "title": "Unknown device outage",
                    "primaryDeviceId": "MISSING-01",
                    "severity": "CRITICAL"
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertFalse(result.success());
        assertTrue(result.message().contains("MISSING-01"));
        verify(incidentService, never()).createIncident(any());
    }

    @Test
    void shouldRejectIncidentReportedWhenDuplicateIdExists() {
        when(incidentRepository.existsById("INC-DUP-1")).thenReturn(true);

        String raw = """
                {
                  "type": "incident.reported",
                  "payload": {
                    "id": "INC-DUP-1",
                    "title": "Duplicate incident",
                    "primaryDeviceId": "AGG-HN-01"
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertFalse(result.success());
        assertTrue(result.message().contains("INC-DUP-1"));
        verify(topologyService, never()).getDeviceById(anyString());
        verify(incidentService, never()).createIncident(any());
    }

    @Test
    void shouldUpdateIncidentStatusFromIncidentStatusMessage() {
        String raw = """
                {
                  "type": "incident.status",
                  "payload": {
                    "id": "INC-2026-HN01",
                    "status": "RESOLVED"
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertTrue(result.success());
        verify(incidentService).updateIncidentStatus(
                eq("INC-2026-HN01"),
                argThat(req -> req.status() == IncidentStatus.RESOLVED)
        );
    }

    @Test
    void shouldCorrelateAlarmByExplicitIncidentId() {
        String raw = """
                {
                  "type": "alarm",
                  "occurredAt": "2026-11-30T07:05:08Z",
                  "payload": {
                    "incidentId": "INC-2026-HN01",
                    "deviceId": "CORE-HN-01",
                    "faultCode": "BGP_FLAP",
                    "severity": "ERROR",
                    "message": "BGP neighbor down"
                  }
                }
                """;

        IngestResult result = ingestionService.ingest(raw);

        assertTrue(result.success());
        verify(incidentService).addAlarm(
                eq("INC-2026-HN01"),
                argThat(req -> "CORE-HN-01".equals(req.deviceId())
                        && "BGP_FLAP".equals(req.faultCode())
                        && req.severity() == Severity.ERROR
                        && "BGP neighbor down".equals(req.message()))
        );
        verify(alarmRepository, never()).save(any());
    }

    @Test
    void shouldOrderIncidentBatchAfterTopologyStatusAndBeforeAlarms() throws Exception {
        when(topologyService.getDeviceById("AGG-HN-01")).thenReturn(DeviceDetails.builder()
                .id("AGG-HN-01")
                .region("Miền Bắc - Hà Nội")
                .build());

        com.fasterxml.jackson.databind.JsonNode array = objectMapper.readTree("""
                [
                  {"type":"incident.status","payload":{"id":"INC-B1","status":"INVESTIGATING"}},
                  {"type":"alarm","payload":{"incidentId":"INC-B1","deviceId":"CORE-HN-01","faultCode":"BGP_FLAP"}},
                  {"type":"incident.reported","payload":{"id":"INC-B1","title":"Outage","primaryDeviceId":"AGG-HN-01"}},
                  {"type":"link.status","payload":{"linkId":"LNK-1","operStatus":"DOWN"}},
                  {"type":"node.status","payload":{"id":"AGG-HN-01","status":"CRITICAL"}}
                ]
                """);
        List<com.fasterxml.jackson.databind.JsonNode> batch = new java.util.ArrayList<>();
        array.forEach(batch::add);

        List<IngestResult> results = ingestionService.ingestBatch(batch);

        assertEquals(5, results.size());
        assertTrue(results.stream().allMatch(IngestResult::success));

        InOrder order = inOrder(topologyService, incidentService);
        order.verify(topologyService).updateDeviceStatus(eq("AGG-HN-01"), any());
        order.verify(topologyService).updateLinkStatus(eq("LNK-1"), any());
        order.verify(incidentService).createIncident(argThat(req -> "INC-B1".equals(req.id())));
        order.verify(incidentService).updateIncidentStatus(eq("INC-B1"), any());
        order.verify(incidentService).addAlarm(eq("INC-B1"), any());
    }
}
