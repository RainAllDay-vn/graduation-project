"""Configuration and Tier B dataset sizing profiles for the NOC helper TUI."""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlparse

from dotenv import load_dotenv

REPO_ROOT = Path(__file__).resolve().parents[1]
GML_DIR = REPO_ROOT / "docs" / "data" / "gml"
DEFAULT_GML_PATH = GML_DIR / "Cogentco.gml"


def _load_env_files() -> None:
    for candidate in (REPO_ROOT / ".env", REPO_ROOT / "server" / ".env"):
        if candidate.exists():
            load_dotenv(candidate, override=False)


_load_env_files()


@dataclass(frozen=True)
class TierProfile:
    """Dataset volume specification for a seeding profile."""

    name: str
    sites_per_region: int
    peer_count: int
    igw_count: int
    core_count: int
    agg_count: int
    exch_count: int
    access_count: int
    services_count: int
    snapshots_per_device: int
    snapshot_interval_minutes: int

    @property
    def total_devices(self) -> int:
        return (
            self.peer_count
            + self.igw_count
            + self.core_count
            + self.agg_count
            + self.exch_count
            + self.access_count
        )


TIER_B_PROFILE = TierProfile(
    name="tier-b",
    sites_per_region=1,
    peer_count=8,
    igw_count=12,
    core_count=24,
    agg_count=120,
    exch_count=240,
    access_count=496,  # Total: 900 NetworkDevice nodes
    services_count=120,
    snapshots_per_device=1440,  # 24h @ 1m -> 1,296,000 snapshots (also serves /telemetry/timeseries)
    snapshot_interval_minutes=1,
)


@dataclass(frozen=True)
class DbSettings:
    """Connection settings for PostgreSQL and Neo4j."""

    pg_host: str
    pg_port: int
    pg_dbname: str
    pg_user: str
    pg_password: str
    neo4j_uri: str
    neo4j_user: str
    neo4j_password: str

    @property
    def pg_dsn(self) -> str:
        return (
            f"host={self.pg_host} port={self.pg_port} dbname={self.pg_dbname} "
            f"user={self.pg_user} password={self.pg_password}"
        )

    @classmethod
    def from_env(cls) -> "DbSettings":
        jdbc_url = os.environ.get("POSTGRES_URL", "").strip()
        pg_host = os.environ.get("POSTGRES_HOST", "localhost")
        pg_port = int(os.environ.get("POSTGRES_PORT", "5432"))
        pg_dbname = os.environ.get("POSTGRES_DB", "noc_db")

        if jdbc_url.startswith("jdbc:postgresql://"):
            parsed = urlparse(jdbc_url.removeprefix("jdbc:"))
            if parsed.hostname:
                pg_host = parsed.hostname
            if parsed.port:
                pg_port = parsed.port
            if parsed.path and parsed.path.strip("/"):
                pg_dbname = parsed.path.strip("/")

        return cls(
            pg_host=pg_host,
            pg_port=pg_port,
            pg_dbname=pg_dbname,
            pg_user=os.environ.get("POSTGRES_USER", "postgres"),
            pg_password=os.environ.get("POSTGRES_PASSWORD", "postgres"),
            neo4j_uri=os.environ.get("NEO4J_URI", "bolt://localhost:7687"),
            neo4j_user=os.environ.get("NEO4J_USERNAME", "neo4j"),
            neo4j_password=os.environ.get("NEO4J_PASSWORD", "password123"),
        )


@dataclass(frozen=True)
class DemoSettings:
    """Connection settings for triggering the live incident demo via backend API + RabbitMQ."""

    server_url: str
    auth_email: str
    auth_password: str
    rmq_host: str
    rmq_port: int
    rmq_user: str
    rmq_password: str
    rmq_exchange: str = "noc.sources"
    rmq_routing_key: str = "demo.incident"

    @classmethod
    def from_env(cls, server_url_override: str | None = None) -> "DemoSettings":
        base_url = (server_url_override or os.environ.get("NOC_SERVER_URL", "http://localhost:8080")).strip()
        return cls(
            server_url=base_url.rstrip("/"),
            auth_email=os.environ.get("NOC_DEMO_EMAIL", "engineer@noc.local").strip(),
            auth_password=os.environ.get("NOC_DEMO_PASSWORD", "password123"),
            rmq_host=os.environ.get("RABBITMQ_HOST", "localhost").strip(),
            rmq_port=int(os.environ.get("RABBITMQ_PORT", "5672")),
            rmq_user=os.environ.get("RABBITMQ_USERNAME", "guest").strip(),
            rmq_password=os.environ.get("RABBITMQ_PASSWORD", "guest"),
        )
