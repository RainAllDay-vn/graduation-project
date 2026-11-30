package com.gr2.noc.incident.stream;

import com.gr2.noc.incident.repository.IncidentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class NocIncidentStreamIntegrationTest {

    private static final String TEST_INCIDENT_ID = "INC-STREAM-TEST-01";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NocEventStreamService nocEventStreamService;

    @Autowired
    private IncidentRepository incidentRepository;

    @AfterEach
    void cleanup() {
        nocEventStreamService.closeAll();
        if (incidentRepository.existsById(TEST_INCIDENT_ID)) {
            incidentRepository.deleteById(TEST_INCIDENT_ID);
        }
    }

    @Test
    @DisplayName("GET /api/incidents/stream rejects unauthenticated callers")
    void shouldRejectUnauthenticatedStreamRequest() throws Exception {
        mockMvc.perform(get("/api/incidents/stream"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    @DisplayName("GET /api/incidents/stream pushes incident-created, alarm-added, and incident-updated events after commit")
    void shouldPushIncidentLifecycleEventsAfterCommit() throws Exception {
        MvcResult streamResult = mockMvc.perform(get("/api/incidents/stream"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(post("/api/incidents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "id": "%s",
                                  "title": "Optical outage in Hanoi",
                                  "severity": "CRITICAL",
                                  "region": "Miền Bắc - Hà Nội",
                                  "primaryDeviceId": "AGG-HN-01",
                                  "alarms": [
                                    {
                                      "deviceId": "AGG-HN-01",
                                      "faultCode": "OPTICS_RX_POWER_LOW",
                                      "severity": "CRITICAL",
                                      "message": "RX -33 dBm"
                                    }
                                  ]
                                }
                                """.formatted(TEST_INCIDENT_ID)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/incidents/{id}/alarms", TEST_INCIDENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "deviceId": "CORE-HN-01",
                                  "faultCode": "BGP_FLAP",
                                  "severity": "ERROR",
                                  "message": "Peer session flapped"
                                }
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(patch("/api/incidents/{id}/status", TEST_INCIDENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"INVESTIGATING\"}"))
                .andExpect(status().isOk());

        nocEventStreamService.closeAll();

        mockMvc.perform(asyncDispatch(streamResult))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:connected")))
                .andExpect(content().string(containsString("event:incident-created")))
                .andExpect(content().string(containsString("event:alarm-added")))
                .andExpect(content().string(containsString("event:incident-updated")))
                .andExpect(content().string(containsString(TEST_INCIDENT_ID)))
                .andExpect(content().string(containsString("BGP_FLAP")));
    }
}
