package com.gr2.noc.source.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gr2.noc.incident.dto.create.CreateIncidentRequest;
import com.gr2.noc.incident.dto.get.AlarmSummary;
import com.gr2.noc.incident.dto.get.IncidentDetails;
import com.gr2.noc.incident.dto.update.UpdateIncidentStatusRequest;
import com.gr2.noc.incident.enums.IncidentStatus;
import com.gr2.noc.incident.enums.Severity;
import com.gr2.noc.incident.model.Alarm;
import com.gr2.noc.incident.model.Incident;
import com.gr2.noc.incident.repository.AlarmRepository;
import com.gr2.noc.incident.repository.IncidentRepository;
import com.gr2.noc.incident.service.IncidentService;
import com.gr2.noc.incident.stream.NocEventStreamService;
import com.gr2.noc.incident.stream.NocStreamApplicationEvent;
import com.gr2.noc.incident.stream.NocStreamPayloads;
import com.gr2.noc.service.service.NetworkServiceService;
import com.gr2.noc.telemetry.dto.create.RecordDeviceTelemetrySnapshotRequest;
import com.gr2.noc.telemetry.enums.OperStatus;
import com.gr2.noc.telemetry.service.TelemetryService;
import com.gr2.noc.topology.dto.get.DeviceDetails;
import com.gr2.noc.topology.service.TopologyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

@Service
@Slf4j
public class SourceIngestionService {

    private static final Set<IncidentStatus> CLOSED_STATUSES = Set.of(IncidentStatus.MITIGATED, IncidentStatus.RESOLVED);

    private final TelemetryService telemetryService;
    private final IncidentService incidentService;
    private final IncidentRepository incidentRepository;
    private final AlarmRepository alarmRepository;
    private final TopologyService topologyService;
    private final NetworkServiceService networkServiceService;
    private final ObjectMapper objectMapper;
    private final @Nullable ApplicationEventPublisher eventPublisher;

    public SourceIngestionService(
            TelemetryService telemetryService,
            IncidentService incidentService,
            IncidentRepository incidentRepository,
            AlarmRepository alarmRepository,
            TopologyService topologyService,
            NetworkServiceService networkServiceService,
            ObjectMapper objectMapper
    ) {
        this(telemetryService, incidentService, incidentRepository, alarmRepository,
                topologyService, networkServiceService, objectMapper, null);
    }

    @Autowired
    public SourceIngestionService(
            TelemetryService telemetryService,
            IncidentService incidentService,
            IncidentRepository incidentRepository,
            AlarmRepository alarmRepository,
            TopologyService topologyService,
            NetworkServiceService networkServiceService,
            ObjectMapper objectMapper,
            @Nullable ApplicationEventPublisher eventPublisher
    ) {
        this.telemetryService = telemetryService;
        this.incidentService = incidentService;
        this.incidentRepository = incidentRepository;
        this.alarmRepository = alarmRepository;
        this.topologyService = topologyService;
        this.networkServiceService = networkServiceService;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    public IngestResult ingest(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return IngestResult.failed("Thông điệp rỗng");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(rawJson);
        } catch (Exception e) {
            log.warn("Failed to ingest message: {}", e.getMessage());
            return IngestResult.failed("Lỗi xử lý thông điệp: Thông điệp không phải JSON hợp lệ");
        }
        return ingest(root);
    }

    /**
     * Ingest a batch of messages in dependency order (nodes before links/services,
     * discovery before status/telemetry, and link removals before node removals)
     * while preserving arrival order within each tier.
     */
    public List<IngestResult> ingestBatch(List<JsonNode> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        List<JsonNode> ordered = messages.stream()
                .sorted(Comparator.comparingInt(this::batchPriority))
                .toList();
        List<IngestResult> results = new ArrayList<>(ordered.size());
        for (JsonNode message : ordered) {
            results.add(ingest(message));
        }
        return results;
    }

