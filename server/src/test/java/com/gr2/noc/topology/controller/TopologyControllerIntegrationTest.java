package com.gr2.noc.topology.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gr2.noc.incident.enums.IncidentStatus;
import com.gr2.noc.incident.enums.Severity;
import com.gr2.noc.incident.model.Incident;
import com.gr2.noc.incident.repository.IncidentRepository;
import com.gr2.noc.topology.dto.create.CreateDeviceRequest;
import com.gr2.noc.topology.dto.create.CreateLinkRequest;
import com.gr2.noc.topology.enums.DeviceLayer;
import com.gr2.noc.topology.enums.DeviceStatus;
import com.gr2.noc.topology.enums.LinkType;
import org.junit.jupiter.api.BeforeEach;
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

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@WithMockUser
@Transactional
class TopologyControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private com.gr2.noc.topology.service.TopologyService topologyService;

    @BeforeEach
    void setUp() throws Exception {
        topologyService.clearAll();

        // Register test devices
        CreateDeviceRequest dev1 = CreateDeviceRequest.builder()
                .id("TEST-CORE-01")
                .name("Test Core 01")
                .layer(DeviceLayer.CORE)
                .region("Miền Bắc")
                .site("POP-01")
                .ipAddress("10.1.0.1")
                .model("ASR 9904")
                .status(DeviceStatus.ACTIVE)
                .build();

        CreateDeviceRequest dev2 = CreateDeviceRequest.builder()
                .id("TEST-AGG-01")
                .name("Test Agg 01")
                .layer(DeviceLayer.AGGREGATION)
                .region("Miền Bắc")
                .site("POP-01")
                .ipAddress("10.1.1.1")
                .model("Nexus 9336C")
                .status(DeviceStatus.DEGRADED)
                .accessDeviceCount(10)
                .accessErrorCount(1)
                .build();

        CreateDeviceRequest dev3 = CreateDeviceRequest.builder()
                .id("TEST-EXCH-01")
                .name("Test Exch 01")
                .layer(DeviceLayer.EXCHANGE)
                .region("Miền Bắc")
                .site("POP-02")
                .ipAddress("10.1.2.1")
                .model("NE40E")
                .status(DeviceStatus.ACTIVE)
                .accessDeviceCount(20)
                .build();

        CreateDeviceRequest dev4 = CreateDeviceRequest.builder()
                .id("TEST-CORE-02")
                .name("Test Core 02")
                .layer(DeviceLayer.CORE)
                .region("Miền Nam")
                .site("POP-03")
                .ipAddress("10.1.0.2")
                .model("ASR 9904")
                .status(DeviceStatus.ACTIVE)
                .build();

        mockMvc.perform(post("/api/topology/devices")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dev1)));

        mockMvc.perform(post("/api/topology/devices")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dev2)));

        mockMvc.perform(post("/api/topology/devices")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dev3)));

        mockMvc.perform(post("/api/topology/devices")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dev4)));

        // Register test links
        CreateLinkRequest link1 = CreateLinkRequest.builder()
                .linkId("TEST-LINK-AGG-CORE")
                .sourceDeviceId("TEST-AGG-01")
                .targetDeviceId("TEST-CORE-01")
                .sourcePort("HundredGigE0/0/1")
                .targetPort("HundredGigE0/0/1")
                .linkType(LinkType.PHYSICAL_FIBER)
                .capacityGbps(100)
                .operStatus("DEGRADED")
                .rxPowerDbm(-24.2)
                .txPowerDbm(1.2)
                .utilizationPercent(75.0)
                .isBackup(false)
                .build();

        CreateLinkRequest link2 = CreateLinkRequest.builder()
                .linkId("TEST-LINK-EXCH-AGG")
                .sourceDeviceId("TEST-AGG-01")
                .targetDeviceId("TEST-EXCH-01")
                .sourcePort("TenGigE0/1/1")
                .targetPort("TenGigE0/0/1")
                .linkType(LinkType.PHYSICAL_FIBER)
                .capacityGbps(40)
                .operStatus("UP")
                .rxPowerDbm(-12.0)
                .txPowerDbm(1.0)
                .utilizationPercent(40.0)
                .isBackup(false)
                .build();

        CreateLinkRequest link3 = CreateLinkRequest.builder()
                .linkId("TEST-LINK-CORE-CORE")
                .sourceDeviceId("TEST-CORE-01")
                .targetDeviceId("TEST-CORE-02")
                .sourcePort("HundredGigE0/0/2")
                .targetPort("HundredGigE0/0/2")
                .linkType(LinkType.PHYSICAL_FIBER)
                .capacityGbps(100)
                .operStatus("UP")
                .isBackup(false)
                .build();

        mockMvc.perform(post("/api/topology/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(link1)));

        mockMvc.perform(post("/api/topology/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(link2)));

        mockMvc.perform(post("/api/topology/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(link3)));
    }

    @Nested
    @DisplayName("GET /api/topology")
    class GetTopologyTests {

        @Test
        @DisplayName("Should return graph centered on focus node within kHop radius")
        void shouldReturnCenteredGraphFromFocusNode() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "TEST-AGG-01")
                            .param("kHop", "1"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.nodes[*].id", hasItems("TEST-AGG-01", "TEST-CORE-01", "TEST-EXCH-01")))
                    .andExpect(jsonPath("$.links", hasSize(greaterThanOrEqualTo(2))));
        }

        @Test
        @DisplayName("Should return 400 Bad Request when kHop is missing or invalid")
        void shouldReturn400WhenKHopMissingOrInvalid() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "TEST-AGG-01"))
                    .andExpect(status().isBadRequest());

            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "TEST-AGG-01")
                            .param("kHop", "0"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Should return 400 Bad Request when no focusNodeIds, incidentId, or site is provided")
        void shouldReturn400WhenNoTargetProvided() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("kHop", "1"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Should return empty graph when site has no matching devices")
        void shouldReturnEmptyGraphWhenSiteHasNoMatchingDevices() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("site", "UNKNOWN-SITE")
                            .param("kHop", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes", hasSize(0)))
                    .andExpect(jsonPath("$.links", hasSize(0)));
        }

        @Test
        @DisplayName("Should return 404 Not Found when focusNodeId does not exist")
        void shouldReturn404WhenFocusNodeNotFound() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "NON-EXISTENT")
                            .param("kHop", "1"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("Should return graph centered at incident epicenter when incidentId is provided")
        void shouldReturnTopologyByIncidentId() throws Exception {
            Incident incident = Incident.builder()
                    .id("INC-TOPO-TEST-01")
                    .title("Incident for topology test")
                    .severity(Severity.CRITICAL)
                    .status(IncidentStatus.INVESTIGATING)
                    .primaryDeviceId("TEST-AGG-01")
                    .openedAt(Instant.now())
                    .build();
            incidentRepository.save(incident);

            mockMvc.perform(get("/api/topology")
                            .param("incidentId", "INC-TOPO-TEST-01")
                            .param("kHop", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id", hasItems("TEST-AGG-01", "TEST-CORE-01", "TEST-EXCH-01")));
        }

        @Test
        @DisplayName("Should return 404 Not Found when incidentId does not exist")
        void shouldReturn404WhenIncidentNotFound() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("incidentId", "NON-EXISTENT-INCIDENT")
                            .param("kHop", "1"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("Should cap returned graph at maxNodes keeping the closest nodes")
        void shouldCapGraphAtMaxNodes() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "TEST-AGG-01")
                            .param("kHop", "1")
                            .param("maxNodes", "2"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes", hasSize(2)))
                    .andExpect(jsonPath("$.nodes[*].id", hasItem("TEST-AGG-01")));
        }

        @Test
        @DisplayName("Should cap topology at 50 closest nodes even when maxNodes exceeds cap")
        void shouldCapTopologyAt50Nodes() throws Exception {
            topologyService.createDevice(CreateDeviceRequest.builder()
                    .id("SUB-CAP-ROOT")
                    .name("Subgraph Cap Root")
                    .layer(DeviceLayer.CORE)
                    .build());

            for (int i = 1; i <= 60; i++) {
                String childId = "SUB-CAP-" + i;
                topologyService.createDevice(CreateDeviceRequest.builder()
                        .id(childId)
                        .name("Subgraph Cap Child " + i)
                        .layer(DeviceLayer.AGGREGATION)
                        .build());
                topologyService.createLink(CreateLinkRequest.builder()
                        .linkId("LINK-SUB-CAP-" + i)
                        .sourceDeviceId("SUB-CAP-ROOT")
                        .targetDeviceId(childId)
                        .sourcePort("et-0/0/1")
                        .targetPort("et-0/0/1")
                        .build());
            }

            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "SUB-CAP-ROOT")
                            .param("kHop", "1")
                            .param("maxNodes", "500"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes", hasSize(50)))
                    .andExpect(jsonPath("$.nodes[*].id", hasItem("SUB-CAP-ROOT")));
        }

        @Test
        @DisplayName("Should cap kHop at 3 hops when kHop exceeds 3")
        void shouldCapKHopAt3Hops() throws Exception {
            for (int i = 0; i <= 4; i++) {
                topologyService.createDevice(CreateDeviceRequest.builder()
                        .id("KHOP-CHAIN-" + i)
                        .name("KHop Chain " + i)
                        .layer(DeviceLayer.CORE)
                        .build());
                if (i > 0) {
                    topologyService.createLink(CreateLinkRequest.builder()
                            .linkId("LINK-KHOP-" + i)
                            .sourceDeviceId("KHOP-CHAIN-" + (i - 1))
                            .targetDeviceId("KHOP-CHAIN-" + i)
                            .sourcePort("et-0/0/1")
                            .targetPort("et-0/0/1")
                            .build());
                }
            }

            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "KHOP-CHAIN-0")
                            .param("kHop", "10"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id",
                            hasItems("KHOP-CHAIN-0", "KHOP-CHAIN-1", "KHOP-CHAIN-2", "KHOP-CHAIN-3")))
                    .andExpect(jsonPath("$.nodes[*].id", not(hasItem("KHOP-CHAIN-4"))));
        }

        @Test
        @DisplayName("Should union neighborhoods of multiple focus nodes")
        void shouldUnionNeighborhoodsOfMultipleFocusNodes() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "TEST-CORE-01,TEST-EXCH-01")
                            .param("kHop", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id",
                            hasItems("TEST-CORE-01", "TEST-EXCH-01", "TEST-AGG-01", "TEST-CORE-02")))
                    .andExpect(jsonPath("$.nodes[*].id", not(hasItem("UNKNOWN-DEVICE"))));
        }

        @Test
        @DisplayName("Should filter topology by site when no focusNodeIds is provided and expose availableSites")
        void shouldFilterTopologyBySiteWithoutFocusNodes() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("site", "POP-01")
                            .param("kHop", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id", hasItems("TEST-CORE-01", "TEST-AGG-01")))
                    .andExpect(jsonPath("$.nodes[*].id", not(hasItem("TEST-EXCH-01"))))
                    .andExpect(jsonPath("$.nodes[*].id", not(hasItem("TEST-CORE-02"))))
                    .andExpect(jsonPath("$.availableSites", hasItems("POP-01", "POP-02", "POP-03")));
        }

        @Test
        @DisplayName("Should apply site as traversal filter while keeping start points")
        void shouldApplySiteTraversalFilter() throws Exception {
            mockMvc.perform(get("/api/topology")
                            .param("focusNodeIds", "TEST-CORE-01")
                            .param("kHop", "1")
                            .param("site", "POP-03"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id", hasItems("TEST-CORE-01", "TEST-CORE-02")))
                    .andExpect(jsonPath("$.nodes[*].id", not(hasItem("TEST-AGG-01"))));
        }

        @Test
        @DisplayName("Should prioritize explicit focusNodeIds over incidentId when both are provided")
        void shouldPrioritizeExplicitFocusNodeIdsOverIncidentId() throws Exception {
            Incident incident = Incident.builder()
                    .id("INC-TOPO-TEST-02")
                    .title("Incident for focus precedence test")
                    .severity(Severity.CRITICAL)
                    .status(IncidentStatus.INVESTIGATING)
                    .primaryDeviceId("TEST-AGG-01")
                    .openedAt(Instant.now())
                    .build();
            incidentRepository.save(incident);

            mockMvc.perform(get("/api/topology")
                            .param("incidentId", "INC-TOPO-TEST-02")
                            .param("focusNodeIds", "TEST-CORE-02")
                            .param("kHop", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[*].id", hasItems("TEST-CORE-02", "TEST-CORE-01")))
                    .andExpect(jsonPath("$.nodes[*].id", not(hasItem("TEST-EXCH-01"))));
        }
    }

    @Nested
    @DisplayName("GET /api/topology/devices/{id}")
    class GetDeviceByIdTests {

        @Test
        @DisplayName("Should return 200 OK with detailed device info")
        void shouldReturnDeviceDetails() throws Exception {
            mockMvc.perform(get("/api/topology/devices/{id}", "TEST-AGG-01"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id", is("TEST-AGG-01")))
                    .andExpect(jsonPath("$.layer", is("AGGREGATION")))
                    .andExpect(jsonPath("$.status", is("DEGRADED")))
                    .andExpect(jsonPath("$.accessDeviceCount", is(10)))
                    .andExpect(jsonPath("$.links", hasSize(2)));
        }

        @Test
        @DisplayName("Should return 404 Not Found when device does not exist")
        void shouldReturn404WhenDeviceNotFound() throws Exception {
            mockMvc.perform(get("/api/topology/devices/{id}", "UNKNOWN-DEVICE"))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /api/topology/devices")
    class SearchDevicesTests {

        @Test
        @DisplayName("Should return paged directory sorted by device id")
        void shouldReturnPagedDirectory() throws Exception {
            mockMvc.perform(get("/api/topology/devices")
                            .param("page", "0")
                            .param("size", "2"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(4)))
                    .andExpect(jsonPath("$.totalPages", is(2)))
                    .andExpect(jsonPath("$.content", hasSize(2)))
                    .andExpect(jsonPath("$.content[0].id", is("TEST-AGG-01")))
                    .andExpect(jsonPath("$.content[1].id", is("TEST-CORE-01")));
        }

        @Test
        @DisplayName("Should search by device id or name case-insensitively")
        void shouldSearchByIdOrName() throws Exception {
            mockMvc.perform(get("/api/topology/devices").param("search", "exch"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(1)))
                    .andExpect(jsonPath("$.content[0].id", is("TEST-EXCH-01")));

            mockMvc.perform(get("/api/topology/devices").param("search", "Agg"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(1)))
                    .andExpect(jsonPath("$.content[0].id", is("TEST-AGG-01")));
        }

        @Test
        @DisplayName("Should filter by layer and region")
        void shouldFilterByLayerAndRegion() throws Exception {
            mockMvc.perform(get("/api/topology/devices").param("layer", "CORE"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(2)));

            mockMvc.perform(get("/api/topology/devices").param("region", "Miền Nam"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(1)))
                    .andExpect(jsonPath("$.content[0].id", is("TEST-CORE-02")));
        }

        @Test
        @DisplayName("Should filter by device status")
        void shouldFilterByStatus() throws Exception {
            mockMvc.perform(get("/api/topology/devices").param("status", "DEGRADED"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(1)))
                    .andExpect(jsonPath("$.content[0].id", is("TEST-AGG-01")));
        }

        @Test
        @DisplayName("Should expose distinct regions across all devices independent of filters")
        void shouldExposeAvailableRegions() throws Exception {
            mockMvc.perform(get("/api/topology/devices")
                            .param("layer", "CORE")
                            .param("size", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.availableRegions", hasItems("Miền Bắc", "Miền Nam")));
        }

        @Test
        @DisplayName("Should return empty content when page is out of range")
        void shouldReturnEmptyContentWhenPageOutOfRange() throws Exception {
            mockMvc.perform(get("/api/topology/devices")
                            .param("page", "9")
                            .param("size", "2"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content", hasSize(0)))
                    .andExpect(jsonPath("$.totalElements", is(4)));
        }
    }

    @Nested
    @DisplayName("GET /api/topology/nodes")
    class GetNodesTests {

        @Test
        @DisplayName("Should return paged topology nodes ordered by id and support search on id or name")
        void shouldReturnPagedNodesAndSupportSearch() throws Exception {
            CreateDeviceRequest extra = CreateDeviceRequest.builder()
                    .id("NODE-ALPHA-01")
                    .name("Hanoi Edge Gateway")
                    .layer(DeviceLayer.EXCHANGE)
                    .region("Miền Bắc")
                    .site("POP-01")
                    .build();
            mockMvc.perform(post("/api/topology/devices")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(extra)))
                    .andExpect(status().isCreated());

            mockMvc.perform(get("/api/topology/nodes")
                            .param("page", "1")
                            .param("size", "2"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page", is(1)))
                    .andExpect(jsonPath("$.size", is(2)))
                    .andExpect(jsonPath("$.totalElements", is(5)))
                    .andExpect(jsonPath("$.totalPages", is(3)))
                    .andExpect(jsonPath("$.content[*].id", contains("TEST-CORE-01", "TEST-CORE-02")));

            // Match by device id (case-insensitive)
            mockMvc.perform(get("/api/topology/nodes")
                            .param("search", "alpha"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(1)))
                    .andExpect(jsonPath("$.content[*].id", contains("NODE-ALPHA-01")));

            // Match by device name (case-insensitive)
            mockMvc.perform(get("/api/topology/nodes")
                            .param("search", "gateway"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(1)))
                    .andExpect(jsonPath("$.content[*].id", contains("NODE-ALPHA-01")));
        }
    }

    @Nested
    @DisplayName("GET /api/topology/links")
    class GetLinksTests {

        @Test
        @DisplayName("Should return all links from source device view")
        void shouldReturnAllLinks() throws Exception {
            mockMvc.perform(get("/api/topology/links"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(3)))
                    .andExpect(jsonPath("$[*].linkId",
                            hasItems("TEST-LINK-AGG-CORE", "TEST-LINK-EXCH-AGG", "TEST-LINK-CORE-CORE")));
        }
    }

    @Nested
    @DisplayName("GET /api/topology/blast-radius/{deviceId}")
    class BlastRadiusTests {

        @Test
        @DisplayName("Should return 200 OK with calculated blast radius report")
        void shouldCalculateBlastRadius() throws Exception {
            mockMvc.perform(get("/api/topology/blast-radius/{deviceId}", "TEST-AGG-01"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rootCauseDeviceId", is("TEST-AGG-01")))
                    .andExpect(jsonPath("$.affectedDeviceIds", hasItems("TEST-AGG-01", "TEST-CORE-01", "TEST-EXCH-01")))
                    .andExpect(jsonPath("$.estimatedAffectedSubscribers", greaterThan(0)));
        }

        @Test
        @DisplayName("Should return 404 Not Found when device does not exist")
        void shouldReturn404WhenDeviceNotFound() throws Exception {
            mockMvc.perform(get("/api/topology/blast-radius/{deviceId}", "UNKNOWN"))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("POST /api/topology/devices")
    class CreateDeviceTests {

        @Test
        @DisplayName("Should return 201 Created when request is valid")
        void shouldCreateDevice() throws Exception {
            CreateDeviceRequest request = CreateDeviceRequest.builder()
                    .id("NEW-DEV-01")
                    .name("New Device")
                    .layer(DeviceLayer.ACCESS)
                    .build();

            mockMvc.perform(post("/api/topology/devices")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id", is("NEW-DEV-01")))
                    .andExpect(jsonPath("$.layer", is("ACCESS")));
        }

        @Test
        @DisplayName("Should return 400 Bad Request when required fields missing")
        void shouldReturn400WhenInvalid() throws Exception {
            CreateDeviceRequest request = CreateDeviceRequest.builder()
                    .id("")
                    .name("")
                    .build();

            mockMvc.perform(post("/api/topology/devices")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Should return 409 Conflict when device ID exists")
        void shouldReturn409WhenDuplicate() throws Exception {
            CreateDeviceRequest request = CreateDeviceRequest.builder()
                    .id("TEST-CORE-01")
                    .name("Duplicate Core")
                    .layer(DeviceLayer.CORE)
                    .build();

            mockMvc.perform(post("/api/topology/devices")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isConflict());
        }
    }

    @Nested
    @DisplayName("POST /api/topology/links")
    class CreateLinkTests {

        @Test
        @DisplayName("Should return 201 Created when link request is valid")
        void shouldCreateLink() throws Exception {
            CreateLinkRequest request = CreateLinkRequest.builder()
                    .linkId("NEW-LINK-01")
                    .sourceDeviceId("TEST-CORE-01")
                    .targetDeviceId("TEST-AGG-01")
                    .sourcePort("GigE0/1")
                    .targetPort("GigE0/1")
                    .build();

            mockMvc.perform(post("/api/topology/links")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.linkId", is("NEW-LINK-01")))
                    .andExpect(jsonPath("$.sourceDeviceId", is("TEST-CORE-01")))
                    .andExpect(jsonPath("$.targetDeviceId", is("TEST-AGG-01")));
        }

        @Test
        @DisplayName("Should return 404 Not Found when connecting to non-existent target device")
        void shouldReturn404WhenTargetNotFound() throws Exception {
            CreateLinkRequest request = CreateLinkRequest.builder()
                    .linkId("FAIL-LINK")
                    .sourceDeviceId("TEST-CORE-01")
                    .targetDeviceId("NON-EXISTENT")
                    .sourcePort("GigE0/1")
                    .targetPort("GigE0/1")
                    .build();

            mockMvc.perform(post("/api/topology/links")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isNotFound());
        }
    }
}
