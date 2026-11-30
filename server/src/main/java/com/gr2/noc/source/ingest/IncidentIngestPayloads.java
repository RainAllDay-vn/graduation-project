package com.gr2.noc.source.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.gr2.noc.incident.dto.create.CreateAlarmRequest;
import com.gr2.noc.incident.enums.AlarmType;
import com.gr2.noc.incident.enums.IncidentStatus;
import com.gr2.noc.incident.enums.Severity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static com.gr2.noc.source.ingest.TopologyIngestPayloads.optionalEnum;
import static com.gr2.noc.source.ingest.TopologyIngestPayloads.optionalText;
import static com.gr2.noc.source.ingest.TopologyIngestPayloads.parseEnum;
import static com.gr2.noc.source.ingest.TopologyIngestPayloads.readBoolean;
import static com.gr2.noc.source.ingest.TopologyIngestPayloads.requiredEnum;
import static com.gr2.noc.source.ingest.TopologyIngestPayloads.requiredText;
import static com.gr2.noc.source.ingest.TopologyIngestPayloads.requiredTextAny;

/**
 * Wire contract payload models and parsers for incident and alarm ingestion messages.
 */
public final class IncidentIngestPayloads {

    private IncidentIngestPayloads() {
    }

    public record IncidentReportedPayload(
        String id,
        String title,
        String description,
        IncidentStatus status,
        Severity severity,
        String region,
        String primaryDeviceId,
        Instant openedAt,
        List<CreateAlarmRequest> alarms
    ) {
    }

    public record IncidentStatusPayload(String id, IncidentStatus status) {
    }

    public record AlarmPayload(
        String id,
        String incidentId,
        String deviceId,
        Instant timestamp,
        Severity severity,
        AlarmType alarmType,
        String faultCode,
        String message,
        boolean isCurrentIncident
    ) {
        public CreateAlarmRequest toCreateAlarmRequest() {
            return CreateAlarmRequest.builder()
                    .id(id)
                    .deviceId(deviceId)
                    .timestamp(timestamp)
                    .severity(severity)
                    .alarmType(alarmType)
                    .faultCode(faultCode)
                    .message(message)
                    .isCurrentIncident(isCurrentIncident)
                    .build();
        }
    }

    public static IncidentReportedPayload parseIncidentReported(JsonNode payload, Instant envelopeOccurredAt) {
        String id = optionalText(payload, "id");
        String title = requiredText(payload, "title");
        String description = optionalText(payload, "description");
        IncidentStatus status = optionalEnum(IncidentStatus.class, payload, "status");
        Severity explicitSeverity = optionalEnum(Severity.class, payload, "severity");
        String region = optionalText(payload, "region");
        Instant openedAt = optionalInstant(payload, "openedAt");
        if (openedAt == null) {
            openedAt = envelopeOccurredAt != null ? envelopeOccurredAt : Instant.now();
        }

        JsonNode alarmsNode = payload.get("alarms");
        if (alarmsNode != null && !alarmsNode.isNull() && !alarmsNode.isArray()) {
            throw new IllegalArgumentException("payload.alarms phải là mảng");
        }

        String primaryDeviceId = optionalText(payload, "primaryDeviceId");
        if (primaryDeviceId == null && alarmsNode != null && !alarmsNode.isEmpty()) {
            JsonNode firstAlarm = alarmsNode.get(0);
            if (firstAlarm != null && firstAlarm.isObject()) {
                primaryDeviceId = optionalText(firstAlarm, "deviceId");
            }
        }
        if (primaryDeviceId == null) {
            throw new IllegalArgumentException("Thiếu trường bắt buộc: payload.primaryDeviceId");
        }

        List<AlarmPayload> parsedAlarms = parseNestedAlarms(alarmsNode, primaryDeviceId, openedAt);
        Severity incidentSeverity = resolveIncidentSeverity(explicitSeverity, parsedAlarms);

        List<CreateAlarmRequest> alarmRequests = new ArrayList<>(parsedAlarms.size());
        for (AlarmPayload item : parsedAlarms) {
            alarmRequests.add(CreateAlarmRequest.builder()
                    .id(item.id())
                    .deviceId(item.deviceId())
                    .timestamp(item.timestamp())
                    .severity(item.severity() != null ? item.severity() : incidentSeverity)
                    .alarmType(item.alarmType())
                    .faultCode(item.faultCode())
                    .message(item.message())
                    .isCurrentIncident(item.isCurrentIncident())
                    .build());
        }

        return new IncidentReportedPayload(
                id,
                title,
                description,
                status != null ? status : IncidentStatus.OPEN,
                incidentSeverity,
                region,
                primaryDeviceId,
                openedAt,
                List.copyOf(alarmRequests)
        );
    }

