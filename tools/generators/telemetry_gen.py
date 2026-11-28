"""Diurnal and fault-correlated device telemetry snapshot generator."""

from __future__ import annotations

import math
import random
from datetime import datetime, timedelta, timezone
from typing import Iterator

from config import TierProfile
from generators.topology_gen import DeviceSpec

SNAPSHOT_COLUMNS: tuple[str, ...] = (
    "device_id",
    "collected_at",
    "oper_status",
    "uptime_seconds",
    "load_percentage",
    "routes_learned",
    "routes_used",
    "cpu_percent",
    "memory_percent",
    "temperature_celsius",
)


def _diurnal_factor(ts: datetime, phase_hours: float) -> float:
    """Smooth 24h traffic wave peaking around 20:00 local (13:00 UTC)."""
    hour_utc = ts.hour + ts.minute / 60.0 + ts.second / 3600.0
    return 0.5 * (1.0 + math.sin(2.0 * math.pi * (hour_utc - 7.0 + phase_hours) / 24.0))


def _device_baselines(dev: DeviceSpec, rng: random.Random) -> tuple[float, float, float, float, int, int, int]:
    if dev.layer in ("PEER", "IGW", "CORE"):
        cpu_base = rng.uniform(28.0, 48.0)
        mem_base = rng.uniform(45.0, 68.0)
        load_base = rng.uniform(35.0, 62.0)
        routes_learned = rng.randint(2500, 8500)
    elif dev.layer == "AGGREGATION":
        cpu_base = rng.uniform(22.0, 42.0)
        mem_base = rng.uniform(40.0, 62.0)
        load_base = rng.uniform(28.0, 55.0)
        routes_learned = rng.randint(800, 2400)
    else:
        cpu_base = rng.uniform(15.0, 35.0)
        mem_base = rng.uniform(30.0, 55.0)
        load_base = rng.uniform(18.0, 45.0)
        routes_learned = rng.randint(64, 600)
    temp_base = rng.uniform(37.0, 46.0)
    uptime_base = rng.randint(86400 * 7, 86400 * 180)
    routes_used = int(routes_learned * rng.uniform(0.76, 0.94))
    return cpu_base, mem_base, temp_base, load_base, routes_learned, routes_used, uptime_base


_ANCHOR_TELEMETRY_TARGETS: dict[str, tuple[str, int, float, int, int, float, float, float]] = {
    # dev_id: (oper_status, latest_uptime_sec, load, routes_learned, routes_used, cpu, mem, temp)
    "SW-HN-02": ("DEGRADED", 3636000, 34.0, 1284, 976, 78.5, 62.1, 52.0),
    "CORE-DN-01": ("DEGRADED", 7800000, 94.2, 4510, 4120, 45.0, 58.3, 44.0),
}


def iter_snapshot_batches(
    devices: list[DeviceSpec],
    profile: TierProfile,
    now: datetime | None = None,
    seed: int = 42,
    batch_size: int = 25000,
) -> Iterator[list[tuple]]:
    """Yield batches of tuples for `device_telemetry_snapshots` COPY."""
    rng = random.Random(seed + 101)
    end_ts = (now or datetime.now(timezone.utc)).replace(microsecond=0)
    interval = timedelta(minutes=profile.snapshot_interval_minutes)
    interval_sec = profile.snapshot_interval_minutes * 60
    steps = profile.snapshots_per_device
    fault_window_steps = min(steps, max(2, 60 // max(1, profile.snapshot_interval_minutes)))
    batch: list[tuple] = []

    for dev_idx, dev in enumerate(devices):
        cpu_base, mem_base, temp_base, load_base, r_learned, r_used, uptime_base = _device_baselines(dev, rng)
        anchor_target = _ANCHOR_TELEMETRY_TARGETS.get(dev.id)
        if anchor_target is not None:
            _, target_uptime, _, target_rl, target_ru, _, _, _ = anchor_target
            r_learned = target_rl
            r_used = target_ru
            uptime_base = max(0, target_uptime - (steps - 1) * interval_sec)
        phase = (dev_idx % 12) * 0.25

        for step in range(steps):
            ts = end_ts - interval * (steps - 1 - step)
            fault_start_step = steps - fault_window_steps
            is_recent_fault_window = step >= fault_start_step  # Last ~60 min
            wave = _diurnal_factor(ts, phase)

            cpu = cpu_base + 14.0 * wave + rng.gauss(0.0, 2.2)
            mem = mem_base + 5.0 * wave + rng.gauss(0.0, 1.0)
            temp = temp_base + 4.5 * wave + rng.gauss(0.0, 0.7)
            load = load_base + 22.0 * wave + rng.gauss(0.0, 2.5)
            oper_status = "UP"
            step_r_learned = r_learned
            step_r_used = r_used
            uptime_sec = uptime_base + step * interval_sec

            if dev.fault_kind and is_recent_fault_window:
                progress = (step - fault_start_step) / max(1, fault_window_steps - 1)
                is_critical = dev.status == "CRITICAL"

                if anchor_target is not None:
                    t_status, _, t_load, _, _, t_cpu, t_mem, t_temp = anchor_target
                    cpu = cpu * (1.0 - progress) + t_cpu * progress
                    mem = mem * (1.0 - progress) + t_mem * progress
                    temp = temp * (1.0 - progress) + t_temp * progress
                    load = load * (1.0 - progress) + t_load * progress
                    oper_status = t_status if progress > 0.1 else "UP"
                elif dev.fault_kind == "OPTICS":
                    temp += (14.0 + 8.0 * progress) if is_critical else (7.0 + 5.0 * progress)
                    cpu = max(cpu, 84.0 + 11.0 * progress) if is_critical else cpu + 16.0 * progress
                    load = max(load, 75.0 + 10.0 * progress) if is_critical else load
                    oper_status = "DEGRADED"
                elif dev.fault_kind == "CONGESTION":
                    load = max(load, (94.0 + 5.0 * progress) if is_critical else (84.0 + 10.0 * progress))
                    cpu = max(cpu, (82.0 + 10.0 * progress) if is_critical else (cpu + 12.0 * progress))
                    oper_status = "DEGRADED"
                elif dev.fault_kind == "CPU":
                    cpu = max(cpu, (90.0 + 8.0 * progress) if is_critical else (74.0 + 12.0 * progress))
                    temp += (10.0 + 7.0 * progress) if is_critical else (4.5 + 3.5 * progress)
                    oper_status = "DEGRADED"
                elif dev.fault_kind == "OFFLINE":
                    oper_status = "DOWN"
                    uptime_sec = 0
                    load = 0.0
                    cpu = 0.0
                    mem = 0.0
                    temp = 20.0
                    step_r_learned = 0
                    step_r_used = 0

            batch.append(
                (
                    dev.id,
                    ts.isoformat(),
                    oper_status,
                    uptime_sec,
                    round(min(max(load, 0.0), 100.0), 1),
                    step_r_learned,
                    step_r_used,
                    round(min(max(cpu, 0.0), 100.0), 1),
                    round(min(max(mem, 0.0), 100.0), 1),
                    round(min(max(temp, 20.0), 95.0), 1),
                )
            )
            if len(batch) >= batch_size:
                yield batch
                batch = []

    if batch:
        yield batch
