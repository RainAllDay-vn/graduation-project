"""Stratified telecom topology and L3 service generator for Neo4j."""

from __future__ import annotations

import random
import zlib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Literal

import networkx as nx

from config import DEFAULT_GML_PATH, TierProfile

REGIONS: tuple[dict[str, str], ...] = (
    {"name": "Miền Bắc - Hà Nội", "code": "HN", "site_prefix": "POP-HN", "subnet": "10.100"},
    {"name": "Miền Bắc - Hải Phòng", "code": "HP", "site_prefix": "POP-HP", "subnet": "10.101"},
    {"name": "Miền Trung - Đà Nẵng", "code": "DN", "site_prefix": "POP-DN", "subnet": "10.102"},
    {"name": "Miền Trung - Huế", "code": "HUE", "site_prefix": "POP-HUE", "subnet": "10.103"},
    {"name": "Miền Nam - TP. Hồ Chí Minh", "code": "HCM", "site_prefix": "POP-HCM", "subnet": "10.104"},
    {"name": "Miền Nam - Cần Thơ", "code": "CT", "site_prefix": "POP-CT", "subnet": "10.105"},
)

MODELS_BY_LAYER: dict[str, tuple[str, ...]] = {
    "PEER": ("Cisco ASR 9904", "Juniper MX960", "Arista 7280R3"),
    "IGW": ("Juniper PTX10008", "Cisco 8808", "Huawei NetEngine 8000"),
    "CORE": ("Cisco ASR 9904", "Juniper PTX10004", "Huawei NE40E-X8A"),
    "AGGREGATION": ("Nokia 7750 SR", "Cisco Nexus 9336C", "Juniper MX480"),
    "EXCHANGE": ("Huawei NE40E", "Cisco NCS 540", "Nokia 7250 IXR"),
    "ACCESS": ("Cisco Catalyst 9300", "Juniper EX4300", "Huawei S5735"),
}

SERVICE_TYPES: tuple[str, ...] = (
    "INTERNET_TRANSIT",
    "VPN_MPLS",
    "VOIP",
    "IPTV",
    "CLOUD_CONNECT",
    "DATACENTER",
    "DNS",
)


@dataclass
class DeviceSpec:
    id: str
    name: str
    layer: str
    region: str
    site: str
    ip_address: str
    model: str
    status: str = "ACTIVE"
    access_device_count: int = 0
    access_error_count: int = 0
    fault_kind: str | None = None  # "OPTICS" | "CONGESTION" | "CPU" | "OFFLINE" | None


@dataclass
class LinkSpec:
    link_id: str
    source_id: str
    target_id: str
    source_port: str
    target_port: str
    link_type: str = "PHYSICAL_FIBER"
    capacity_gbps: int = 100
    oper_status: str = "UP"
    rx_power_dbm: float | None = -12.0
    tx_power_dbm: float | None = 1.5
    utilization_percent: float = 35.0
    is_backup: bool = False


@dataclass
class ServiceSpec:
    id: str
    name: str
    description: str
    service_type: str
    region: str
    status: str
    subscriber_count: int
    dependent_device_ids: list[str] = field(default_factory=list)


@dataclass
class GeneratedTopology:
    devices: list[DeviceSpec]
    links: list[LinkSpec]
    services: list[ServiceSpec]
    device_map: dict[str, DeviceSpec]
    outgoing_links: dict[str, list[LinkSpec]]
    incoming_links: dict[str, list[LinkSpec]]


def _port_name(layer_a: str, layer_b: str, idx: int) -> str:
    if layer_a in ("PEER", "IGW", "CORE") and layer_b in ("PEER", "IGW", "CORE"):
        return f"HundredGigE{idx // 8}/{(idx // 2) % 4}/{1 + (idx % 12)}"
    if layer_a in ("CORE", "AGGREGATION") or layer_b in ("CORE", "AGGREGATION"):
        return f"HundredGigE0/{idx % 4}/{1 + (idx % 24)}"
    return f"TenGigE0/{idx % 4}/{1 + (idx % 48)}"


