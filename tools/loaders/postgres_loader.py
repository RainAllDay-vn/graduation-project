"""PostgreSQL clear and high-throughput COPY loader."""

from __future__ import annotations

from typing import Callable, Iterable

import psycopg

from generators.telemetry_gen import SNAPSHOT_COLUMNS

DOMAIN_TABLES: tuple[str, ...] = ("device_telemetry_snapshots",)

REQUIRED_TABLES: tuple[str, ...] = ("device_telemetry_snapshots",)


def clear_domain_tables(conn: psycopg.Connection) -> list[str]:
    """Truncate `device_telemetry_snapshots` while preserving users, docs, sources, and handpicked incidents."""
    with conn.cursor() as cur:
        cur.execute("SELECT tablename FROM pg_tables WHERE schemaname = 'public'")
        existing = {row[0] for row in cur.fetchall()}

        missing = [t for t in REQUIRED_TABLES if t not in existing]
        if missing:
            raise RuntimeError(
                f"Missing PostgreSQL schema tables ({', '.join(missing)}). "
                "Start the Spring Boot server once so JPA creates the tables, then retry."
            )

        to_truncate = [t for t in DOMAIN_TABLES if t in existing]
        if to_truncate:
            cur.execute(f"TRUNCATE TABLE {', '.join(to_truncate)} RESTART IDENTITY CASCADE")
    conn.commit()
    return to_truncate


def copy_snapshots(
    conn: psycopg.Connection,
    batches: Iterable[list[tuple]],
    total_expected: int,
    progress_cb: Callable[[str, int, int], None] | None = None,
) -> int:
    """Bulk-load `device_telemetry_snapshots` via COPY FROM STDIN."""
    cols = ", ".join(SNAPSHOT_COLUMNS)
    inserted = 0
    with conn.cursor() as cur:
        with cur.copy(f"COPY device_telemetry_snapshots ({cols}) FROM STDIN") as copy:
            for batch in batches:
                for row in batch:
                    copy.write_row(row)
                inserted += len(batch)
                if progress_cb:
                    progress_cb("pg_snapshots", inserted, total_expected)
    conn.commit()
    return inserted
