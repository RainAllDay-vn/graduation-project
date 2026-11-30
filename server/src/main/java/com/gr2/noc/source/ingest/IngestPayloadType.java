package com.gr2.noc.source.ingest;

public enum IngestPayloadType {
    TELEMETRY_SNAPSHOT("telemetry.snapshot"),
    ALARM("alarm"),
    INCIDENT_REPORTED("incident.reported"),
    INCIDENT_STATUS("incident.status"),
    NODE_DISCOVERED("node.discovered"),
    NODE_STATUS("node.status"),
    NODE_REMOVED("node.removed"),
    LINK_DISCOVERED("link.discovered"),
    LINK_STATUS("link.status"),
    LINK_REMOVED("link.removed"),
    SERVICE_DISCOVERED("service.discovered"),
    SERVICE_STATUS("service.status"),
    SERVICE_DEPENDENCY("service.dependency");

    private final String wire;

    IngestPayloadType(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public static IngestPayloadType fromWire(String value) {
        for (IngestPayloadType candidate : values()) {
            if (candidate.wire.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Loại thông điệp không hỗ trợ: " + value);
    }
}
