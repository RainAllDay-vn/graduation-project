package com.gr2.noc.telemetry.controller;

import com.gr2.noc.telemetry.dto.create.RecordDeviceTelemetrySnapshotRequest;
import com.gr2.noc.telemetry.dto.get.DeviceTelemetrySnapshotDetails;
import com.gr2.noc.telemetry.dto.get.TelemetryMetricSeries;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

/**
 * REST API Contract for Network Device Telemetry and Metrics monitoring.
 */
@RequestMapping("/api/devices/{deviceId}/telemetry")
public interface TelemetryApi {

    /**
     * Retrieve the latest telemetry snapshot (CPU, Memory, Temperature, Routes, Uptime) for a device.
     * Used by Inspector Telemetry section (Stylebook 5.3).
     */
    @GetMapping("/snapshot")
    ResponseEntity<DeviceTelemetrySnapshotDetails> getLatestSnapshot(@PathVariable String deviceId);

    /**
     * Ingest a telemetry snapshot for a device.
     */
    @PostMapping("/snapshot")
    ResponseEntity<DeviceTelemetrySnapshotDetails> recordSnapshot(
            @PathVariable String deviceId,
            @Valid @RequestBody RecordDeviceTelemetrySnapshotRequest request
    );

    /**
     * Retrieve snapshot-backed timeseries metrics for chart visualization in Inspector (CPU, MEMORY, TEMPERATURE, LOAD).
     */
    @GetMapping("/timeseries")
    ResponseEntity<TelemetryMetricSeries> getMetricTimeseries(
            @PathVariable String deviceId,
            @RequestParam String metricName,
            @RequestParam(required = false) Instant start,
            @RequestParam(required = false) Instant end
    );
}