    public static IncidentStatusPayload parseIncidentStatus(JsonNode payload) {
        String id = requiredTextAny(payload, "id", "incidentId");
        IncidentStatus status = requiredEnum(IncidentStatus.class, payload, "status");
        return new IncidentStatusPayload(id, status);
    }

    public static AlarmPayload parseAlarm(JsonNode payload, Instant envelopeOccurredAt) {
        String id = optionalText(payload, "id");
        String incidentId = optionalText(payload, "incidentId");
        String deviceId = requiredText(payload, "deviceId");
        String faultCode = requiredText(payload, "faultCode");
        Severity severity = parseEnum(Severity.class, optionalText(payload, "severity"));
        AlarmType alarmType = optionalEnum(AlarmType.class, payload, "alarmType");
        Instant timestamp = optionalInstant(payload, "timestamp");
        if (timestamp == null) {
            timestamp = envelopeOccurredAt != null ? envelopeOccurredAt : Instant.now();
        }
        String message = optionalText(payload, "message");
        Boolean isCurrentIncident = readBoolean(payload.get("isCurrentIncident"));

        return new AlarmPayload(
                id,
                incidentId,
                deviceId,
                timestamp,
                severity != null ? severity : Severity.WARNING,
                alarmType != null ? alarmType : AlarmType.FAULT_CODE,
                faultCode,
                message != null ? message : faultCode + " tại " + deviceId,
                !Boolean.FALSE.equals(isCurrentIncident)
        );
    }

    private static List<AlarmPayload> parseNestedAlarms(
            JsonNode alarmsNode,
            String defaultDeviceId,
            Instant defaultTimestamp
    ) {
        if (alarmsNode == null || alarmsNode.isNull()) {
            return List.of();
        }
        List<AlarmPayload> results = new ArrayList<>(alarmsNode.size());
        for (JsonNode alarmNode : alarmsNode) {
            if (alarmNode == null || !alarmNode.isObject()) {
                throw new IllegalArgumentException("Mỗi phần tử trong payload.alarms phải là một JSON object");
            }
            String alarmId = optionalText(alarmNode, "id");
            String deviceId = optionalText(alarmNode, "deviceId");
            if (deviceId == null) {
                deviceId = defaultDeviceId;
            }
            String faultCode = requiredText(alarmNode, "faultCode");
            Severity severity = optionalEnum(Severity.class, alarmNode, "severity");
            AlarmType alarmType = optionalEnum(AlarmType.class, alarmNode, "alarmType");
            Instant timestamp = optionalInstant(alarmNode, "timestamp");
            if (timestamp == null) {
                timestamp = defaultTimestamp;
            }
            String message = optionalText(alarmNode, "message");
            Boolean isCurrentIncident = readBoolean(alarmNode.get("isCurrentIncident"));

            results.add(new AlarmPayload(
                    alarmId,
                    null,
                    deviceId,
                    timestamp,
                    severity,
                    alarmType != null ? alarmType : AlarmType.FAULT_CODE,
                    faultCode,
                    message != null ? message : faultCode + " tại " + deviceId,
                    !Boolean.FALSE.equals(isCurrentIncident)
            ));
        }
        return results;
    }

    private static Severity resolveIncidentSeverity(Severity explicit, List<AlarmPayload> alarms) {
        if (explicit != null) {
            return explicit;
        }
        Severity highest = null;
        for (AlarmPayload alarm : alarms) {
            if (alarm.severity() == null) {
                continue;
            }
            if (highest == null || severityRank(alarm.severity()) > severityRank(highest)) {
                highest = alarm.severity();
            }
        }
        return highest != null ? highest : Severity.WARNING;
    }

    private static int severityRank(Severity severity) {
        return switch (severity) {
            case INFO -> 0;
            case WARNING -> 1;
            case ERROR -> 2;
            case CRITICAL -> 3;
        };
    }

    private static Instant optionalInstant(JsonNode payload, String field) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            if (node.isNumber()) {
                return Instant.ofEpochMilli(node.asLong());
            }
            if (!node.isTextual()) {
                throw new IllegalArgumentException("payload." + field + " không hợp lệ");
            }
            String text = node.asText().trim();
            if (text.isBlank()) {
                return null;
            }
            return Instant.parse(text);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("payload." + field + " không phải thời gian ISO-8601 hợp lệ: " + node.asText());
        }
    }
}