def _add_link(
    links: list[LinkSpec],
    seen_pairs: set[tuple[str, str]],
    link_id: str,
    src: DeviceSpec,
    tgt: DeviceSpec,
    port_counter: dict[str, int],
    *,
    link_type: str = "PHYSICAL_FIBER",
    capacity_gbps: int = 100,
    oper_status: str = "UP",
    rx_power_dbm: float | None = -12.0,
    tx_power_dbm: float | None = 1.5,
    utilization_percent: float = 35.0,
    is_backup: bool = False,
) -> LinkSpec | None:
    if src.id == tgt.id or (src.id, tgt.id) in seen_pairs or (tgt.id, src.id) in seen_pairs:
        return None
    seen_pairs.add((src.id, tgt.id))
    src_idx = port_counter.get(src.id, 0)
    tgt_idx = port_counter.get(tgt.id, 0)
    port_counter[src.id] = src_idx + 1
    port_counter[tgt.id] = tgt_idx + 1
    spec = LinkSpec(
        link_id=link_id,
        source_id=src.id,
        target_id=tgt.id,
        source_port=_port_name(src.layer, tgt.layer, src_idx),
        target_port=_port_name(tgt.layer, src.layer, tgt_idx),
        link_type=link_type,
        capacity_gbps=capacity_gbps,
        oper_status=oper_status,
        rx_power_dbm=rx_power_dbm,
        tx_power_dbm=tx_power_dbm,
        utilization_percent=utilization_percent,
        is_backup=is_backup,
    )
    links.append(spec)
    return spec


def _parse_gml_undirected(gml_path: Path) -> nx.Graph:
    """Parse a Topology Zoo GML file into a simple undirected graph, collapsing parallel edges."""
    try:
        raw = nx.read_gml(gml_path, label="id")
        if isinstance(raw, (nx.MultiGraph, nx.MultiDiGraph)):
            return nx.Graph(raw)
        if raw.is_directed():
            return raw.to_undirected()
        return raw
    except nx.NetworkXError:
        # Topology Zoo files sometimes contain parallel edges without declaring `multigraph 1`
        graph = nx.Graph()
        block: str | None = None
        current: dict[str, str] = {}
        for line in gml_path.read_text(encoding="utf-8", errors="ignore").splitlines():
            stripped = line.strip()
            if stripped in ("node [", "edge ["):
                block = stripped.split()[0]
                current = {}
            elif stripped == "]" and block is not None:
                if block == "node" and "id" in current:
                    graph.add_node(current["id"])
                elif block == "edge" and "source" in current and "target" in current:
                    graph.add_edge(current["source"], current["target"])
                block = None
                current = {}
            elif block is not None and " " in stripped:
                key, val = stripped.split(None, 1)
                current[key] = val.strip('"')
        return graph


def _load_gml_edges(gml_path: Path, target_nodes: int) -> list[tuple[int, int]]:
    """Load an undirected GML backbone and extract up to `target_nodes` highest-degree connected nodes."""
    graph = _parse_gml_undirected(gml_path)
    if graph.number_of_nodes() == 0:
        return []

    if not nx.is_connected(graph):
        largest_cc = max(nx.connected_components(graph), key=len)
        graph = graph.subgraph(largest_cc).copy()

    nodes_by_deg = [n for n, _ in sorted(graph.degree(), key=lambda item: item[1], reverse=True)]
    chosen = nodes_by_deg[:target_nodes]
    idx_map = {node: idx for idx, node in enumerate(chosen)}
    edges: list[tuple[int, int]] = []
    for u, v in graph.subgraph(chosen).edges():
        iu, iv = idx_map[u], idx_map[v]
        if iu != iv:
            edges.append((min(iu, iv), max(iu, iv)))
    return sorted(set(edges))


