"""Live demo orchestrator & reset workflow driving RabbitMQ -> SourceIngestionService -> SSE."""

from __future__ import annotations

import http.cookiejar
import json
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable

import pika

from config import DemoSettings

DEFAULT_DEMO_STATE_PATH = Path(__file__).resolve().parents[1] / ".demo_state.json"

LAYER_RANK: dict[str, int] = {
    "CORE": 0,
    "AGGREGATION": 1,
    "IGW": 2,
    "EXCHANGE": 3,
    "PEER": 4,
    "ACCESS": 5,
}


@dataclass(frozen=True)
class DemoTarget:
    incident_id: str
    site: str
    primary_device: str
    upstream_device: str
    link_id: str
    primary_port: str
    upstream_port: str
    baseline_rx_power_dbm: float
    baseline_utilization_percent: float


@dataclass(frozen=True)
class DemoRunResult:
    incident_id: str
    site: str
    primary_device: str
    upstream_device: str
    link_id: str
    messages_published: int
    elapsed_seconds: float


@dataclass(frozen=True)
class DemoResetResult:
    resolved_incidents: list[str]
    restored_devices: list[str]
    restored_links: list[str]
    messages_published: int


class NocApiClient:
    """Minimal stdlib HTTP client holding a JSESSIONID session cookie."""

    def __init__(self, base_url: str, timeout_seconds: float = 10.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout_seconds = timeout_seconds
        self._cookie_jar = http.cookiejar.CookieJar()
        self._opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self._cookie_jar)
        )

    def login(self, email: str, password: str) -> dict[str, Any]:
        return self._request("POST", "/api/auth/login", {"email": email, "password": password})

    def get_json(self, path: str, params: dict[str, Any] | None = None) -> Any:
        if params:
            filtered = {k: v for k, v in params.items() if v is not None}
            if filtered:
                path = f"{path}?{urllib.parse.urlencode(filtered)}"
        return self._request("GET", path)

    def post_json(self, path: str, body: dict[str, Any]) -> Any:
        return self._request("POST", path, body)

    def _request(self, method: str, path: str, body: dict[str, Any] | None = None) -> Any:
        url = f"{self.base_url}{path}"
        headers = {"Accept": "application/json"}
        data: bytes | None = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body).encode("utf-8")

        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with self._opener.open(req, timeout=self.timeout_seconds) as resp:
                raw = resp.read().decode("utf-8").strip()
                return json.loads(raw) if raw else None
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", errors="replace").strip()
            raise RuntimeError(f"{method} {path} returned HTTP {exc.code}: {detail or exc.reason}") from exc
        except urllib.error.URLError as exc:
            raise RuntimeError(
                f"Cannot reach NOC server at {self.base_url} ({exc.reason}). "
                "Ensure Spring Boot is running before starting the demo."
            ) from exc


