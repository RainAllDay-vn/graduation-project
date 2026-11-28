"""Reseed workflow: clears Neo4j + Postgres snapshots and populates Tier B topology & telemetry."""

from __future__ import annotations

import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Literal

import psycopg
from neo4j import GraphDatabase

from config import TIER_B_PROFILE, DbSettings, TierProfile
from generators.telemetry_gen import iter_snapshot_batches
from generators.topology_gen import generate_topology
from loaders.neo4j_loader import clear_topology, load_topology
from loaders.postgres_loader import clear_domain_tables, copy_snapshots


@dataclass(frozen=True)
class ReseedResult:
    elapsed_seconds: float
    cleared_neo4j: dict[str, int]
    cleared_pg_tables: list[str]
    neo4j_counts: dict[str, int]
    snapshots: int


def run_reseed(
    *,
    settings: DbSettings | None = None,
    profile: TierProfile = TIER_B_PROFILE,
    seed: int = 42,
    backbone: Literal["synthetic", "gml"] = "synthetic",
    gml_path: Path | None = None,
    log_cb: Callable[[str], None] | None = None,
    progress_cb: Callable[[str, int, int], None] | None = None,
) -> ReseedResult:
    """Clear existing topology/snapshots and reseed Neo4j + PostgreSQL."""
    started = time.perf_counter()
    cfg = settings or DbSettings.from_env()

    def log(msg: str) -> None:
        if log_cb:
            log_cb(msg)

    log(f"Connecting to Neo4j ({cfg.neo4j_uri}) and PostgreSQL ({cfg.pg_host}:{cfg.pg_port}/{cfg.pg_dbname})...")
    driver = GraphDatabase.driver(cfg.neo4j_uri, auth=(cfg.neo4j_user, cfg.neo4j_password))
    try:
        driver.verify_connectivity()
        with psycopg.connect(cfg.pg_dsn) as pg_conn:
            # 1. Clear existing topology & telemetry snapshots
            log("Clearing PostgreSQL device_telemetry_snapshots...")
            cleared_pg = clear_domain_tables(pg_conn)
            log(f"Truncated {len(cleared_pg)} PostgreSQL table(s).")

            log("Clearing Neo4j :NetworkDevice and :NetworkService graphs...")
            cleared_neo4j = clear_topology(driver)
            log(
                f"Deleted {cleared_neo4j['devices']} Neo4j devices and "
                f"{cleared_neo4j['services']} services."
            )

            # 2. Generate and load Neo4j topology & L3 services
            log(f"Generating {profile.name} topology (backbone={backbone}, seed={seed})...")
            topology = generate_topology(profile, seed=seed, backbone=backbone, gml_path=gml_path)
            log(
                f"Generated {len(topology.devices)} devices, {len(topology.links)} links, "
                f"{len(topology.services)} services."
            )

            neo4j_counts = load_topology(driver, topology, progress_cb=progress_cb)
            log(
                f"Loaded Neo4j: {neo4j_counts['devices']} devices, {neo4j_counts['links']} links, "
                f"{neo4j_counts['services']} services, {neo4j_counts['dependencies']} DEPENDS_ON edges."
            )

            # 3. Bulk-load PostgreSQL telemetry snapshots
            expected_snapshots = len(topology.devices) * profile.snapshots_per_device
            log(f"Streaming ~{expected_snapshots:,} telemetry snapshots via COPY...")
            snapshots_inserted = copy_snapshots(
                pg_conn,
                iter_snapshot_batches(topology.devices, profile, seed=seed),
                total_expected=expected_snapshots,
                progress_cb=progress_cb,
            )
            log(f"Inserted {snapshots_inserted:,} telemetry snapshots.")
    finally:
        driver.close()

    elapsed = time.perf_counter() - started
    log(f"Reseed completed in {elapsed:.2f}s.")
    return ReseedResult(
        elapsed_seconds=elapsed,
        cleared_neo4j=cleared_neo4j,
        cleared_pg_tables=cleared_pg,
        neo4j_counts=neo4j_counts,
        snapshots=snapshots_inserted,
    )
