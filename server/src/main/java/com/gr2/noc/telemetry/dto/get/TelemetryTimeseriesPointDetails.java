package com.gr2.noc.telemetry.dto.get;

import lombok.Builder;

import java.time.Instant;

@Builder
public record TelemetryTimeseriesPointDetails(
    Instant timestamp,
    Double value,
    String unit
) {
}
