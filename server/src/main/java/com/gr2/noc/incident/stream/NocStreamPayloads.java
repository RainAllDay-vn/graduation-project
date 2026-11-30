package com.gr2.noc.incident.stream;

import com.gr2.noc.incident.dto.get.AlarmSummary;
import com.gr2.noc.incident.dto.get.IncidentSummary;
import com.gr2.noc.telemetry.dto.get.DeviceTelemetrySnapshotDetails;

/**
 * Typed wire payloads emitted over {@code GET /api/incidents/stream}.
 */
public final class NocStreamPayloads {

    private NocStreamPayloads() {
    }

    public record IncidentStreamPayload(
        String eventType,
        IncidentSummary incident
    ) {
    }

    public record IncidentAlarmStreamPayload(
        String incidentId,
        AlarmSummary alarm
    ) {
    }

    public record TopologyChangeStreamPayload(
        String targetType,
        String targetId,
        String status
    ) {
    }

    public record TelemetryStreamPayload(
        String deviceId,
        DeviceTelemetrySnapshotDetails snapshot
    ) {
    }
}
