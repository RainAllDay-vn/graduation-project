# NOC Helper TUI (`tools`)

Simple numbered-menu Python TUI for NOC database seeding and live demo orchestration (select actions with `1`, `2`, `3`, or `q` to quit):

1. **[1] Reseed Database (Clear & Seed)** — Clears Neo4j topology/services and truncates PostgreSQL `device_telemetry_snapshots` (preserving `users`, `technical_documents`, `technical_doc_embeddings`, `data_sources`, `source_sync_history`, and `incidents`/`alarms`/`hypotheses`), then seeds the **Tier B** 100%-healthy ISP NOC dataset (900 devices, 4 sites across HN/DN/HCM/CT, 120 services, ~1.296M device telemetry snapshots @ 1m for 24h).
2. **[2] Start Live Incident Demo (Staged Fiber Cut)** — Authenticates against the running Spring Boot server, ensures an active RabbitMQ external source (`noc.sources`) exists, selects an active `CORE <-> AGGREGATION` fiber uplink (defaulting to `POP-HN-01`), and publishes a realistic 3-stage optical fiber-cut cascade (`DEGRADED` RX attenuation → `DOWN` fiber cut + `OPTICS_RX_POWER_LOW` incident → downstream `BGP_FLAP` peer alarm) pushed live to connected browsers via SSE.
3. **[3] Reset Demo State (Restore 100% Healthy)** — Resolves active `INC-DEMO-*` incidents (`RESOLVED`), restores affected links to `UP` and devices to `ACTIVE`, and publishes baseline healthy telemetry snapshots so you can replay the demo cleanly in ~1 second without re-seeding telemetry.

## Setup

```bash
cd tools
uv venv .venv
uv pip install --python .venv/bin/python -r requirements.txt
```

## Run

Launch the interactive TUI:
```bash
.venv/bin/python app.py
```

Or run headless commands:
```bash
# Clear & Tier B baseline seed
.venv/bin/python app.py --reseed

# Trigger live incident demo (with optional site/delay overrides)
.venv/bin/python app.py --demo --site POP-HN-01 --step-delay 3.0

# Resolve demo incident and restore 100% healthy topology/KPIs
.venv/bin/python app.py --reset-demo
```

## Prerequisites

- PostgreSQL, Neo4j, and RabbitMQ running (e.g., `docker compose up -d` inside `server/`).
- Spring Boot server running for `[2]`/`[3]` (started at least once before `[1]` so JPA creates tables).
- Connection env vars (read automatically from `.env` / `server/.env` if set):
  - Database: `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `NEO4J_URI`, `NEO4J_USERNAME`, `NEO4J_PASSWORD`.
  - Server & RabbitMQ demo: `NOC_SERVER_URL` (`http://localhost:8080`), `NOC_DEMO_EMAIL` (`engineer@noc.local`), `NOC_DEMO_PASSWORD` (`password123`), `RABBITMQ_HOST` (`localhost`), `RABBITMQ_PORT` (`5672`), `RABBITMQ_USERNAME` (`guest`), `RABBITMQ_PASSWORD` (`guest`).