    public IngestResult ingest(JsonNode root) {
        if (root == null || !root.isObject()) {
            return IngestResult.failed("Lỗi xử lý thông điệp: Thông điệp phải là một JSON object");
        }
        try {
            IngestMessage message = IngestMessage.parse(root);
            return switch (message.type()) {
                case TELEMETRY_SNAPSHOT -> handleTelemetrySnapshot(message.payload());
                case ALARM -> handleAlarm(message.payload(), message.occurredAt());
                case INCIDENT_REPORTED -> handleIncidentReported(message.payload(), message.occurredAt());
                case INCIDENT_STATUS -> handleIncidentStatus(message.payload());
                case NODE_DISCOVERED -> {
                    topologyService.upsertDevice(TopologyIngestPayloads.parseNodeDiscovered(message.payload()));
                    yield IngestResult.success(1);
                }
                case NODE_STATUS -> {
                    TopologyIngestPayloads.NodeStatusPayload parsed =
                            TopologyIngestPayloads.parseNodeStatus(message.payload());
                    topologyService.updateDeviceStatus(parsed.id(), parsed.request());
                    yield IngestResult.success(1);
                }
                case NODE_REMOVED -> {
                    TopologyIngestPayloads.NodeRemovedPayload parsed =
                            TopologyIngestPayloads.parseNodeRemoved(message.payload());
                    topologyService.removeDevice(parsed.id(), parsed.hardDelete());
                    yield IngestResult.success(1);
                }
                case LINK_DISCOVERED -> {
                    topologyService.upsertLink(TopologyIngestPayloads.parseLinkDiscovered(message.payload()));
                    yield IngestResult.success(1);
                }
                case LINK_STATUS -> {
                    TopologyIngestPayloads.LinkStatusPayload parsed =
                            TopologyIngestPayloads.parseLinkStatus(message.payload());
                    topologyService.updateLinkStatus(parsed.linkId(), parsed.request());
                    yield IngestResult.success(1);
                }
                case LINK_REMOVED -> {
                    TopologyIngestPayloads.LinkRemovedPayload parsed =
                            TopologyIngestPayloads.parseLinkRemoved(message.payload());
                    topologyService.removeLink(parsed.linkId(), parsed.hardDelete());
                    yield IngestResult.success(1);
                }
                case SERVICE_DISCOVERED -> {
                    networkServiceService.upsertService(
                            TopologyIngestPayloads.parseServiceDiscovered(message.payload()));
                    yield IngestResult.success(1);
                }
                case SERVICE_STATUS -> {
                    TopologyIngestPayloads.ServiceStatusPayload parsed =
                            TopologyIngestPayloads.parseServiceStatus(message.payload());
                    networkServiceService.updateServiceStatus(parsed.id(), parsed.status());
                    yield IngestResult.success(1);
                }
                case SERVICE_DEPENDENCY -> {
                    TopologyIngestPayloads.ServiceDependencyPayload parsed =
                            TopologyIngestPayloads.parseServiceDependency(message.payload());
                    networkServiceService.syncDependencies(parsed.id(), parsed.dependentDeviceIds());
                    yield IngestResult.success(1);
                }
            };
        } catch (ResponseStatusException e) {
            String reason = e.getReason() != null ? e.getReason() : e.getMessage();
            log.warn("Failed to ingest message: {}", reason);
            return IngestResult.failed("Lỗi xử lý thông điệp: " + reason);
        } catch (Exception e) {
            log.warn("Failed to ingest message: {}", e.getMessage());
            return IngestResult.failed("Lỗi xử lý thông điệp: " + e.getMessage());
        }
    }