def _iso(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


def envelope(msg_type: str, payload: dict[str, Any], occurred_at: datetime) -> dict[str, Any]:
    return {
        "type": msg_type,
        "occurredAt": _iso(occurred_at),
        "payload": payload,
    }


def select_demo_target(
    graph: dict[str, Any],
    *,
    incident_id: str | None = None,
    preferred_site: str = "POP-HN-01",
    now: datetime | None = None,
) -> DemoTarget:
    """Pick a healthy CORE <-> AGGREGATION (or best active uplink) pair from a topology graph."""
    nodes = graph.get("nodes") or []
    links = graph.get("links") or []
    nodes_by_id = {n["id"]: n for n in nodes if isinstance(n, dict) and n.get("id")}

    candidates: list[tuple[int, dict[str, Any], dict[str, Any], dict[str, Any]]] = []
    for link in links:
        if not isinstance(link, dict):
            continue
        if str(link.get("operStatus") or "").upper() != "UP":
            continue
        if bool(link.get("isBackup")):
            continue

        src = nodes_by_id.get(link.get("sourceDeviceId"))
        dst = nodes_by_id.get(link.get("targetDeviceId"))
        if not src or not dst:
            continue
        if src.get("status") != "ACTIVE" or dst.get("status") != "ACTIVE":
            continue

        src_layer = str(src.get("layer") or "")
        dst_layer = str(dst.get("layer") or "")
        if src_layer == "CORE" and dst_layer == "AGGREGATION":
            priority, primary, upstream = 0, dst, src
        elif dst_layer == "CORE" and src_layer == "AGGREGATION":
            priority, primary, upstream = 0, src, dst
        elif LAYER_RANK.get(src_layer, 99) < LAYER_RANK.get(dst_layer, 99):
            priority = 1 + LAYER_RANK.get(src_layer, 9)
            primary, upstream = dst, src
        elif LAYER_RANK.get(dst_layer, 99) < LAYER_RANK.get(src_layer, 99):
            priority = 1 + LAYER_RANK.get(dst_layer, 9)
            primary, upstream = src, dst
        else:
            priority, primary, upstream = 10, dst, src

        # Prefer links inside the preferred site when available
        if primary.get("site") != preferred_site and upstream.get("site") != preferred_site:
            priority += 20

        candidates.append((priority, primary, upstream, link))

    if not candidates:
        raise RuntimeError(
            "No healthy ACTIVE/UP uplink pair found in topology. "
            "Reseed or reset demo state before starting a new demo."
        )

    candidates.sort(key=lambda item: (item[0], item[1]["id"], item[3].get("linkId") or ""))
    _, primary, upstream, link = candidates[0]

    ts = now or datetime.now(timezone.utc)
    resolved_incident_id = incident_id or f"INC-DEMO-{ts.strftime('%Y%m%d-%H%M%S')}"
    primary_is_source = link.get("sourceDeviceId") == primary["id"]
    primary_port = str(link.get("sourcePort") if primary_is_source else link.get("targetPort") or "Xe0/0/1")
    upstream_port = str(link.get("targetPort") if primary_is_source else link.get("sourcePort") or "Hu0/0/1")

    rx_raw = link.get("rxPowerDbm")
    util_raw = link.get("utilizationPercent")
    baseline_rx = float(rx_raw) if rx_raw is not None else -8.5
    baseline_util = float(util_raw) if util_raw is not None else 28.0

    return DemoTarget(
        incident_id=resolved_incident_id,
        site=str(primary.get("site") or upstream.get("site") or preferred_site),
        primary_device=str(primary["id"]),
        upstream_device=str(upstream["id"]),
        link_id=str(link["linkId"]),
        primary_port=primary_port,
        upstream_port=upstream_port,
        baseline_rx_power_dbm=baseline_rx,
        baseline_utilization_percent=baseline_util,
    )


def build_stage1_messages(target: DemoTarget, occurred_at: datetime) -> list[dict[str, Any]]:
    """Stage 1: Precursor optical fiber attenuation & link/node degradation."""
    return [
        envelope(
            "link.status",
            {
                "linkId": target.link_id,
                "operStatus": "DEGRADED",
                "rxPowerDbm": -22.4,
                "utilizationPercent": 18.0,
            },
            occurred_at,
        ),
        envelope(
            "node.status",
            {
                "id": target.primary_device,
                "status": "DEGRADED",
            },
            occurred_at,
        ),
    ]


def build_stage2_messages(target: DemoTarget, occurred_at: datetime) -> list[dict[str, Any]]:
    """Stage 2: Sudden fiber cut (LOS), node CRITICAL, normal control-plane snapshot, and incident."""
    ts_iso = _iso(occurred_at)
    return [
        envelope(
            "link.status",
            {
                "linkId": target.link_id,
                "operStatus": "DOWN",
                "rxPowerDbm": -34.5,
                "utilizationPercent": 0.0,
            },
            occurred_at,
        ),
        envelope(
            "node.status",
            {
                "id": target.primary_device,
                "status": "CRITICAL",
            },
            occurred_at,
        ),
        envelope(
            "telemetry.snapshot",
            {
                "deviceId": target.primary_device,
                "collectedAt": ts_iso,
                "operStatus": "DEGRADED",
                "cpuPercent": 31.5,
                "memoryPercent": 42.0,
                "temperatureCelsius": 45.2,
                "loadPercentage": 12.0,
            },
            occurred_at,
        ),
        envelope(
            "incident.reported",
            {
                "id": target.incident_id,
                "title": f"Mất tín hiệu quang trên liên kết {target.link_id} ({target.site})",
                "description": (
                    f"Công suất thu quang RX suy hao xuống -34.5 dBm trên cổng {target.primary_port} "
                    f"của thiết bị {target.primary_device} nối tới {target.upstream_device}."
                ),
                "severity": "CRITICAL",
                "status": "OPEN",
                "primaryDeviceId": target.primary_device,
                "openedAt": ts_iso,
                "alarms": [
                    {
                        "deviceId": target.primary_device,
                        "severity": "CRITICAL",
                        "alarmType": "FAULT_CODE",
                        "faultCode": "OPTICS_RX_POWER_LOW",
                        "message": (
                            f"Mất tín hiệu quang (RX -34.5 dBm) trên cổng {target.primary_port} "
                            f"liên kết {target.link_id}"
                        ),
                        "timestamp": ts_iso,
                        "isCurrentIncident": True,
                    }
                ],
            },
            occurred_at,
        ),
    ]


def build_stage3_messages(target: DemoTarget, occurred_at: datetime) -> list[dict[str, Any]]:
    """Stage 3: Downstream BGP session flap on the CORE peer correlated to the open incident."""
    ts_iso = _iso(occurred_at)
    return [
        envelope(
            "alarm",
            {
                "incidentId": target.incident_id,
                "deviceId": target.upstream_device,
                "severity": "ERROR",
                "alarmType": "FAULT_CODE",
                "faultCode": "BGP_FLAP",
                "message": (
                    f"Phiên BGP tới {target.primary_device} bị ngắt (Hold Timer Expired) "
                    f"sau khi mất liên kết {target.link_id}"
                ),
                "timestamp": ts_iso,
                "isCurrentIncident": True,
            },
            occurred_at,
        )
    ]


def build_reset_messages(
    *,
    incident_ids: list[str],
    links: list[dict[str, Any]],
    device_ids: list[str],
    occurred_at: datetime,
) -> list[dict[str, Any]]:
    """Build recovery messages resolving active demo incidents and restoring healthy state."""
    ts_iso = _iso(occurred_at)
    messages: list[dict[str, Any]] = []

    for inc_id in incident_ids:
        messages.append(
            envelope("incident.status", {"id": inc_id, "status": "RESOLVED"}, occurred_at)
        )

    for link in links:
        messages.append(
            envelope(
                "link.status",
                {
                    "linkId": link["linkId"],
                    "operStatus": "UP",
                    "rxPowerDbm": float(link.get("rxPowerDbm", -8.5)),
                    "utilizationPercent": float(link.get("utilizationPercent", 28.0)),
                },
                occurred_at,
            )
        )

    for dev_id in device_ids:
        messages.append(
            envelope("node.status", {"id": dev_id, "status": "ACTIVE"}, occurred_at)
        )
        messages.append(
            envelope(
                "telemetry.snapshot",
                {
                    "deviceId": dev_id,
                    "collectedAt": ts_iso,
                    "operStatus": "UP",
                    "cpuPercent": 26.0,
                    "memoryPercent": 41.0,
                    "temperatureCelsius": 44.0,
                    "loadPercentage": 28.0,
                },
                occurred_at,
            )
        )

    return messages


def _discover_graph_for_site(api: NocApiClient, preferred_site: str) -> dict[str, Any]:
    try:
        graph = api.get_json("/api/topology", {"site": preferred_site, "kHop": 2})
        if graph and graph.get("nodes") and graph.get("links"):
            return graph
    except RuntimeError:
        pass

    nodes_page = api.get_json("/api/topology/nodes", {"page": 0, "size": 20}) or {}
    for node in nodes_page.get("content") or []:
        site = (node.get("site") or "").strip()
        if site:
            graph = api.get_json("/api/topology", {"site": site, "kHop": 2})
            if graph and graph.get("nodes") and graph.get("links"):
                return graph

    nodes = nodes_page.get("content") or []
    if not nodes:
        raise RuntimeError("No devices found in backend topology. Run option [1] Reseed Database first.")
    return api.get_json("/api/topology", {"focusNodeIds": nodes[0]["id"], "kHop": 2})


def ensure_mq_source(api: NocApiClient, settings: DemoSettings) -> tuple[dict[str, Any], bool]:
    """Ensure an active RabbitMQ external source subscribed to noc.sources exists."""
    sources = api.get_json("/api/sources", {"type": "MQ"}) or []
    for source in sources:
        if source.get("status") == "ERROR":
            continue
        topic = (source.get("topic") or "").strip()
        if topic in ("", "#", "demo.#", settings.rmq_routing_key):
            return source, False

    base_name = "Demo Event Bus (RabbitMQ)"
    for suffix in ("", f" {int(time.time())}"):
        try:
            created = api.post_json(
                "/api/sources",
                {
                    "name": f"{base_name}{suffix}",
                    "type": "MQ",
                    "brokerAddress": f"{settings.rmq_host}:{settings.rmq_port}",
                    "topic": "#",
                    "consumerGroup": "noc-demo-consumer",
                    "authType": "NONE",
                },
            )
            return created, True
        except RuntimeError as exc:
            if "HTTP 409" not in str(exc):
                raise
    raise RuntimeError("Could not register RabbitMQ ExternalSource for demo.")


def publish_messages(settings: DemoSettings, messages: list[dict[str, Any]]) -> int:
    """Publish IngestMessage JSON payloads to the RabbitMQ topic exchange."""
    if not messages:
        return 0
    credentials = pika.PlainCredentials(settings.rmq_user, settings.rmq_password)
    params = pika.ConnectionParameters(
        host=settings.rmq_host,
        port=settings.rmq_port,
        credentials=credentials,
        blocked_connection_timeout=5.0,
    )
    connection = pika.BlockingConnection(params)
    try:
        channel = connection.channel()
        channel.exchange_declare(
            exchange=settings.rmq_exchange,
            exchange_type="topic",
            durable=True,
        )
        props = pika.BasicProperties(
            content_type="application/json",
            delivery_mode=pika.DeliveryMode.Persistent,
        )
        for msg in messages:
            channel.basic_publish(
                exchange=settings.rmq_exchange,
                routing_key=settings.rmq_routing_key,
                body=json.dumps(msg, ensure_ascii=False).encode("utf-8"),
                properties=props,
            )
    finally:
        if connection.is_open:
            connection.close()
    return len(messages)


def _save_demo_state(state_path: Path, target: DemoTarget) -> None:
    state_path.write_text(json.dumps(asdict(target), indent=2), encoding="utf-8")


def _load_demo_state(state_path: Path) -> DemoTarget | None:
    if not state_path.exists():
        return None
    try:
        raw = json.loads(state_path.read_text(encoding="utf-8"))
        return DemoTarget(**raw)
    except Exception:
        return None


def run_live_demo(
    *,
    settings: DemoSettings | None = None,
    preferred_site: str = "POP-HN-01",
    step_delay: float = 3.0,
    state_path: Path = DEFAULT_DEMO_STATE_PATH,
    log_cb: Callable[[str], None] | None = None,
) -> DemoRunResult:
    """Execute a staged realistic fiber-cut incident cascade via RabbitMQ."""
    started = time.perf_counter()
    cfg = settings or DemoSettings.from_env()

    def log(msg: str) -> None:
        if log_cb:
            log_cb(msg)

    api = NocApiClient(cfg.server_url)
    log(f"Authenticating to NOC server ({cfg.server_url}) as {cfg.auth_email}...")
    api.login(cfg.auth_email, cfg.auth_password)

    source, created_newly = ensure_mq_source(api, cfg)
    log(f"Using MQ source '{source.get('name')}' ({source.get('id')}, topic='{source.get('topic') or '#'}').")
    if created_newly:
        log("Waiting 1.5s for RabbitMQ listener binding...")
        time.sleep(1.5)

    graph = _discover_graph_for_site(api, preferred_site)
    target = select_demo_target(graph, preferred_site=preferred_site)
    _save_demo_state(state_path, target)

    log(
        f"Target locked: site={target.site} | link={target.link_id} "
        f"({target.upstream_device}:{target.upstream_port} -> {target.primary_device}:{target.primary_port})"
    )

    published = 0

    log(f"[Stage 1/3] Precursor optical attenuation on {target.link_id} (RX -22.4 dBm, {target.primary_device} -> DEGRADED)...")
    published += publish_messages(cfg, build_stage1_messages(target, datetime.now(timezone.utc)))

    if step_delay > 0:
        time.sleep(step_delay)

    log(
        f"[Stage 2/3] Sudden fiber cut on {target.link_id} (DOWN, RX -34.5 dBm) & "
        f"reporting {target.incident_id} (OPTICS_RX_POWER_LOW)..."
    )
    published += publish_messages(cfg, build_stage2_messages(target, datetime.now(timezone.utc)))

    if step_delay > 0:
        time.sleep(step_delay)

    log(f"[Stage 3/3] Secondary BGP peer flap on {target.upstream_device} (BGP_FLAP -> {target.incident_id})...")
    published += publish_messages(cfg, build_stage3_messages(target, datetime.now(timezone.utc)))

    elapsed = time.perf_counter() - started
    log(f"Live incident demo cascade completed in {elapsed:.2f}s ({published} MQ messages published).")
    return DemoRunResult(
        incident_id=target.incident_id,
        site=target.site,
        primary_device=target.primary_device,
        upstream_device=target.upstream_device,
        link_id=target.link_id,
        messages_published=published,
        elapsed_seconds=elapsed,
    )


def run_demo_reset(
    *,
    settings: DemoSettings | None = None,
    state_path: Path = DEFAULT_DEMO_STATE_PATH,
    log_cb: Callable[[str], None] | None = None,
) -> DemoResetResult:
    """Resolve active demo incidents and restore degraded/critical nodes & links back to healthy."""
    cfg = settings or DemoSettings.from_env()

    def log(msg: str) -> None:
        if log_cb:
            log_cb(msg)

    api = NocApiClient(cfg.server_url)
    log(f"Authenticating to NOC server ({cfg.server_url}) as {cfg.auth_email}...")
    api.login(cfg.auth_email, cfg.auth_password)

    source, created_newly = ensure_mq_source(api, cfg)
    if created_newly:
        log(f"Registered MQ source {source.get('id')}; waiting 1.5s...")
        time.sleep(1.5)

    saved_target = _load_demo_state(state_path)

    incident_ids: list[str] = []
    incidents = api.get_json("/api/incidents") or []
    for inc in incidents:
        inc_id = inc.get("id")
        if inc_id and str(inc_id).startswith("INC-DEMO-") and inc.get("status") != "RESOLVED":
            incident_ids.append(inc_id)
    if saved_target and saved_target.incident_id not in incident_ids:
        match = next((i for i in incidents if i.get("id") == saved_target.incident_id), None)
        if match and match.get("status") != "RESOLVED":
            incident_ids.append(saved_target.incident_id)

    device_ids: list[str] = []
    if saved_target:
        device_ids.append(saved_target.primary_device)
    for status_filter in ("CRITICAL", "DEGRADED", "OFFLINE"):
        page = api.get_json("/api/topology/devices", {"status": status_filter, "page": 0, "size": 200}) or {}
        for dev in page.get("content") or []:
            dev_id = dev.get("id")
            if dev_id and dev_id not in device_ids:
                device_ids.append(dev_id)

    links_to_restore: list[dict[str, Any]] = []
    seen_links: set[str] = set()
    if saved_target:
        seen_links.add(saved_target.link_id)
        links_to_restore.append(
            {
                "linkId": saved_target.link_id,
                "rxPowerDbm": saved_target.baseline_rx_power_dbm,
                "utilizationPercent": saved_target.baseline_utilization_percent,
            }
        )

    all_links = api.get_json("/api/topology/links") or []
    for link in all_links:
        link_id = link.get("linkId")
        if not link_id or link_id in seen_links:
            continue
        oper = str(link.get("operStatus") or "").upper()
        rx = link.get("rxPowerDbm")
        if oper in ("DOWN", "DEGRADED") or (rx is not None and float(rx) < -20.0):
            seen_links.add(link_id)
            links_to_restore.append(
                {
                    "linkId": link_id,
                    "rxPowerDbm": -8.5,
                    "utilizationPercent": 28.0,
                }
            )

    messages = build_reset_messages(
        incident_ids=incident_ids,
        links=links_to_restore,
        device_ids=device_ids,
        occurred_at=datetime.now(timezone.utc),
    )

    published = publish_messages(cfg, messages)
    if state_path.exists():
        state_path.unlink()

    restored_link_ids = [item["linkId"] for item in links_to_restore]
    log(
        f"Published {published} recovery messages: "
        f"{len(incident_ids)} incident(s) RESOLVED, "
        f"{len(restored_link_ids)} link(s) UP, "
        f"{len(device_ids)} device(s) ACTIVE."
    )
    return DemoResetResult(
        resolved_incidents=incident_ids,
        restored_devices=device_ids,
        restored_links=restored_link_ids,
        messages_published=published,
    )
