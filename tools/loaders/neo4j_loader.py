"""Neo4j schema, clear, and batched UNWIND loader for topology and L3 services."""

from __future__ import annotations

from typing import Callable

from neo4j import Driver

from generators.topology_gen import GeneratedTopology

SCHEMA_STATEMENTS: tuple[str, ...] = (
    "CREATE CONSTRAINT network_device_id_unique IF NOT EXISTS FOR (d:NetworkDevice) REQUIRE d.id IS UNIQUE",
    "CREATE CONSTRAINT network_service_id_unique IF NOT EXISTS FOR (s:NetworkService) REQUIRE s.id IS UNIQUE",
    "CREATE INDEX connected_to_link_id_idx IF NOT EXISTS FOR ()-[r:CONNECTED_TO]-() ON (r.link_id)",
    "CALL db.createRelationshipType('DEPENDS_ON')",
)


def ensure_schema(driver: Driver) -> None:
    """Ensure Neo4j constraints, indexes, and relationship type tokens exist."""
    with driver.session() as session:
        for cypher in SCHEMA_STATEMENTS:
            session.run(cypher).consume()


def clear_topology(driver: Driver, batch_size: int = 2000) -> dict[str, int]:
    """Delete all NetworkService and NetworkDevice nodes and relationships in batches."""
    deleted_services = 0
    deleted_devices = 0
    with driver.session() as session:
        while True:
            rec = session.run(
                "MATCH (s:NetworkService) WITH s LIMIT $limit DETACH DELETE s RETURN count(*) AS cnt",
                limit=batch_size,
            ).single()
            cnt = rec["cnt"] if rec else 0
            deleted_services += cnt
            if cnt < batch_size:
                break

        while True:
            rec = session.run(
                "MATCH (d:NetworkDevice) WITH d LIMIT $limit DETACH DELETE d RETURN count(*) AS cnt",
                limit=batch_size,
            ).single()
            cnt = rec["cnt"] if rec else 0
            deleted_devices += cnt
            if cnt < batch_size:
                break

    return {"services": deleted_services, "devices": deleted_devices}


def _chunks(items: list, size: int):
    for i in range(0, len(items), size):
        yield items[i : i + size]


def load_topology(
    driver: Driver,
    topology: GeneratedTopology,
    batch_size: int = 1000,
    progress_cb: Callable[[str, int, int], None] | None = None,
) -> dict[str, int]:
    """Load devices, links, services, and DEPENDS_ON edges using batched UNWIND."""
    ensure_schema(driver)

    device_rows = [
        {
            "id": d.id,
            "name": d.name,
            "layer": d.layer,
            "region": d.region,
            "site": d.site,
            "ip_address": d.ip_address,
            "model": d.model,
            "status": d.status,
            "access_device_count": d.access_device_count,
            "access_error_count": d.access_error_count,
        }
        for d in topology.devices
    ]
    link_rows = [
        {
            "link_id": l.link_id,
            "source_id": l.source_id,
            "target_id": l.target_id,
            "source_port": l.source_port,
            "target_port": l.target_port,
            "link_type": l.link_type,
            "capacity_gbps": l.capacity_gbps,
            "oper_status": l.oper_status,
            "rx_power_dbm": l.rx_power_dbm,
            "tx_power_dbm": l.tx_power_dbm,
            "utilization_percent": l.utilization_percent,
            "is_backup": l.is_backup,
        }
        for l in topology.links
    ]
    service_rows = [
        {
            "id": s.id,
            "name": s.name,
            "description": s.description,
            "service_type": s.service_type,
            "region": s.region,
            "status": s.status,
            "subscriber_count": s.subscriber_count,
        }
        for s in topology.services
    ]
    dep_rows = [
        {"service_id": s.id, "device_id": dev_id}
        for s in topology.services
        for dev_id in s.dependent_device_ids
    ]

    with driver.session() as session:
        done = 0
        for batch in _chunks(device_rows, batch_size):
            session.run(
                """
                UNWIND $rows AS row
                MERGE (d:NetworkDevice {id: row.id})
                SET d.version = 0,
                    d.name = row.name,
                    d.layer = row.layer,
                    d.region = row.region,
                    d.site = row.site,
                    d.ip_address = row.ip_address,
                    d.model = row.model,
                    d.status = row.status,
                    d.access_device_count = row.access_device_count,
                    d.access_error_count = row.access_error_count
                """,
                rows=batch,
            ).consume()
            done += len(batch)
            if progress_cb:
                progress_cb("neo4j_devices", done, len(device_rows))

        done = 0
        for batch in _chunks(link_rows, batch_size):
            session.run(
                """
                UNWIND $rows AS row
                MATCH (s:NetworkDevice {id: row.source_id})
                MATCH (t:NetworkDevice {id: row.target_id})
                MERGE (s)-[r:CONNECTED_TO {link_id: row.link_id}]->(t)
                SET r.source_port = row.source_port,
                    r.target_port = row.target_port,
                    r.link_type = row.link_type,
                    r.capacity_gbps = row.capacity_gbps,
                    r.oper_status = row.oper_status,
                    r.rx_power_dbm = row.rx_power_dbm,
                    r.tx_power_dbm = row.tx_power_dbm,
                    r.utilization_percent = row.utilization_percent,
                    r.is_backup = row.is_backup
                """,
                rows=batch,
            ).consume()
            done += len(batch)
            if progress_cb:
                progress_cb("neo4j_links", done, len(link_rows))

        done = 0
        for batch in _chunks(service_rows, batch_size):
            session.run(
                """
                UNWIND $rows AS row
                MERGE (s:NetworkService {id: row.id})
                SET s.version = 0,
                    s.name = row.name,
                    s.description = row.description,
                    s.service_type = row.service_type,
                    s.region = row.region,
                    s.status = row.status,
                    s.subscriber_count = row.subscriber_count
                """,
                rows=batch,
            ).consume()
            done += len(batch)
            if progress_cb:
                progress_cb("neo4j_services", done, len(service_rows))

        done = 0
        for batch in _chunks(dep_rows, batch_size):
            session.run(
                """
                UNWIND $rows AS row
                MATCH (s:NetworkService {id: row.service_id})
                MATCH (d:NetworkDevice {id: row.device_id})
                MERGE (s)-[:DEPENDS_ON]->(d)
                """,
                rows=batch,
            ).consume()
            done += len(batch)
            if progress_cb:
                progress_cb("neo4j_dependencies", done, len(dep_rows))

    return {
        "devices": len(device_rows),
        "links": len(link_rows),
        "services": len(service_rows),
        "dependencies": len(dep_rows),
    }
