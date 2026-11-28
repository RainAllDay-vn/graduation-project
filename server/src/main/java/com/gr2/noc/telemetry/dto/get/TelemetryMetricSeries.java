package com.gr2.noc.telemetry.dto.get;

import lombok.Builder;

import java.util.Collections;
import java.util.List;

@Builder
public record TelemetryMetricSeries(
    String deviceId,
    String metricName,
    String unit,
    List<TelemetryTimeseriesPointDetails> points
) {
    public static TelemetryMetricSeries of(
            String deviceId,
            String metricName,
            String unit,
            List<TelemetryTimeseriesPointDetails> points
    ) {
        List<TelemetryTimeseriesPointDetails> safePoints = (points != null)
                ? points
                : Collections.emptyList();
        return TelemetryMetricSeries.builder()
                .deviceId(deviceId)
                .metricName(metricName)
                .unit((!safePoints.isEmpty()) ? unit : null)
                .points(safePoints)
                .build();
    }
}