def generate_topology(
    profile: TierProfile,
    seed: int = 42,
    backbone: Literal["synthetic", "gml"] = "synthetic",
    gml_path: Path | None = None,
) -> GeneratedTopology:
    """Generate a deterministic, realistic dual-homed telecom topology + L3 services."""
    rng = random.Random(seed)
    devices: list[DeviceSpec] = []
    by_layer: dict[str, list[DeviceSpec]] = {
        "PEER": [],
        "IGW": [],
        "CORE": [],
        "AGGREGATION": [],
        "EXCHANGE": [],
        "ACCESS": [],
    }
    device_map: dict[str, DeviceSpec] = {}

    def register(dev: DeviceSpec) -> DeviceSpec:
        devices.append(dev)
        by_layer[dev.layer].append(dev)
        device_map[dev.id] = dev
        return dev

    # 1. Seed anchor infrastructure devices preserving demo IDs
    hn, dn, hcm = REGIONS[0], REGIONS[2], REGIONS[4]
    register(DeviceSpec("PEER-01", "VNIX Peering Router 01", "PEER", hn["name"], "POP-HN-VNIX", "10.250.0.1", "Cisco ASR 9904"))
    register(DeviceSpec("IGW-01", "International Gateway 01", "IGW", hn["name"], "POP-HN-01", "10.250.1.1", "Juniper PTX10008"))
    register(DeviceSpec("CORE-01", "Core Router Hà Nội 01", "CORE", hn["name"], "POP-HN-01", "10.100.0.1", "Cisco ASR 9904"))
    register(DeviceSpec("CORE-02", "Core Router Hà Nội 02", "CORE", hn["name"], "POP-HN-02", "10.100.0.2", "Cisco ASR 9904"))
    register(DeviceSpec("CORE-DN-01", "Core Router Đà Nẵng 01", "CORE", dn["name"], "POP-DN-01", "10.100.2.1", "Cisco ASR 9904", fault_kind="CONGESTION"))
    register(DeviceSpec("CORE-HCM-01", "Core Router Hồ Chí Minh 01", "CORE", hcm["name"], "POP-HCM-01", "10.100.3.1", "Cisco ASR 9904"))

    register(DeviceSpec("SW-HN-02", "Aggregation Switch Hà Nội 02", "AGGREGATION", hn["name"], "POP-HN-02", "10.100.1.2", "Cisco Nexus 9336C", status="DEGRADED", fault_kind="OPTICS"))
    register(DeviceSpec("AGG-01", "Aggregation Router Hà Nội 01", "AGGREGATION", hn["name"], "POP-HN-01", "10.100.1.1", "Nokia 7750 SR"))
    register(DeviceSpec("AGG-02", "Aggregation Router Hà Nội 02", "AGGREGATION", hn["name"], "POP-HN-02", "10.100.1.3", "Nokia 7750 SR"))
    register(DeviceSpec("AGG-DN-01", "Aggregation Router Đà Nẵng 01", "AGGREGATION", dn["name"], "POP-DN-01", "10.100.2.2", "Nokia 7750 SR"))
    register(DeviceSpec("AGG-HCM-01", "Aggregation Router Hồ Chí Minh 01", "AGGREGATION", hcm["name"], "POP-HCM-01", "10.104.1.1", "Nokia 7750 SR"))

    register(DeviceSpec("EXCH-HN-01", "Metro Exchange Cầu Giấy", "EXCHANGE", hn["name"], "EXCH-CG-01", "10.100.10.1", "Huawei NE40E"))
    register(DeviceSpec("EXCH-HN-02", "Metro Exchange Hoàn Kiếm", "EXCHANGE", hn["name"], "EXCH-HK-01", "10.100.10.2", "Huawei NE40E"))

    # 2. Fill remaining nodes up to TierProfile layer targets
    layer_targets = [
        ("PEER", profile.peer_count, "10.250.0"),
        ("IGW", profile.igw_count, "10.250.1"),
        ("CORE", profile.core_count, "10.100"),
        ("AGGREGATION", profile.agg_count, "10.110"),
        ("EXCHANGE", profile.exch_count, "10.120"),
        ("ACCESS", profile.access_count, "10.130"),
    ]
    layer_prefix = {
        "PEER": "PEER",
        "IGW": "IGW",
        "CORE": "CORE",
        "AGGREGATION": "AGG",
        "EXCHANGE": "EXCH",
        "ACCESS": "ACC",
    }

    region_layer_counts: dict[tuple[str, str], int] = {}
    site_layer_counts: dict[tuple[str, str], int] = {}
    for existing in devices:
        rkey = (existing.layer, existing.region)
        region_layer_counts[rkey] = region_layer_counts.get(rkey, 0) + 1
        skey = (existing.layer, existing.site)
        site_layer_counts[skey] = site_layer_counts.get(skey, 0) + 1

    sites_n = max(1, profile.sites_per_region)
    for layer, target, ip_prefix in layer_targets:
        seq = len(by_layer[layer]) + 1
        while len(by_layer[layer]) < target:
            reg = min(
                REGIONS,
                key=lambda r: (region_layer_counts.get((layer, r["name"]), 0), REGIONS.index(r)),
            )
            code = reg["code"]
            key = (layer, reg["name"])
            region_layer_counts[key] = region_layer_counts.get(key, 0) + 1

            dev_id = f"{layer_prefix[layer]}-{code}-{seq:03d}"
            while dev_id in device_map:
                seq += 1
                dev_id = f"{layer_prefix[layer]}-{code}-{seq:03d}"
            candidate_sites = [f"{reg['site_prefix']}-{i + 1:02d}" for i in range(sites_n)]
            site = min(candidate_sites, key=lambda s: (site_layer_counts.get((layer, s), 0), s))
            site_layer_counts[(layer, site)] = site_layer_counts.get((layer, site), 0) + 1
            ip_addr = f"{ip_prefix}.{(seq // 250) + 1}.{(seq % 250) + 1}"
            model = rng.choice(MODELS_BY_LAYER[layer])
            human_layer = layer.title()
            name = f"{human_layer} {code} #{seq:03d}"
            register(DeviceSpec(dev_id, name, layer, reg["name"], site, ip_addr, model))
            seq += 1

    # 3. Assign realistic fault states (~5-6% non-ACTIVE across non-anchor nodes)
    non_anchor_pool = [
        d for d in devices
        if d.id not in {"PEER-01", "IGW-01", "CORE-01", "CORE-02", "CORE-DN-01", "CORE-HCM-01", "SW-HN-02", "AGG-01", "AGG-02", "AGG-DN-01", "AGG-HCM-01", "EXCH-HN-01", "EXCH-HN-02"}
    ]
    rng.shuffle(non_anchor_pool)
    degraded_count = max(1, int(len(devices) * 0.04))
    critical_count = max(1, int(len(devices) * 0.015))
    offline_count = max(1, int(len(devices) * 0.005))

    for dev in non_anchor_pool[:degraded_count]:
        dev.status = "DEGRADED"
        dev.fault_kind = rng.choice(["OPTICS", "CONGESTION", "CPU"])
    offset = degraded_count
    for dev in non_anchor_pool[offset : offset + critical_count]:
        dev.status = "CRITICAL"
        dev.fault_kind = rng.choice(["OPTICS", "CPU"])
    offset += critical_count
    for dev in non_anchor_pool[offset : offset + offline_count]:
        dev.status = "OFFLINE"
        dev.fault_kind = "OFFLINE"

    # 4. Build links (anchor links first)
    links: list[LinkSpec] = []
    seen_pairs: set[tuple[str, str]] = set()
    port_counter: dict[str, int] = {}

    def mk_link(link_id: str, src: DeviceSpec, tgt: DeviceSpec, **kwargs) -> LinkSpec | None:
        return _add_link(links, seen_pairs, link_id, src, tgt, port_counter, **kwargs)

    # Anchor links matching TopologyDataInitializer scenarios
    l_fault = LinkSpec(
        link_id="LINK-SW-HN-02-CORE-02",
        source_id="SW-HN-02",
        target_id="CORE-02",
        source_port="HundredGigE0/0/1",
        target_port="HundredGigE0/0/1",
        link_type="PHYSICAL_FIBER",
        capacity_gbps=100,
        oper_status="DEGRADED",
        rx_power_dbm=-24.2,
        tx_power_dbm=1.2,
        utilization_percent=78.5,
        is_backup=False,
    )
    links.append(l_fault)
    seen_pairs.add(("SW-HN-02", "CORE-02"))

    mk_link("LINK-SW-HN-02-CORE-01", device_map["SW-HN-02"], device_map["CORE-01"], capacity_gbps=100, oper_status="UP", rx_power_dbm=-12.5, tx_power_dbm=1.5, utilization_percent=15.0, is_backup=True)
    mk_link("LINK-CORE-01-CORE-02", device_map["CORE-01"], device_map["CORE-02"], capacity_gbps=200, oper_status="UP", rx_power_dbm=-10.2, tx_power_dbm=2.0, utilization_percent=54.0, is_backup=False)
    mk_link("LINK-CORE-01-IGW-01", device_map["CORE-01"], device_map["IGW-01"], capacity_gbps=100, oper_status="UP", rx_power_dbm=-11.0, tx_power_dbm=1.8, utilization_percent=62.0, is_backup=False)
    mk_link("LINK-IGW-01-PEER-01", device_map["IGW-01"], device_map["PEER-01"], link_type="LOGICAL_IP", capacity_gbps=100, oper_status="UP", rx_power_dbm=-9.8, tx_power_dbm=2.2, utilization_percent=45.0, is_backup=False)
    mk_link("LINK-CORE-02-CORE-DN-01", device_map["CORE-02"], device_map["CORE-DN-01"], capacity_gbps=100, oper_status="UP", rx_power_dbm=-14.1, tx_power_dbm=1.0, utilization_percent=41.2, is_backup=False)
    mk_link("LINK-SW-HN-02-EXCH-HN-01", device_map["SW-HN-02"], device_map["EXCH-HN-01"], capacity_gbps=40, oper_status="UP", rx_power_dbm=-13.0, tx_power_dbm=0.5, utilization_percent=50.0, is_backup=False)
    mk_link("LINK-AGG-01-EXCH-HN-02", device_map["AGG-01"], device_map["EXCH-HN-02"], capacity_gbps=40, oper_status="UP", rx_power_dbm=-12.8, tx_power_dbm=0.8, utilization_percent=38.0, is_backup=False)

    # Backbone links (PEER + IGW + CORE)
    backbone_nodes = by_layer["PEER"] + by_layer["IGW"] + by_layer["CORE"]
    if backbone == "gml":
        resolved_gml = gml_path if gml_path is not None else DEFAULT_GML_PATH
        if resolved_gml.exists():
            for iu, iv in _load_gml_edges(resolved_gml, len(backbone_nodes)):
                u_dev, v_dev = backbone_nodes[iu], backbone_nodes[iv]
                ltype = "LOGICAL_IP" if ("PEER" in (u_dev.layer, v_dev.layer)) else "PHYSICAL_FIBER"
                mk_link(
                    f"LINK-{u_dev.id}-{v_dev.id}",
                    u_dev,
                    v_dev,
                    link_type=ltype,
                    capacity_gbps=200 if u_dev.layer == "CORE" and v_dev.layer == "CORE" else 100,
                    rx_power_dbm=round(rng.uniform(-15.5, -9.5), 1),
                    tx_power_dbm=round(rng.uniform(0.8, 2.5), 1),
                    utilization_percent=round(rng.uniform(25.0, 68.0), 1),
                )

    # Ensure PEER -> IGW -> CORE -> CORE cross-site / cross-region backbone connectivity
    peers, igws, cores = by_layer["PEER"], by_layer["IGW"], by_layer["CORE"]
    for i, peer in enumerate(peers):
        next_peer = peers[(i + 1) % len(peers)]
        mk_link(f"LINK-{peer.id}-{next_peer.id}", peer, next_peer, link_type="LOGICAL_IP", capacity_gbps=200, rx_power_dbm=None, tx_power_dbm=None, utilization_percent=round(rng.uniform(25, 55), 1))
        for j in range(2):
            igw = igws[(i + j) % len(igws)]
            mk_link(f"LINK-{peer.id}-{igw.id}", peer, igw, link_type="LOGICAL_IP", capacity_gbps=100, rx_power_dbm=round(rng.uniform(-13, -9), 1), tx_power_dbm=round(rng.uniform(1.0, 2.4), 1), utilization_percent=round(rng.uniform(30, 65), 1), is_backup=(j == 1))

    for i, igw in enumerate(igws):
        reg_cores = [d for d in cores if d.region == igw.region] or cores
        c1 = reg_cores[i % len(reg_cores)]
        cross_cores = [d for d in cores if d.site != igw.site] or cores
        c2 = cross_cores[(i * 2 + 1) % len(cross_cores)]
        for j, core in enumerate((c1, c2)):
            mk_link(f"LINK-{igw.id}-{core.id}", igw, core, capacity_gbps=100, rx_power_dbm=round(rng.uniform(-14.5, -10.0), 1), tx_power_dbm=round(rng.uniform(1.0, 2.2), 1), utilization_percent=round(rng.uniform(35, 72), 1), is_backup=(j == 1))

    for i, core in enumerate(cores):
        # Cross-site ring + cross-region core mesh
        nxt = cores[(i + 1) % len(cores)]
        cross = cores[(i + max(2, len(cores) // 4)) % len(cores)]
        for idx, partner in enumerate((nxt, cross)):
            mk_link(f"LINK-{core.id}-{partner.id}", core, partner, capacity_gbps=200, rx_power_dbm=round(rng.uniform(-15.0, -10.0), 1), tx_power_dbm=round(rng.uniform(1.0, 2.4), 1), utilization_percent=round(rng.uniform(28, 70), 1), is_backup=(idx == 1))

    def regional_candidates(layer: str, region: str) -> list[DeviceSpec]:
        same_reg = [d for d in by_layer[layer] if d.region == region]
        return same_reg if same_reg else by_layer[layer]

    def pick_dual_homed_uplinks(layer: str, child: DeviceSpec) -> tuple[DeviceSpec, DeviceSpec | None]:
        """Pick primary uplink in the same site (fallback region) and backup in a partner site in the same region."""
        same_site = [d for d in by_layer[layer] if d.site == child.site and d.id != child.id]
        same_reg = [d for d in regional_candidates(layer, child.region) if d.id != child.id]
        other_site_same_reg = [d for d in same_reg if d.site != child.site]

        primary_pool = same_site if same_site else same_reg
        seed_int = zlib.crc32(child.id.encode("utf-8"))
        primary = primary_pool[seed_int % len(primary_pool)] if primary_pool else None
        if primary is None:
            raise RuntimeError(f"No uplink candidates in layer {layer} for {child.id}")

        backup_pool = [d for d in other_site_same_reg if d.id != primary.id] or [d for d in same_reg if d.id != primary.id]
        backup_seed = zlib.crc32(f"{child.id}:b".encode("utf-8"))
        backup = backup_pool[backup_seed % len(backup_pool)] if backup_pool else None
        return primary, backup

    # Dual-home CORE -> AGGREGATION (primary in same site, backup in partner site within same region)
    for agg in by_layer["AGGREGATION"]:
        c1, c2 = pick_dual_homed_uplinks("CORE", agg)
        for idx, core in enumerate(c for c in (c1, c2) if c is not None):
            is_fault = (agg.fault_kind == "OPTICS" and idx == 0) or (core.fault_kind == "CONGESTION" and idx == 0)
            op = "DEGRADED" if agg.fault_kind == "OPTICS" and idx == 0 else ("DOWN" if agg.status == "OFFLINE" else "UP")
            rx = round(rng.uniform(-26.5, -21.0), 1) if (agg.fault_kind == "OPTICS" and idx == 0) else round(rng.uniform(-15.5, -10.5), 1)
            util = round(rng.uniform(88.0, 96.0), 1) if is_fault else (round(rng.uniform(8.0, 22.0), 1) if idx == 1 else round(rng.uniform(32.0, 68.0), 1))
            mk_link(f"LINK-{core.id}-{agg.id}", core, agg, capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=round(rng.uniform(0.8, 2.0), 1), utilization_percent=util, is_backup=(idx == 1))

    # Dual-home AGGREGATION -> EXCHANGE (primary in same site, backup in partner site within same region)
    for exch in by_layer["EXCHANGE"]:
        a1, a2 = pick_dual_homed_uplinks("AGGREGATION", exch)
        for idx, agg in enumerate(a for a in (a1, a2) if a is not None):
            is_opt = (exch.fault_kind == "OPTICS" and idx == 0)
            op = "DEGRADED" if is_opt else ("DOWN" if exch.status == "OFFLINE" else "UP")
            rx = round(rng.uniform(-25.5, -20.8), 1) if is_opt else round(rng.uniform(-16.0, -11.0), 1)
            util = round(rng.uniform(84.0, 95.0), 1) if (exch.fault_kind == "CONGESTION" and idx == 0) else (round(rng.uniform(6.0, 18.0), 1) if idx == 1 else round(rng.uniform(25.0, 62.0), 1))
            mk_link(f"LINK-{agg.id}-{exch.id}", agg, exch, capacity_gbps=40, oper_status=op, rx_power_dbm=rx, tx_power_dbm=round(rng.uniform(0.3, 1.5), 1), utilization_percent=util, is_backup=(idx == 1))

    # Intra-site redundancy rings for AGGREGATION and EXCHANGE (strictly same site)
    sites_seen = sorted({d.site for d in devices if d.layer in ("AGGREGATION", "EXCHANGE")})
    for site_name in sites_seen:
        site_aggs = [d for d in by_layer["AGGREGATION"] if d.site == site_name]
        for i in range(0, len(site_aggs) - 1, 2):
            a1, a2 = site_aggs[i], site_aggs[i + 1]
            mk_link(f"LINK-{a1.id}-{a2.id}", a1, a2, capacity_gbps=100, rx_power_dbm=round(rng.uniform(-14.5, -10.5), 1), tx_power_dbm=round(rng.uniform(0.8, 2.0), 1), utilization_percent=round(rng.uniform(22.0, 52.0), 1), is_backup=True)

        site_exchs = [d for d in by_layer["EXCHANGE"] if d.site == site_name]
        if len(site_exchs) >= 2:
            for i, e1 in enumerate(site_exchs):
                e2 = site_exchs[(i + 1) % len(site_exchs)]
                mk_link(f"LINK-{e1.id}-{e2.id}", e1, e2, capacity_gbps=40, rx_power_dbm=round(rng.uniform(-15.5, -11.0), 1), tx_power_dbm=round(rng.uniform(0.3, 1.5), 1), utilization_percent=round(rng.uniform(18.0, 48.0), 1), is_backup=True)

    # Connect EXCHANGE -> ACCESS strictly within the same site (dual-homed primary + backup in same site)
    exch_access_totals: dict[str, int] = {}
    exch_access_errors: dict[str, int] = {}
    for i, acc in enumerate(by_layer["ACCESS"]):
        same_site_exchs = [e for e in by_layer["EXCHANGE"] if e.site == acc.site]
        pool = same_site_exchs if same_site_exchs else regional_candidates("EXCHANGE", acc.region)
        e1 = pool[i % len(pool)]
        targets = [e1]
        if len(pool) > 1:
            targets.append(pool[(i + 1) % len(pool)])
        exch_access_totals[e1.id] = exch_access_totals.get(e1.id, 0) + 1
        if acc.status != "ACTIVE":
            exch_access_errors[e1.id] = exch_access_errors.get(e1.id, 0) + 1
        for idx, exch in enumerate(targets):
            op = "DOWN" if acc.status == "OFFLINE" else ("DEGRADED" if acc.status in ("DEGRADED", "CRITICAL") and idx == 0 else "UP")
            mk_link(f"LINK-{exch.id}-{acc.id}", exch, acc, capacity_gbps=10, oper_status=op, rx_power_dbm=round(rng.uniform(-17.5, -11.5), 1), tx_power_dbm=round(rng.uniform(-0.5, 1.0), 1), utilization_percent=round(rng.uniform(5.0, 58.0), 1), is_backup=(idx == 1))

    # Propagate accessDeviceCount / accessErrorCount onto EXCHANGE and AGGREGATION
    for exch in by_layer["EXCHANGE"]:
        exch.access_device_count = exch_access_totals.get(exch.id, rng.randint(12, 30))
        exch.access_error_count = exch_access_errors.get(exch.id, 1 if exch.status != "ACTIVE" else 0)
    device_map["SW-HN-02"].access_device_count = 14
    device_map["SW-HN-02"].access_error_count = 1
    for agg in by_layer["AGGREGATION"]:
        if agg.id != "SW-HN-02":
            agg.access_device_count = rng.randint(12, 32)
            agg.access_error_count = 1 if agg.status != "ACTIVE" else 0

    outgoing_links: dict[str, list[LinkSpec]] = {d.id: [] for d in devices}
    incoming_links: dict[str, list[LinkSpec]] = {d.id: [] for d in devices}
    for link in links:
        outgoing_links[link.source_id].append(link)
        incoming_links[link.target_id].append(link)

    # 5. Generate L3 NetworkService entities along actual topology paths
    services: list[ServiceSpec] = []
    seen_svc_ids: set[str] = set()

    anchor_services = [
        ServiceSpec("SVC-INT-TRANSIT-HN", "Internet Transit Hà Nội", "Transit Internet quốc gia đi qua trục lõi Hà Nội.", "INTERNET_TRANSIT", hn["name"], "DEGRADED", 45000, ["IGW-01", "CORE-01", "CORE-02", "SW-HN-02"]),
        ServiceSpec("SVC-VPN-MPLS-HN", "VPN MPLS Doanh nghiệp Miền Bắc", "Dịch vụ VPN MPLS kết nối trụ sở doanh nghiệp tại Hà Nội.", "VPN_MPLS", hn["name"], "DEGRADED", 320, ["CORE-02", "AGG-02", "EXCH-HN-01"]),
        ServiceSpec("SVC-VOIP-HN", "VoIP Tổng đài Hà Nội", "Điện thoại IP cho tổng đài viên và nội bộ khu vực Hà Nội.", "VOIP", hn["name"], "DEGRADED", 8200, ["SW-HN-02", "EXCH-HN-02"]),
        ServiceSpec("SVC-IPTV-HN", "IPTV Truyền hình Hà Nội", "Truyền hình IPTV phát tới thuê bao khu vực Hà Nội.", "IPTV", hn["name"], "OPERATIONAL", 15000, ["AGG-01", "EXCH-HN-01"]),
        ServiceSpec("SVC-DNS-CORE", "DNS Resolving Quốc gia", "Dịch vụ phân giải tên miền dùng chung toàn mạng.", "DNS", hn["name"], "OPERATIONAL", 900000, ["IGW-01", "CORE-01"]),
        ServiceSpec("SVC-CLOUD-DC-HN", "Cloud Connect DC-HN-02", "Kết nối riêng từ trung tâm dữ liệu DC-HN-02 tới lõi mạng.", "CLOUD_CONNECT", hn["name"], "OPERATIONAL", 120, ["CORE-01", "AGG-01"]),
        ServiceSpec("SVC-INT-TRANSIT-DN", "Internet Transit Đà Nẵng", "Transit Internet cho khách hàng miền Trung.", "INTERNET_TRANSIT", dn["name"], "DEGRADED", 21000, ["CORE-DN-01", "AGG-DN-01"]),
        ServiceSpec("SVC-VPN-MPLS-DN", "VPN MPLS Doanh nghiệp Miền Trung", "Dịch vụ VPN MPLS cho doanh nghiệp tại miền Trung.", "VPN_MPLS", dn["name"], "OPERATIONAL", 140, ["CORE-DN-01"]),
        ServiceSpec("SVC-DATACENTER-DN", "Datacenter Đà Nẵng", "Lưu trữ và máy chủ ảo tại datacenter Đà Nẵng.", "DATACENTER", dn["name"], "OPERATIONAL", 3500, ["AGG-DN-01"]),
        ServiceSpec("SVC-INT-TRANSIT-HCM", "Internet Transit TP.HCM", "Transit Internet cho khách hàng miền Nam.", "INTERNET_TRANSIT", hcm["name"], "OPERATIONAL", 68000, ["CORE-HCM-01"]),
        ServiceSpec("SVC-VOIP-HCM", "VoIP Tổng đài TP.HCM", "Điện thoại IP cho tổng đài viên khu vực TP.HCM.", "VOIP", hcm["name"], "OPERATIONAL", 12500, ["CORE-HCM-01"]),
        ServiceSpec("SVC-DATACENTER-HCM", "Datacenter Sài Gòn", "Lưu trữ và máy chủ ảo tại datacenter Sài Gòn.", "DATACENTER", hcm["name"], "OPERATIONAL", 4800, ["CORE-HCM-01"]),
    ]
    for svc in anchor_services:
        services.append(svc)
        seen_svc_ids.add(svc.id)

    svc_seq = 1
    while len(services) < profile.services_count:
        reg = REGIONS[(svc_seq - 1) % len(REGIONS)]
        svc_type = SERVICE_TYPES[(svc_seq - 1) % len(SERVICE_TYPES)]
        svc_id = f"SVC-{reg['code']}-{svc_type[:4]}-{svc_seq:03d}"
        svc_seq += 1
        if svc_id in seen_svc_ids:
            continue
        seen_svc_ids.add(svc_id)

        reg_igws = regional_candidates("IGW", reg["name"])
        reg_cores = regional_candidates("CORE", reg["name"])
        reg_aggs = regional_candidates("AGGREGATION", reg["name"])
        reg_exchs = regional_candidates("EXCHANGE", reg["name"])

        dep_nodes = [
            rng.choice(reg_igws),
            rng.choice(reg_cores),
            rng.choice(reg_cores),
            rng.choice(reg_aggs),
            rng.choice(reg_aggs),
            rng.choice(reg_exchs),
        ]
        # Deduplicate while preserving order
        seen_deps: list[str] = []
        for d in dep_nodes:
            if d.id not in seen_deps:
                seen_deps.append(d.id)

        dep_statuses = [device_map[did].status for did in seen_deps]
        if any(s in ("CRITICAL", "OFFLINE") for s in dep_statuses):
            svc_status = "OUTAGE"
        elif any(s == "DEGRADED" for s in dep_statuses):
            svc_status = "DEGRADED"
        else:
            svc_status = "OPERATIONAL"

        subs = rng.randint(500, 90000) if svc_type in ("INTERNET_TRANSIT", "IPTV", "DNS") else rng.randint(80, 15000)
        services.append(
            ServiceSpec(
                id=svc_id,
                name=f"{svc_type.replace('_', ' ').title()} {reg['code']} #{svc_seq:02d}",
                description=f"Dịch vụ {svc_type} khu vực {reg['name']} chạy qua cụm lõi {reg['code']}.",
                service_type=svc_type,
                region=reg["name"],
                status=svc_status,
                subscriber_count=subs,
                dependent_device_ids=seen_deps,
            )
        )

    return GeneratedTopology(
        devices=devices,
        links=links,
        services=services,
        device_map=device_map,
        outgoing_links=outgoing_links,
        incoming_links=incoming_links,
    )
