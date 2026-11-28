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
    steps = profile.snapshots_per_device
    fault_window_steps = min(steps, max(2, 60 // max(1, profile.snapshot_interval_minutes)))
    batch: list[tuple] = []

    for dev_idx, dev in enumerate(devices):
        cpu_base, mem_base, temp_base, load_base, r_learned, r_used, uptime_base = _device_baselines(dev, rng)
        phase = (dev_idx % 12) * 0.25

        for step in range(steps):
            ts = end_ts - interval * (steps - 1 - step)
            is_latest = step == steps - 1
            fault_start_step = steps - fault_window_steps
            is_recent_fault_window = step >= fault_start_step  # Last ~60 min
            wave = _diurnal_factor(ts, phase)

            cpu = cpu_base + 14.0 * wave + rng.gauss(0.0, 2.2)
            mem = mem_base + 5.0 * wave + rng.gauss(0.0, 1.0)
            temp = temp_base + 4.5 * wave + rng.gauss(0.0, 0.7)
            load = load_base + 22.0 * wave + rng.gauss(0.0, 2.5)
            oper_status = "UP"

            if dev.fault_kind and is_recent_fault_window:
                progress = (step - fault_start_step) / max(1, fault_window_steps - 1)
                if dev.fault_kind == "OPTICS":
                    temp += 8.0 + 6.0 * progress
                    cpu += 18.0 * progress
                    oper_status = "DEGRADED"
                elif dev.fault_kind == "CONGESTION":
                    load = max(load, 86.0 + 8.5 * progress)
                    cpu += 12.0 * progress
                elif dev.fault_kind == "CPU":
                    cpu = max(cpu, 76.0 + 16.0 * progress)
                    temp += 5.0 * progress
                    oper_status = "DEGRADED"
                elif dev.fault_kind == "OFFLINE":
                    oper_status = "DOWN"
                    load = 0.0
                    cpu = 0.0

            # Preserve exact latest demo values for anchor incident devices
            if is_latest and dev.id == "SW-HN-02":
                oper_status = "DEGRADED"
                uptime_sec = 3636000
                load, r_learned, r_used, cpu, mem, temp = 34.0, 1284, 976, 78.5, 62.1, 52.0
            elif is_latest and dev.id == "CORE-DN-01":
                oper_status = "UP"
                uptime_sec = 7800000
                load, r_learned, r_used, cpu, mem, temp = 94.2, 4510, 4120, 45.0, 58.3, 44.0
            else:
                uptime_sec = 0 if oper_status == "DOWN" else uptime_base + step * profile.snapshot_interval_minutes * 60

            batch.append(
                (
                    dev.id,
                    ts.isoformat(),
                    oper_status,
                    uptime_sec,
                    round(min(max(load, 0.0), 100.0), 1),
                    r_learned,
                    r_used,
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
