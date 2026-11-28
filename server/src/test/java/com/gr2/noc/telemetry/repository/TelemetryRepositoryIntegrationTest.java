package com.gr2.noc.telemetry.repository;

import com.gr2.noc.telemetry.enums.OperStatus;
import com.gr2.noc.telemetry.model.DeviceTelemetrySnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class TelemetryRepositoryIntegrationTest {

    @Autowired
    private DeviceTelemetryRepository telemetryRepository;

    @Test
    @DisplayName("Should persist and retrieve latest device telemetry snapshot")
    void shouldPersistAndRetrieveLatestSnapshot() {
        Instant t1 = Instant.now().minus(10, ChronoUnit.MINUTES);
        Instant t2 = Instant.now();

        DeviceTelemetrySnapshot snap1 = DeviceTelemetrySnapshot.builder()
                .deviceId("SW-REPO-01")
                .collectedAt(t1)
                .operStatus(OperStatus.UP)
                .cpuPercent(30.0)
                .memoryPercent(45.0)
                .temperatureCelsius(40.0)
                .build();

        DeviceTelemetrySnapshot snap2 = DeviceTelemetrySnapshot.builder()
                .deviceId("SW-REPO-01")
                .collectedAt(t2)
                .operStatus(OperStatus.DEGRADED)
                .cpuPercent(85.0)
                .memoryPercent(70.0)
                .temperatureCelsius(55.0)
                .build();

        telemetryRepository.saveAll(List.of(snap1, snap2));

        DeviceTelemetrySnapshot latest = telemetryRepository
                .findTopByDeviceIdOrderByCollectedAtDesc("SW-REPO-01")
                .orElseThrow();

        assertThat(latest.getCpuPercent()).isEqualTo(85.0);
        assertThat(latest.getOperStatus()).isEqualTo(OperStatus.DEGRADED);
    }

    @Test
    @DisplayName("Should query snapshots in time window ordered chronologically")
    void shouldQuerySnapshotsInTimeWindow() {
        Instant now = Instant.now();

        DeviceTelemetrySnapshot s1 = DeviceTelemetrySnapshot.builder()
                .deviceId("SW-REPO-02")
                .collectedAt(now.minus(20, ChronoUnit.MINUTES))
                .operStatus(OperStatus.UP)
                .cpuPercent(50.0)
                .temperatureCelsius(44.0)
                .build();

        DeviceTelemetrySnapshot s2 = DeviceTelemetrySnapshot.builder()
                .deviceId("SW-REPO-02")
                .collectedAt(now.minus(5, ChronoUnit.MINUTES))
                .operStatus(OperStatus.UP)
                .cpuPercent(60.0)
                .temperatureCelsius(48.0)
                .build();

        DeviceTelemetrySnapshot outOfRange = DeviceTelemetrySnapshot.builder()
                .deviceId("SW-REPO-02")
                .collectedAt(now.minus(2, ChronoUnit.HOURS))
                .operStatus(OperStatus.UP)
                .cpuPercent(20.0)
                .build();

        telemetryRepository.saveAll(List.of(s2, s1, outOfRange));

        List<DeviceTelemetrySnapshot> window = telemetryRepository
                .findByDeviceIdAndCollectedAtBetweenOrderByCollectedAtAsc(
                        "SW-REPO-02",
                        now.minus(30, ChronoUnit.MINUTES),
                        now
                );
        assertThat(window).hasSize(2);
        assertThat(window.get(0).getCpuPercent()).isEqualTo(50.0);
        assertThat(window.get(1).getCpuPercent()).isEqualTo(60.0);
    }
}