    private int batchPriority(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Integer.MAX_VALUE;
        }
        String typeWire = node.path("type").asText(null);
        if (typeWire == null || typeWire.isBlank()) {
            return Integer.MAX_VALUE;
        }
        try {
            return switch (IngestPayloadType.fromWire(typeWire)) {
                case NODE_DISCOVERED -> 0;
                case NODE_STATUS -> 1;
                case LINK_DISCOVERED, SERVICE_DISCOVERED -> 2;
                case LINK_STATUS, SERVICE_STATUS, SERVICE_DEPENDENCY -> 3;
                case INCIDENT_REPORTED -> 4;
                case TELEMETRY_SNAPSHOT, ALARM, INCIDENT_STATUS -> 5;
                case LINK_REMOVED -> 6;
                case NODE_REMOVED -> 7;
            };
        } catch (IllegalArgumentException e) {
            return Integer.MAX_VALUE;
        }
    }

    private IngestResult handleTelemetrySnapshot(JsonNode payload) {
        String deviceId = requiredText(payload, "deviceId");
        String operStatusWire = payload.path("operStatus").asText(null);
        OperStatus operStatus = parseEnum(OperStatus.class, operStatusWire);
        if (operStatus == null) {
            return IngestResult.failed("payload.operStatus không hợp lệ: " + operStatusWire);
        }
        RecordDeviceTelemetrySnapshotRequest request = RecordDeviceTelemetrySnapshotRequest.builder()
                .collectedAt(IngestMessage.readInstant(payload.get("collectedAt")))
                .operStatus(operStatus)
                .uptimeSeconds(readLong(payload.get("uptimeSeconds")))
                .loadPercentage(readDouble(payload.get("loadPercentage")))
                .routesLearned(readInt(payload.get("routesLearned")))
                .routesUsed(readInt(payload.get("routesUsed")))
                .cpuPercent(readDouble(payload.get("cpuPercent")))
                .memoryPercent(readDouble(payload.get("memoryPercent")))
                .temperatureCelsius(readDouble(payload.get("temperatureCelsius")))
                .build();
        telemetryService.recordSnapshot(deviceId, request);
        return IngestResult.success(1);
    }

    private IngestResult handleIncidentReported(JsonNode payload, Instant occurredAt) {
        IncidentIngestPayloads.IncidentReportedPayload parsed =
                IncidentIngestPayloads.parseIncidentReported(payload, occurredAt);

        if (parsed.id() != null && incidentRepository.existsById(parsed.id())) {
            return IngestResult.failed("Sự cố đã tồn tại: " + parsed.id());
        }

        DeviceDetails primaryDevice = findExistingDevice(parsed.primaryDeviceId());
        if (primaryDevice == null) {
            return IngestResult.failed("Không tìm thấy thiết bị tâm chấn: " + parsed.primaryDeviceId());
        }

        String incidentId = parsed.id() != null
                ? parsed.id()
                : generateId("INC-SRC-", incidentRepository::existsById);
        String region = parsed.region() != null ? parsed.region() : primaryDevice.region();

        incidentService.createIncident(CreateIncidentRequest.builder()
                .id(incidentId)
                .title(parsed.title())
                .description(parsed.description())
                .status(parsed.status())
                .severity(parsed.severity())
                .region(region)
                .primaryDeviceId(parsed.primaryDeviceId())
                .openedAt(parsed.openedAt())
                .alarms(parsed.alarms())
                .build());
        return IngestResult.success(1);
    }

    private IngestResult handleIncidentStatus(JsonNode payload) {
        IncidentIngestPayloads.IncidentStatusPayload parsed =
                IncidentIngestPayloads.parseIncidentStatus(payload);
        incidentService.updateIncidentStatus(
                parsed.id(),
                new UpdateIncidentStatusRequest(parsed.status())
        );
        return IngestResult.success(1);
    }

    private IngestResult handleAlarm(JsonNode payload, Instant occurredAt) {
        IncidentIngestPayloads.AlarmPayload parsed = IncidentIngestPayloads.parseAlarm(payload, occurredAt);

        if (parsed.incidentId() != null) {
            incidentService.addAlarm(parsed.incidentId(), parsed.toCreateAlarmRequest());
            return IngestResult.success(1);
        }

        Incident incident = findOpenIncident(parsed.deviceId());
        if (incident == null) {
            incident = createIncidentForAlarm(parsed.deviceId(), parsed.faultCode(), parsed.severity());
        }
        String alarmId = parsed.id() != null
                ? parsed.id()
                : generateId("ALM-", alarmRepository::existsById);
        Alarm alarm = Alarm.builder()
                .id(alarmId)
                .incident(incident)
                .deviceId(parsed.deviceId())
                .timestamp(parsed.timestamp())
                .severity(parsed.severity())
                .alarmType(parsed.alarmType())
                .faultCode(parsed.faultCode())
                .message(parsed.message())
                .isCurrentIncident(parsed.isCurrentIncident())
                .build();
        Alarm saved = alarmRepository.save(alarm);
        if (eventPublisher != null) {
            Alarm persisted = saved != null ? saved : alarm;
            eventPublisher.publishEvent(new NocStreamApplicationEvent(
                    NocEventStreamService.EVENT_ALARM_ADDED,
                    new NocStreamPayloads.IncidentAlarmStreamPayload(
                            incident.getId(),
                            AlarmSummary.from(persisted)
                    )
            ));
        }
        return IngestResult.success(1);
    }

    private DeviceDetails findExistingDevice(String deviceId) {
        try {
            return topologyService.getDeviceById(deviceId);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return null;
            }
            throw e;
        }
    }

    private Incident findOpenIncident(String deviceId) {
        return incidentRepository.findByPrimaryDeviceIdOrderByCreatedAtDesc(deviceId).stream()
                .filter(incident -> !CLOSED_STATUSES.contains(incident.getStatus()))
                .findFirst()
                .orElse(null);
    }

    private Incident createIncidentForAlarm(String deviceId, String faultCode, Severity severity) {
        IncidentDetails created = incidentService.createIncident(CreateIncidentRequest.builder()
                .id(generateId("INC-MQ-", incidentRepository::existsById))
                .title("Cảnh báo " + faultCode + " tại " + deviceId)
                .status(IncidentStatus.OPEN)
                .severity(severity)
                .primaryDeviceId(deviceId)
                .build());
        return incidentRepository.findById(created.id())
                .orElseThrow(() -> new IllegalStateException("Không tải lại được sự cố vừa tạo: " + created.id()));
    }

    private <E extends Enum<E>> E parseEnum(Class<E> type, String wire) {
        if (wire == null || wire.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, wire.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String requiredText(JsonNode payload, String field) {
        String value = payload.path(field).asText(null);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Thiếu trường bắt buộc: payload." + field);
        }
        return value.trim();
    }

    private Double readDouble(JsonNode node) {
        return node != null && !node.isNull() ? node.asDouble() : null;
    }

    private Long readLong(JsonNode node) {
        return node != null && !node.isNull() ? node.asLong() : null;
    }

    private Integer readInt(JsonNode node) {
        return node != null && !node.isNull() ? node.asInt() : null;
    }

    private String generateId(String prefix, Predicate<String> exists) {
        String candidate;
        do {
            candidate = prefix + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        } while (exists.test(candidate));
        return candidate;
    }
}
