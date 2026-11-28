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
    "AGGREGATION": ("Nokia 7750 SR", "Cisco ASR 9010", "Juniper MX480"),
    "EXCHANGE": ("Huawei NE40E", "Cisco NCS 540", "Nokia 7250 IXR"),
    "ACCESS": ("Cisco Catalyst 9300", "Juniper EX4300", "Huawei S5735"),
}

GATEWAY_HUB_CODES: tuple[str, ...] = ("HN", "HCM", "DN")

LAYER_RANK: dict[str, int] = {
    "PEER": 0,
    "IGW": 1,
    "CORE": 2,
    "AGGREGATION": 3,
    "EXCHANGE": 4,
    "ACCESS": 5,
}

LAYER_IP_THIRD_OCTET_BASE: dict[str, int] = {
    "CORE": 0,
    "AGGREGATION": 10,
    "EXCHANGE": 30,
    "ACCESS": 60,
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


def _port_name(model: str, capacity_gbps: int, idx: int) -> str:
    lower = model.lower()
    if "juniper" in lower:
        prefix = "et" if capacity_gbps >= 100 else "xe"
        return f"{prefix}-0/{idx // 24}/{idx % 24}"
    if "nokia" in lower:
        return f"1/1/c{1 + idx}/1" if capacity_gbps >= 100 else f"1/1/{1 + idx}"
    if "arista" in lower:
        return f"Ethernet{1 + idx}"
    if "huawei" in lower:
        if capacity_gbps >= 100:
            return f"100GE0/{idx // 24}/{1 + (idx % 24)}"
        if capacity_gbps >= 40:
            return f"40GE0/{idx // 24}/{1 + (idx % 24)}"
        return f"10GE0/{idx // 48}/{1 + (idx % 48)}"
    # Cisco / default
    if capacity_gbps >= 100:
        return f"HundredGigE0/{idx // 24}/{1 + (idx % 24)}"
    if capacity_gbps >= 40:
        return f"FortyGigE0/{idx // 24}/{1 + (idx % 24)}"
    return f"TenGigE0/{idx // 48}/{1 + (idx % 48)}"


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
    resolved_rx = None if link_type == "LOGICAL_IP" else rx_power_dbm
    resolved_tx = None if link_type == "LOGICAL_IP" else tx_power_dbm
    spec = LinkSpec(
        link_id=link_id,
        source_id=src.id,
        target_id=tgt.id,
        source_port=_port_name(src.model, capacity_gbps, src_idx),
        target_port=_port_name(tgt.model, capacity_gbps, tgt_idx),
        link_type=link_type,
        capacity_gbps=capacity_gbps,
        oper_status=oper_status,
        rx_power_dbm=resolved_rx,
        tx_power_dbm=resolved_tx,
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
        block_depth = 0
        current: dict[str, str] = {}
        for line in gml_path.read_text(encoding="utf-8", errors="ignore").splitlines():
            stripped = line.strip()
            if block is None and stripped in ("node [", "edge ["):
                block = stripped.split()[0]
                block_depth = 1
                current = {}
            elif block is not None:
                opens = stripped.count("[")
                closes = stripped.count("]")
                if block_depth == 1 and opens == 0 and closes == 0 and " " in stripped:
                    key, val = stripped.split(None, 1)
                    current[key] = val.strip('"')
                block_depth += opens - closes
                if block_depth <= 0:
                    if block == "node" and "id" in current:
                        graph.add_node(current["id"])
                    elif block == "edge" and "source" in current and "target" in current:
                        graph.add_edge(current["source"], current["target"])
                    block = None
                    block_depth = 0
                    current = {}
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
    register(DeviceSpec("PEER-01", "VNIX Peering Router 01", "PEER", hn["name"], "POP-HN-01", "10.250.0.1", "Cisco ASR 9904"))
    register(DeviceSpec("IGW-01", "International Gateway 01", "IGW", hn["name"], "POP-HN-01", "10.250.1.1", "Juniper PTX10008"))
    register(DeviceSpec("CORE-01", "Core Router Hà Nội 01", "CORE", hn["name"], "POP-HN-01", "10.100.0.1", "Cisco ASR 9904"))
    register(DeviceSpec("CORE-02", "Core Router Hà Nội 02", "CORE", hn["name"], "POP-HN-02", "10.100.0.2", "Cisco ASR 9904"))
    register(DeviceSpec("CORE-DN-01", "Core Router Đà Nẵng 01", "CORE", dn["name"], "POP-DN-01", "10.102.0.1", "Cisco ASR 9904", status="DEGRADED", fault_kind="CONGESTION"))
    register(DeviceSpec("CORE-HCM-01", "Core Router Hồ Chí Minh 01", "CORE", hcm["name"], "POP-HCM-01", "10.104.0.1", "Cisco ASR 9904"))

    register(DeviceSpec("SW-HN-02", "Aggregation Switch Hà Nội 02", "AGGREGATION", hn["name"], "POP-HN-02", "10.100.10.2", "Cisco ASR 9010", status="DEGRADED", fault_kind="OPTICS"))
    register(DeviceSpec("AGG-01", "Aggregation Router Hà Nội 01", "AGGREGATION", hn["name"], "POP-HN-01", "10.100.10.1", "Nokia 7750 SR"))
    register(DeviceSpec("AGG-02", "Aggregation Router Hà Nội 02", "AGGREGATION", hn["name"], "POP-HN-02", "10.100.10.3", "Nokia 7750 SR"))
    register(DeviceSpec("AGG-DN-01", "Aggregation Router Đà Nẵng 01", "AGGREGATION", dn["name"], "POP-DN-01", "10.102.10.1", "Nokia 7750 SR"))
    register(DeviceSpec("AGG-HCM-01", "Aggregation Router Hồ Chí Minh 01", "AGGREGATION", hcm["name"], "POP-HCM-01", "10.104.10.1", "Nokia 7750 SR"))

    register(DeviceSpec("EXCH-HN-01", "Metro Exchange Cầu Giấy", "EXCHANGE", hn["name"], "POP-HN-02", "10.100.30.1", "Huawei NE40E"))
    register(DeviceSpec("EXCH-HN-02", "Metro Exchange Hoàn Kiếm", "EXCHANGE", hn["name"], "POP-HN-01", "10.100.30.2", "Huawei NE40E"))

    used_ips: set[str] = {d.ip_address for d in devices}
    ip_seq_by_bucket: dict[tuple[str, str], int] = {}

    def allocate_ip(layer: str, reg: dict[str, str]) -> str:
        if layer in ("PEER", "IGW"):
            subnet_prefix = "10.250"
            third_base = 0 if layer == "PEER" else 1
            bucket = (layer, subnet_prefix)
        else:
            subnet_prefix = reg["subnet"]
            third_base = LAYER_IP_THIRD_OCTET_BASE[layer]
            bucket = (layer, reg["code"])

        idx = ip_seq_by_bucket.get(bucket, 0)
        while True:
            third = third_base + (idx // 254)
            host = (idx % 254) + 1
            candidate = f"{subnet_prefix}.{third}.{host}"
            idx += 1
            if candidate not in used_ips:
                ip_seq_by_bucket[bucket] = idx
                used_ips.add(candidate)
                return candidate

    # 2. Fill remaining nodes up to TierProfile layer targets
    gateway_regions = tuple(r for r in REGIONS if r["code"] in GATEWAY_HUB_CODES)
    layer_targets = [
        ("PEER", profile.peer_count),
        ("IGW", profile.igw_count),
        ("CORE", profile.core_count),
        ("AGGREGATION", profile.agg_count),
        ("EXCHANGE", profile.exch_count),
        ("ACCESS", profile.access_count),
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
    for layer, target in layer_targets:
        candidate_regions = gateway_regions if layer in ("PEER", "IGW") else REGIONS
        seq = len(by_layer[layer]) + 1
        while len(by_layer[layer]) < target:
            reg = min(
                candidate_regions,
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
            ip_addr = allocate_ip(layer, reg)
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

    # 4. Build top-down links (PEER -> IGW -> CORE -> AGGREGATION -> EXCHANGE -> ACCESS)
    links: list[LinkSpec] = []
    seen_pairs: set[tuple[str, str]] = set()
    port_counter: dict[str, int] = {}

    def derive_link_health(
        src: DeviceSpec,
        tgt: DeviceSpec,
        *,
        link_type: str = "PHYSICAL_FIBER",
        base_util: float = 35.0,
        is_backup: bool = False,
        force_optics_fault: bool = False,
        force_congestion: bool = False,
    ) -> tuple[str, float | None, float | None, float]:
        is_logical = link_type == "LOGICAL_IP"
        if src.status == "OFFLINE" or tgt.status == "OFFLINE":
            return "DOWN", (None if is_logical else -40.0), (None if is_logical else -40.0), 0.0

        has_optics = force_optics_fault or (
            not is_backup and (src.fault_kind == "OPTICS" or tgt.fault_kind == "OPTICS")
        )
        has_congestion = force_congestion or (
            not is_backup and (src.fault_kind == "CONGESTION" or tgt.fault_kind == "CONGESTION")
        )
        has_critical = not is_backup and (src.status == "CRITICAL" or tgt.status == "CRITICAL")

        rx: float | None = None if is_logical else round(rng.uniform(-15.5, -10.5), 1)
        tx: float | None = None if is_logical else round(rng.uniform(0.5, 2.2), 1)
        util = round(rng.uniform(2.0, 11.0), 1) if is_backup else base_util

        if not is_logical and has_optics:
            rx = round(rng.uniform(-26.5, -21.0), 1)
            return "DEGRADED", rx, tx, util
        if has_congestion:
            return "DEGRADED", rx, tx, round(rng.uniform(86.0, 96.0), 1)
        if has_critical:
            return "DEGRADED", rx, tx, util
        return "UP", rx, tx, util

    def mk_link(link_id: str, src: DeviceSpec, tgt: DeviceSpec, **kwargs) -> LinkSpec | None:
        return _add_link(links, seen_pairs, link_id, src, tgt, port_counter, **kwargs)

    # Anchor links (strictly top-down upstream -> downstream; all registered via port_counter)
    mk_link(
        "LINK-SW-HN-02-CORE-02",
        device_map["CORE-02"],
        device_map["SW-HN-02"],
        capacity_gbps=100,
        oper_status="DEGRADED",
        rx_power_dbm=-24.2,
        tx_power_dbm=1.2,
        utilization_percent=78.5,
        is_backup=False,
    )
    mk_link(
        "LINK-SW-HN-02-CORE-01",
        device_map["CORE-01"],
        device_map["SW-HN-02"],
        capacity_gbps=100,
        oper_status="UP",
        rx_power_dbm=-12.5,
        tx_power_dbm=1.5,
        utilization_percent=6.5,
        is_backup=True,
    )
    mk_link("LINK-CORE-01-CORE-02", device_map["CORE-01"], device_map["CORE-02"], capacity_gbps=200, oper_status="UP", rx_power_dbm=-10.2, tx_power_dbm=2.0, utilization_percent=54.0, is_backup=False)
    mk_link("LINK-CORE-01-IGW-01", device_map["IGW-01"], device_map["CORE-01"], capacity_gbps=100, oper_status="UP", rx_power_dbm=-11.0, tx_power_dbm=1.8, utilization_percent=62.0, is_backup=False)
    mk_link("LINK-IGW-01-PEER-01", device_map["PEER-01"], device_map["IGW-01"], link_type="LOGICAL_IP", capacity_gbps=100, oper_status="UP", rx_power_dbm=None, tx_power_dbm=None, utilization_percent=45.0, is_backup=False)

    op, rx, tx, util = derive_link_health(device_map["CORE-02"], device_map["CORE-DN-01"], base_util=41.2, force_congestion=True)
    mk_link("LINK-CORE-02-CORE-DN-01", device_map["CORE-02"], device_map["CORE-DN-01"], capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=False)
    mk_link("LINK-SW-HN-02-EXCH-HN-01", device_map["SW-HN-02"], device_map["EXCH-HN-01"], capacity_gbps=40, oper_status="UP", rx_power_dbm=-13.0, tx_power_dbm=0.5, utilization_percent=50.0, is_backup=False)
    mk_link("LINK-AGG-02-EXCH-HN-01", device_map["AGG-02"], device_map["EXCH-HN-01"], capacity_gbps=40, oper_status="UP", rx_power_dbm=-12.6, tx_power_dbm=0.7, utilization_percent=7.2, is_backup=True)
    mk_link("LINK-AGG-01-EXCH-HN-02", device_map["AGG-01"], device_map["EXCH-HN-02"], capacity_gbps=40, oper_status="UP", rx_power_dbm=-12.8, tx_power_dbm=0.8, utilization_percent=38.0, is_backup=False)
    mk_link("LINK-SW-HN-02-EXCH-HN-02", device_map["SW-HN-02"], device_map["EXCH-HN-02"], capacity_gbps=40, oper_status="UP", rx_power_dbm=-13.2, tx_power_dbm=0.6, utilization_percent=8.0, is_backup=True)

    # Backbone links (PEER + IGW + CORE)
    peers, igws, cores = by_layer["PEER"], by_layer["IGW"], by_layer["CORE"]
    backbone_nodes = peers + igws + cores
    if backbone == "gml":
        resolved_gml = gml_path if gml_path is not None else DEFAULT_GML_PATH
        if not resolved_gml.exists():
            raise FileNotFoundError(f"GML topology file not found: {resolved_gml}")
        rank_map = {dev.id: idx for idx, dev in enumerate(backbone_nodes)}
        for iu, iv in _load_gml_edges(resolved_gml, len(backbone_nodes)):
            u_dev, v_dev = backbone_nodes[iu], backbone_nodes[iv]
            src_dev, tgt_dev = (u_dev, v_dev) if rank_map[u_dev.id] < rank_map[v_dev.id] else (v_dev, u_dev)
            ltype = "LOGICAL_IP" if "PEER" in (src_dev.layer, tgt_dev.layer) else "PHYSICAL_FIBER"
            cap = 200 if src_dev.layer == "CORE" and tgt_dev.layer == "CORE" else 100
            op, rx, tx, util = derive_link_health(
                src_dev, tgt_dev, link_type=ltype, base_util=round(rng.uniform(25.0, 68.0), 1)
            )
            mk_link(
                f"LINK-{src_dev.id}-{tgt_dev.id}",
                src_dev,
                tgt_dev,
                link_type=ltype,
                capacity_gbps=cap,
                oper_status=op,
                rx_power_dbm=rx,
                tx_power_dbm=tx,
                utilization_percent=util,
            )
        # Ensure every CORE has at least one upstream IGW path without stacking full synthetic mesh
        for idx, core in enumerate(cores):
            has_parent = any(l.target_id == core.id for l in links)
            if not has_parent and igws:
                igw = igws[idx % len(igws)]
                op, rx, tx, util = derive_link_health(igw, core, base_util=round(rng.uniform(30.0, 65.0), 1))
                mk_link(f"LINK-{igw.id}-{core.id}", igw, core, capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util)
    else:
        # Acyclic PEER -> IGW -> CORE -> CORE cross-site / cross-region backbone connectivity
        for i, peer in enumerate(peers):
            if i + 1 < len(peers):
                nxt = peers[i + 1]
                op, rx, tx, util = derive_link_health(peer, nxt, link_type="LOGICAL_IP", base_util=round(rng.uniform(25.0, 55.0), 1))
                mk_link(f"LINK-{peer.id}-{nxt.id}", peer, nxt, link_type="LOGICAL_IP", capacity_gbps=200, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util)
            for j in range(2):
                igw = igws[(i + j) % len(igws)]
                op, rx, tx, util = derive_link_health(peer, igw, link_type="LOGICAL_IP", base_util=round(rng.uniform(30.0, 65.0), 1), is_backup=(j == 1))
                mk_link(f"LINK-{peer.id}-{igw.id}", peer, igw, link_type="LOGICAL_IP", capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=(j == 1))

        for i, igw in enumerate(igws):
            reg_cores = [d for d in cores if d.region == igw.region] or cores
            c1 = reg_cores[i % len(reg_cores)]
            cross_cores = [d for d in cores if d.site != igw.site and d.id != c1.id] or cores
            c2 = cross_cores[(i * 2 + 1) % len(cross_cores)]
            for j, core in enumerate((c1, c2)):
                op, rx, tx, util = derive_link_health(igw, core, base_util=round(rng.uniform(35.0, 72.0), 1), is_backup=(j == 1))
                mk_link(f"LINK-{igw.id}-{core.id}", igw, core, capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=(j == 1))

        # Acyclic forward DAG links across CORE nodes (regional + cross-region without global cycle)
        stride = max(2, len(cores) // 4)
        for i in range(len(cores)):
            core = cores[i]
            targets: list[tuple[int, bool]] = []
            if i + 1 < len(cores):
                targets.append((i + 1, False))
            if i + stride < len(cores):
                targets.append((i + stride, True))
            for tgt_idx, is_bkp in targets:
                partner = cores[tgt_idx]
                op, rx, tx, util = derive_link_health(core, partner, base_util=round(rng.uniform(28.0, 70.0), 1), is_backup=is_bkp)
                mk_link(f"LINK-{core.id}-{partner.id}", core, partner, capacity_gbps=200, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=is_bkp)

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

    def current_uplink_ids(child_id: str, parent_layer: str) -> set[str]:
        return {
            l.source_id
            for l in links
            if l.target_id == child_id and device_map[l.source_id].layer == parent_layer
        }

    # Dual-home CORE -> AGGREGATION (strictly max 2 uplinks per AGGREGATION)
    for agg in by_layer["AGGREGATION"]:
        existing = current_uplink_ids(agg.id, "CORE")
        if len(existing) >= 2:
            continue
        c1, c2 = pick_dual_homed_uplinks("CORE", agg)
        for idx, core in enumerate(c for c in (c1, c2) if c is not None and c.id not in existing):
            is_backup = (len(existing) + idx) >= 1
            op, rx, tx, util = derive_link_health(
                core, agg, base_util=round(rng.uniform(32.0, 68.0), 1), is_backup=is_backup
            )
            mk_link(f"LINK-{core.id}-{agg.id}", core, agg, capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=is_backup)
            existing.add(core.id)
            if len(existing) >= 2:
                break

    # Dual-home AGGREGATION -> EXCHANGE (strictly max 2 uplinks per EXCHANGE)
    for exch in by_layer["EXCHANGE"]:
        existing = current_uplink_ids(exch.id, "AGGREGATION")
        if len(existing) >= 2:
            continue
        a1, a2 = pick_dual_homed_uplinks("AGGREGATION", exch)
        for idx, agg in enumerate(a for a in (a1, a2) if a is not None and a.id not in existing):
            is_backup = (len(existing) + idx) >= 1
            op, rx, tx, util = derive_link_health(
                agg, exch, base_util=round(rng.uniform(25.0, 62.0), 1), is_backup=is_backup
            )
            mk_link(f"LINK-{agg.id}-{exch.id}", agg, exch, capacity_gbps=40, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=is_backup)
            existing.add(agg.id)
            if len(existing) >= 2:
                break

    # Disjoint intra-site backup pairs for AGGREGATION and EXCHANGE (same site, no closed ring cycles)
    sites_seen = sorted({d.site for d in devices if d.layer in ("AGGREGATION", "EXCHANGE")})
    for site_name in sites_seen:
        site_aggs = [d for d in by_layer["AGGREGATION"] if d.site == site_name]
        for i in range(0, len(site_aggs) - 1, 2):
            a1, a2 = site_aggs[i], site_aggs[i + 1]
            op, rx, tx, util = derive_link_health(a1, a2, is_backup=True)
            mk_link(f"LINK-{a1.id}-{a2.id}", a1, a2, capacity_gbps=100, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=True)

        site_exchs = [d for d in by_layer["EXCHANGE"] if d.site == site_name]
        for i in range(0, len(site_exchs) - 1, 2):
            e1, e2 = site_exchs[i], site_exchs[i + 1]
            op, rx, tx, util = derive_link_health(e1, e2, is_backup=True)
            mk_link(f"LINK-{e1.id}-{e2.id}", e1, e2, capacity_gbps=40, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=True)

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
            is_backup = idx == 1
            op, rx, tx, util = derive_link_health(
                exch, acc, base_util=round(rng.uniform(5.0, 58.0), 1), is_backup=is_backup
            )
            mk_link(f"LINK-{exch.id}-{acc.id}", exch, acc, capacity_gbps=10, oper_status=op, rx_power_dbm=rx, tx_power_dbm=tx, utilization_percent=util, is_backup=is_backup)

    # Propagate actual EXCHANGE -> ACCESS counts onto EXCHANGE nodes only
    for exch in by_layer["EXCHANGE"]:
        exch.access_device_count = exch_access_totals.get(exch.id, 0)
        exch.access_error_count = exch_access_errors.get(exch.id, 0)

    outgoing_links: dict[str, list[LinkSpec]] = {d.id: [] for d in devices}
    incoming_links: dict[str, list[LinkSpec]] = {d.id: [] for d in devices}
    for link in links:
        outgoing_links[link.source_id].append(link)
        incoming_links[link.target_id].append(link)

    # 5. Generate L3 NetworkService entities along actual connected topology paths
    def trace_connected_path(start: DeviceSpec, min_layer: str = "PEER") -> list[str]:
        """Walk upstream from `start` along real incoming parent links (primary + backup) to form a connected DAG."""
        min_rank = LAYER_RANK[min_layer]
        visited: set[str] = {start.id}
        ordered: list[str] = [start.id]
        frontier: list[DeviceSpec] = [start]
        while frontier:
            nxt_frontier: list[DeviceSpec] = []
            for child in frontier:
                parent_links = sorted(
                    [
                        l for l in incoming_links[child.id]
                        if LAYER_RANK[device_map[l.source_id].layer] < LAYER_RANK[child.layer]
                        and LAYER_RANK[device_map[l.source_id].layer] >= min_rank
                    ],
                    key=lambda l: (l.is_backup, l.source_id),
                )
                # Prefer primary parent + at most one backup parent at higher tiers
                for pl in parent_links[:2]:
                    p = device_map[pl.source_id]
                    if p.id not in visited:
                        visited.add(p.id)
                        ordered.append(p.id)
                        nxt_frontier.append(p)
            frontier = nxt_frontier
        ordered.reverse()
        return ordered

    def compute_service_status(dep_ids: list[str]) -> str:
        dep_set = set(dep_ids)
        # Check if any traversed device is OFFLINE or if active/degraded connectivity breaks end-to-end
        top_rank = min(LAYER_RANK[device_map[d].layer] for d in dep_ids)
        bottom_rank = max(LAYER_RANK[device_map[d].layer] for d in dep_ids)
        top_nodes = [
            d for d in dep_ids
            if LAYER_RANK[device_map[d].layer] == top_rank and device_map[d].status != "OFFLINE"
        ]
        bottom_targets = {
            d for d in dep_ids if LAYER_RANK[device_map[d].layer] == bottom_rank
        }

        if not top_nodes or any(device_map[d].status == "OFFLINE" for d in bottom_targets):
            return "OUTAGE"

        # BFS along UP/DEGRADED links across non-OFFLINE dependent nodes to model dual-homing survivability
        reachable: set[str] = set(top_nodes)
        queue = list(top_nodes)
        while queue:
            curr = queue.pop(0)
            for l in outgoing_links[curr]:
                if l.target_id in dep_set and l.oper_status != "DOWN" and device_map[l.target_id].status != "OFFLINE":
                    if l.target_id not in reachable:
                        reachable.add(l.target_id)
                        queue.append(l.target_id)

        if not any(b in reachable for b in bottom_targets):
            return "OUTAGE"

        has_fault = any(device_map[d].status != "ACTIVE" for d in dep_ids) or any(
            l.oper_status != "UP"
            for d in dep_ids
            for l in outgoing_links[d]
            if l.target_id in dep_set
        )
        return "DEGRADED" if has_fault else "OPERATIONAL"

    def make_service(
        svc_id: str,
        name: str,
        description: str,
        service_type: str,
        region: str,
        subscriber_count: int,
        anchor: DeviceSpec,
        min_layer: str,
    ) -> ServiceSpec:
        deps = trace_connected_path(anchor, min_layer=min_layer)
        return ServiceSpec(
            id=svc_id,
            name=name,
            description=description,
            service_type=service_type,
            region=region,
            status=compute_service_status(deps),
            subscriber_count=subscriber_count,
            dependent_device_ids=deps,
        )

    services: list[ServiceSpec] = []
    seen_svc_ids: set[str] = set()

    anchor_services = [
        make_service("SVC-INT-TRANSIT-HN", "Internet Transit Hà Nội", "Transit Internet quốc gia đi qua trục lõi Hà Nội.", "INTERNET_TRANSIT", hn["name"], 45000, device_map["SW-HN-02"], "IGW"),
        make_service("SVC-VPN-MPLS-HN", "VPN MPLS Doanh nghiệp Miền Bắc", "Dịch vụ VPN MPLS kết nối trụ sở doanh nghiệp tại Hà Nội.", "VPN_MPLS", hn["name"], 320, device_map["EXCH-HN-01"], "CORE"),
        make_service("SVC-VOIP-HN", "VoIP Tổng đài Hà Nội", "Điện thoại IP cho tổng đài viên và nội bộ khu vực Hà Nội.", "VOIP", hn["name"], 8200, device_map["EXCH-HN-02"], "AGGREGATION"),
        make_service("SVC-IPTV-HN", "IPTV Truyền hình Hà Nội", "Truyền hình IPTV phát tới thuê bao khu vực Hà Nội.", "IPTV", hn["name"], 15000, device_map["EXCH-HN-02"], "AGGREGATION"),
        make_service("SVC-DNS-CORE", "DNS Resolving Quốc gia", "Dịch vụ phân giải tên miền dùng chung toàn mạng.", "DNS", hn["name"], 900000, device_map["CORE-01"], "IGW"),
        make_service("SVC-CLOUD-DC-HN", "Cloud Connect DC-HN-02", "Kết nối riêng từ trung tâm dữ liệu DC-HN-02 tới lõi mạng.", "CLOUD_CONNECT", hn["name"], 120, device_map["AGG-01"], "CORE"),
        make_service("SVC-INT-TRANSIT-DN", "Internet Transit Đà Nẵng", "Transit Internet cho khách hàng miền Trung.", "INTERNET_TRANSIT", dn["name"], 21000, device_map["AGG-DN-01"], "IGW"),
        make_service("SVC-VPN-MPLS-DN", "VPN MPLS Doanh nghiệp Miền Trung", "Dịch vụ VPN MPLS cho doanh nghiệp tại miền Trung.", "VPN_MPLS", dn["name"], 140, device_map["CORE-DN-01"], "CORE"),
        make_service("SVC-DATACENTER-DN", "Datacenter Đà Nẵng", "Lưu trữ và máy chủ ảo tại datacenter Đà Nẵng.", "DATACENTER", dn["name"], 3500, device_map["AGG-DN-01"], "CORE"),
        make_service("SVC-INT-TRANSIT-HCM", "Internet Transit TP.HCM", "Transit Internet cho khách hàng miền Nam.", "INTERNET_TRANSIT", hcm["name"], 68000, device_map["CORE-HCM-01"], "IGW"),
        make_service("SVC-VOIP-HCM", "VoIP Tổng đài TP.HCM", "Điện thoại IP cho tổng đài viên khu vực TP.HCM.", "VOIP", hcm["name"], 12500, device_map["CORE-HCM-01"], "CORE"),
        make_service("SVC-DATACENTER-HCM", "Datacenter Sài Gòn", "Lưu trữ và máy chủ ảo tại datacenter Sài Gòn.", "DATACENTER", hcm["name"], 4800, device_map["CORE-HCM-01"], "CORE"),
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

        if svc_type in ("DATACENTER", "CLOUD_CONNECT"):
            pool = regional_candidates("AGGREGATION", reg["name"])
            min_layer = "CORE"
        elif svc_type == "DNS":
            pool = regional_candidates("CORE", reg["name"])
            min_layer = "IGW"
        else:
            pool = regional_candidates("EXCHANGE", reg["name"])
            min_layer = "PEER" if svc_type == "INTERNET_TRANSIT" else "CORE"

        anchor = pool[(svc_seq - 1) % len(pool)]
        subs = rng.randint(500, 90000) if svc_type in ("INTERNET_TRANSIT", "IPTV", "DNS") else rng.randint(80, 15000)
        services.append(
            make_service(
                svc_id=svc_id,
                name=f"{svc_type.replace('_', ' ').title()} {reg['code']} #{svc_seq:02d}",
                description=f"Dịch vụ {svc_type} khu vực {reg['name']} chạy qua cụm lõi {reg['code']}.",
                service_type=svc_type,
                region=reg["name"],
                subscriber_count=subs,
                anchor=anchor,
                min_layer=min_layer,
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
