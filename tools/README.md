# NOC Helper TUI (`tools`)

Simple numbered-menu Python TUI for NOC database tooling (select actions with `1`, `2`, `3`, ..., or `q` to quit). Currently provides **1 option**:

1. **[1] Reseed Database (Clear & Seed)** — Clears Neo4j topology/services and truncates PostgreSQL `device_telemetry_snapshots` (preserving `users`, `technical_documents`, `technical_doc_embeddings`, `data_sources`, `source_sync_history`, and handpicked `incidents`/`alarms`/`hypotheses`), then seeds the **Tier B** realistic ISP NOC dataset (~900 devices, ~2,100+ links, 120 services, ~1.296M device telemetry snapshots @ 1m for 24h).

## Setup

```bash
cd tools
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

## Run

Launch the interactive TUI:
```bash
python tools/app.py
```

Or run headless (useful for CI/scripts):
```bash
python tools/app.py --reseed
```

## Prerequisites

- PostgreSQL and Neo4j running (e.g., `docker compose up -d` inside `server/`).
- Spring Boot server started at least once so JPA tables exist in PostgreSQL.
- Connection env vars (read automatically from `.env` / `server/.env` if set): `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `NEO4J_URI`, `NEO4J_USERNAME`, `NEO4J_PASSWORD`.
