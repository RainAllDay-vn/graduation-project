package com.gr2.noc.telemetry.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gr2.noc.telemetry.dto.create.RecordDeviceTelemetrySnapshotRequest;
import com.gr2.noc.telemetry.enums.OperStatus;
import com.gr2.noc.telemetry.model.DeviceTelemetrySnapshot;
import com.gr2.noc.telemetry.repository.DeviceTelemetryRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@WithMockUser
@Transactional
class TelemetryControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DeviceTelemetryRepository telemetryRepository;

    @Nested
    @DisplayName("GET /api/devices/{deviceId}/telemetry/snapshot")
    class GetLatestSnapshotTests {

        @Test
        @DisplayName("Should return 200 OK with latest snapshot details")
        void shouldReturnLatestSnapshot() throws Exception {
            DeviceTelemetrySnapshot snapshot = DeviceTelemetrySnapshot.builder()
                    .deviceId("SW-HN-02")
                    .collectedAt(Instant.now())
                    .operStatus(OperStatus.DEGRADED)
                    .uptimeSeconds(3636000L)
                    .loadPercentage(34.0)
                    .cpuPercent(78.5)
                    .memoryPercent(62.1)
                    .temperatureCelsius(52.0)
                    .routesLearned(1284)
                    .routesUsed(976)
                    .build();

            telemetryRepository.save(snapshot);

            mockMvc.perform(get("/api/devices/{deviceId}/telemetry/snapshot", "SW-HN-02"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.deviceId", is("SW-HN-02")))
                    .andExpect(jsonPath("$.operStatus", is("DEGRADED")))
                    .andExpect(jsonPath("$.cpuPercent", is(78.5)))
                    .andExpect(jsonPath("$.temperatureCelsius", is(52.0)))
                    .andExpect(jsonPath("$.routesLearned", is(1284)));
        }

        @Test
        @DisplayName("Should return 404 Not Found when no snapshot exists for device")
        void shouldReturn404WhenSnapshotNotFound() throws Exception {
            mockMvc.perform(get("/api/devices/{deviceId}/telemetry/snapshot", "UNKNOWN-DEVICE"))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("POST /api/devices/{deviceId}/telemetry/snapshot")
    class RecordSnapshotTests {

        @Test
        @DisplayName("Should return 201 Created when snapshot request is valid")
        void shouldRecordSnapshotSuccessfully() throws Exception {
            RecordDeviceTelemetrySnapshotRequest request = RecordDeviceTelemetrySnapshotRequest.builder()
                    .operStatus(OperStatus.UP)
                    .uptimeSeconds(100000L)
                    .loadPercentage(25.0)
                    .cpuPercent(32.0)
                    .memoryPercent(48.0)
                    .temperatureCelsius(41.5)
                    .routesLearned(500)
                    .routesUsed(450)
                    .build();

            mockMvc.perform(post("/api/devices/{deviceId}/telemetry/snapshot", "SW-INGEST-01")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.deviceId", is("SW-INGEST-01")))
                    .andExpect(jsonPath("$.operStatus", is("UP")))
                    .andExpect(jsonPath("$.cpuPercent", is(32.0)));

            assertThat(telemetryRepository.findTopByDeviceIdOrderByCollectedAtDesc("SW-INGEST-01")).isPresent();
        }

        @Test
        @DisplayName("Should return 400 Bad Request when operStatus is null")
        void shouldReturn400WhenOperStatusNull() throws Exception {
            mockMvc.perform(post("/api/devices/{deviceId}/telemetry/snapshot", "SW-INGEST-02")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"operStatus\": null}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    @DisplayName("GET /api/devices/{deviceId}/telemetry/timeseries")
    class GetMetricTimeseriesTests {

        @Test
        @DisplayName("Should return 200 OK with snapshot-backed metric series and points")
        void shouldReturnTimeseriesPoints() throws Exception {
            Instant now = Instant.now();

            DeviceTelemetrySnapshot s1 = DeviceTelemetrySnapshot.builder()
                    .deviceId("SW-TEST-TIMESERIES")
                    .collectedAt(now.minus(30, ChronoUnit.MINUTES))
                    .operStatus(OperStatus.UP)
                    .cpuPercent(65.0)
                    .temperatureCelsius(45.0)
                    .build();

            DeviceTelemetrySnapshot s2 = DeviceTelemetrySnapshot.builder()
                    .deviceId("SW-TEST-TIMESERIES")
                    .collectedAt(now.minus(10, ChronoUnit.MINUTES))
                    .operStatus(OperStatus.DEGRADED)
                    .cpuPercent(78.5)
                    .temperatureCelsius(52.0)
                    .build();

            telemetryRepository.saveAll(List.of(s1, s2));

            mockMvc.perform(get("/api/devices/{deviceId}/telemetry/timeseries", "SW-TEST-TIMESERIES")
                            .param("metricName", "CPU")
                            .param("start", now.minus(1, ChronoUnit.HOURS).toString())
                            .param("end", now.toString()))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.deviceId", is("SW-TEST-TIMESERIES")))
                    .andExpect(jsonPath("$.metricName", is("CPU")))
                    .andExpect(jsonPath("$.unit", is("%")))
                    .andExpect(jsonPath("$.points", hasSize(2)))
                    .andExpect(jsonPath("$.points[0].value", is(65.0)))
                    .andExpect(jsonPath("$.points[1].value", is(78.5)));

            mockMvc.perform(get("/api/devices/{deviceId}/telemetry/timeseries", "SW-TEST-TIMESERIES")
                            .param("metricName", "temperature")
                            .param("start", now.minus(1, ChronoUnit.HOURS).toString())
                            .param("end", now.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.metricName", is("TEMPERATURE")))
                    .andExpect(jsonPath("$.unit", is("°C")))
                    .andExpect(jsonPath("$.points", hasSize(2)));
        }

        @Test
        @DisplayName("Should return 400 Bad Request when start timestamp is after end timestamp")
        void shouldReturn400WhenStartIsAfterEnd() throws Exception {
            Instant now = Instant.now();

            mockMvc.perform(get("/api/devices/{deviceId}/telemetry/timeseries", "SW-HN-02")
                            .param("metricName", "CPU")
                            .param("start", now.toString())
                            .param("end", now.minus(1, ChronoUnit.HOURS).toString()))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Should return 400 Bad Request when metricName is unsupported")
        void shouldReturn400WhenMetricUnsupported() throws Exception {
            mockMvc.perform(get("/api/devices/{deviceId}/telemetry/timeseries", "SW-HN-02")
                            .param("metricName", "UNKNOWN_METRIC"))
                    .andExpect(status().isBadRequest());
        }
    }
}
