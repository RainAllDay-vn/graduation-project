package com.gr2.noc.telemetry.service;

import com.gr2.noc.incident.stream.NocEventStreamService;
import com.gr2.noc.incident.stream.NocStreamApplicationEvent;
import com.gr2.noc.incident.stream.NocStreamPayloads;
import com.gr2.noc.telemetry.dto.create.RecordDeviceTelemetrySnapshotRequest;
import com.gr2.noc.telemetry.dto.get.DeviceTelemetrySnapshotDetails;
import com.gr2.noc.telemetry.dto.get.TelemetryMetricSeries;
import com.gr2.noc.telemetry.dto.get.TelemetryTimeseriesPointDetails;
import com.gr2.noc.telemetry.model.DeviceTelemetrySnapshot;
import com.gr2.noc.telemetry.repository.DeviceTelemetryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TelemetryServiceImpl implements TelemetryService {

    private record SnapshotMetricSpec(String canonicalName, String unit, Function<DeviceTelemetrySnapshot, Double> extractor) {
    }

    private static final Map<String, SnapshotMetricSpec> SUPPORTED_METRICS = Map.of(
            "CPU", new SnapshotMetricSpec("CPU", "%", DeviceTelemetrySnapshot::getCpuPercent),
            "MEMORY", new SnapshotMetricSpec("MEMORY", "%", DeviceTelemetrySnapshot::getMemoryPercent),
            "TEMPERATURE", new SnapshotMetricSpec("TEMPERATURE", "°C", DeviceTelemetrySnapshot::getTemperatureCelsius),
            "LOAD", new SnapshotMetricSpec("LOAD", "%", DeviceTelemetrySnapshot::getLoadPercentage)
    );

    private final DeviceTelemetryRepository telemetryRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    public DeviceTelemetrySnapshotDetails getLatestSnapshot(String deviceId) {
        return telemetryRepository.findTopByDeviceIdOrderByCollectedAtDesc(deviceId)
                .map(DeviceTelemetrySnapshotDetails::from)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "No telemetry snapshot found for device: " + deviceId
                ));
    }

    @Override
    public TelemetryMetricSeries getMetricTimeseries(String deviceId, String metricName, Instant start, Instant end) {
        SnapshotMetricSpec spec = resolveMetricSpec(metricName);
        Instant effectiveEnd = (end != null) ? end : Instant.now();
        Instant effectiveStart = (start != null) ? start : effectiveEnd.minus(1, ChronoUnit.HOURS);

        if (effectiveStart.isAfter(effectiveEnd)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Start timestamp must be before end timestamp"
            );
        }

        List<TelemetryTimeseriesPointDetails> points = telemetryRepository
                .findByDeviceIdAndCollectedAtBetweenOrderByCollectedAtAsc(deviceId, effectiveStart, effectiveEnd)
                .stream()
                .map(snapshot -> toPoint(snapshot, spec))
                .filter(Objects::nonNull)
                .toList();

        return TelemetryMetricSeries.of(deviceId, spec.canonicalName(), spec.unit(), points);
    }

    @Override
    @Transactional
    public DeviceTelemetrySnapshotDetails recordSnapshot(String deviceId, RecordDeviceTelemetrySnapshotRequest request) {
        DeviceTelemetrySnapshot snapshot = DeviceTelemetrySnapshot.builder()
                .deviceId(deviceId)
                .collectedAt(request.collectedAt() != null ? request.collectedAt() : Instant.now())
                .operStatus(request.operStatus())
                .uptimeSeconds(request.uptimeSeconds())
                .loadPercentage(request.loadPercentage())
                .routesLearned(request.routesLearned())
                .routesUsed(request.routesUsed())
                .cpuPercent(request.cpuPercent())
                .memoryPercent(request.memoryPercent())
                .temperatureCelsius(request.temperatureCelsius())
                .build();
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to record telemetry snapshot");
        }

        DeviceTelemetrySnapshot saved = telemetryRepository.save(snapshot);
        DeviceTelemetrySnapshotDetails details = DeviceTelemetrySnapshotDetails.from(saved);
        eventPublisher.publishEvent(new NocStreamApplicationEvent(
                NocEventStreamService.EVENT_TELEMETRY_UPDATED,
                new NocStreamPayloads.TelemetryStreamPayload(deviceId, details)
        ));
        return details;
    }

    private SnapshotMetricSpec resolveMetricSpec(String metricName) {
        if (metricName == null || metricName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Metric name is required");
        }
        SnapshotMetricSpec spec = SUPPORTED_METRICS.get(metricName.trim().toUpperCase(Locale.ROOT));
        if (spec == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported telemetry metric: " + metricName
            );
        }
        return spec;
    }

    private TelemetryTimeseriesPointDetails toPoint(DeviceTelemetrySnapshot snapshot, SnapshotMetricSpec spec) {
        Double value = spec.extractor().apply(snapshot);
        if (value == null) {
            return null;
        }
        return TelemetryTimeseriesPointDetails.builder()
                .timestamp(snapshot.getCollectedAt())
                .value(value)
                .unit(spec.unit())
                .build();
    }
}
