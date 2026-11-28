package com.gr2.noc.topology.controller;

import com.gr2.noc.topology.dto.create.CreateDeviceRequest;
import com.gr2.noc.topology.dto.create.CreateLinkRequest;
import com.gr2.noc.topology.dto.get.BlastRadiusReport;
import com.gr2.noc.topology.dto.get.DeviceDetails;
import com.gr2.noc.topology.dto.get.DeviceDirectoryPage;
import com.gr2.noc.topology.dto.get.LinkSummary;
import com.gr2.noc.topology.dto.get.TopologyGraph;
import com.gr2.noc.topology.enums.DeviceLayer;
import com.gr2.noc.topology.enums.DeviceStatus;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST API Contract for Telecom Network Topology Management and Graph Navigation.
 */
@RequestMapping("/api/topology")
public interface TopologyApi {

    /**
     * Retrieve a bounded topology graph centered on starting points.
     * Starting points are resolved from:
     * - incidentId (uses the incident's primaryDeviceId),
     * - focusNodeIds (repeatable or comma-separated),
     * - focusLayer (all devices of that layer act as starting points).
     * If none are provided, a random device (matching layer/region filters when provided) is chosen as the focus node.
     * The graph is produced by a multi-source BFS of kHop radius around the start points,
     * capped at 3 hops (default and hard cap 3; non-unlimited) and maxNodes (default and hard cap 50; closest nodes kept).
     * layer and region act as traversal filters.
     * Returns 404 if a focus id, incident id, or focus layer matches no device/incident,
     * or 400 if an incident has no primary device.
     */
    @GetMapping
    ResponseEntity<TopologyGraph> getTopology(
            @RequestParam(required = false) List<String> focusNodeIds,
            @RequestParam(required = false) DeviceLayer focusLayer,
            @RequestParam(required = false) String incidentId,
            @RequestParam(required = false) Integer kHop,
            @RequestParam(required = false) Integer maxNodes,
            @RequestParam(required = false) DeviceLayer layer,
            @RequestParam(required = false) String region
    );

    /**
     * Retrieve comprehensive details of a specific network device, including direct links.
     */
    @GetMapping("/devices/{id}")
    ResponseEntity<DeviceDetails> getDeviceById(@PathVariable String id);

    /**
     * Paged device directory with case-insensitive search (device id or name),
     * layer, status and region filters. Sorted by device id for stable pagination.
     * availableRegions lists distinct regions across all devices (independent of filters)
     * so clients can render stable filter options.
     */
    @GetMapping("/devices")
    ResponseEntity<DeviceDirectoryPage> searchDevices(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) DeviceLayer layer,
            @RequestParam(required = false) DeviceStatus status,
            @RequestParam(required = false) String region,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    );

    /**
     * Retrieve all network links in the topology (source endpoint view).
     */
    @GetMapping("/links")
    ResponseEntity<List<LinkSummary>> getLinks();

    /**
     * Calculate outage blast radius (downstream affected devices, links, and subscribers).
     */
    @GetMapping("/blast-radius/{deviceId}")
    ResponseEntity<BlastRadiusReport> calculateBlastRadius(@PathVariable String deviceId);

    /**
     * Register a new network device.
     */
    @PostMapping("/devices")
    ResponseEntity<DeviceDetails> createDevice(@Valid @RequestBody CreateDeviceRequest request);

    /**
     * Establish a new network connection link between two devices.
     */
    @PostMapping("/links")
    ResponseEntity<LinkSummary> createLink(@Valid @RequestBody CreateLinkRequest request);
}
