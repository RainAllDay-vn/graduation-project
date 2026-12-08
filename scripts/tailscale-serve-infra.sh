#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
ENV_FILE="$REPO_ROOT/.env"

# Read a single port variable safely without executing arbitrary shell code in .env.
read_env_var() {
  local key="$1"
  local default_val="$2"
  local current_val="${!key-}"
  if [[ -n "$current_val" ]]; then
    printf '%s' "$current_val"
    return 0
  fi

  if [[ -f "$ENV_FILE" ]]; then
    local line
    line="$(grep -E "^[[:space:]]*${key}=" "$ENV_FILE" | tail -n 1 || true)"
    if [[ -n "$line" ]]; then
      local val="${line#*=}"
      val="${val%$'\r'}"
      # Strip inline whitespace and matching surrounding single/double quotes.
      val="$(printf '%s' "$val" | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//; s/^"(.*)"$/\1/; s/^'\''(.*)'\''$/\1/')"
      if [[ -n "$val" ]]; then
        printf '%s' "$val"
        return 0
      fi
    fi
  fi

  printf '%s' "$default_val"
}

validate_port() {
  local name="$1"
  local val="$2"
  if [[ ! "$val" =~ ^[1-9][0-9]{0,4}$ ]] || (( 10#$val > 65535 )); then
    echo "Error: $name='$val' must be an integer between 1 and 65535 without leading zeros." >&2
    exit 1
  fi
}

check_conflicts() {
  local status_json
  if ! status_json="$(tailscale serve status --json)"; then
    echo "Error: failed to read 'tailscale serve status --json'; aborting before modifying Tailscale Serve." >&2
    exit 1
  fi
  [[ -z "$status_json" ]] && status_json='{}'

  python3 - "$status_json" "$@" <<'PY'
import json
import sys
from urllib.parse import urlparse

raw = sys.argv[1]
ports = [int(p) for p in sys.argv[2:]]

try:
    data = json.loads(raw) if raw.strip() else {}
except json.JSONDecodeError as exc:
    sys.stderr.write(f"Error: failed to parse 'tailscale serve status --json': {exc}\n")
    sys.exit(1)

if data is None:
    data = {}
if not isinstance(data, dict):
    sys.stderr.write(f"Error: unexpected 'tailscale serve status --json' root type: {type(data).__name__}\n")
    sys.exit(1)

tcp = data.get("TCP") or {}
web = data.get("Web") or {}

for port in ports:
    key = str(port)
    for host_port, web_cfg in web.items():
        if host_port.endswith(f":{key}"):
            sys.stderr.write(
                f"Error: port {port} is already used by Tailscale Serve web handler '{host_port}'.\n"
            )
            sys.exit(1)
        if isinstance(web_cfg, dict):
            handlers = web_cfg.get("Handlers") or {}
            for path, handler in handlers.items():
                if not isinstance(handler, dict):
                    continue
                proxy = handler.get("Proxy") or ""
                if proxy:
                    parsed = urlparse(proxy if "://" in proxy else f"http://{proxy}")
                    if parsed.port == port:
                        sys.stderr.write(
                            f"Error: port {port} is already targeted by Tailscale Serve web proxy '{host_port}{path}' -> '{proxy}'.\n"
                        )
                        sys.exit(1)

    entry = tcp.get(key)
    if entry is None:
        continue
    if not isinstance(entry, dict):
        sys.stderr.write(f"Error: unexpected Tailscale Serve entry for port {port}: {entry!r}\n")
        sys.exit(1)
    if entry.get("HTTPS") or entry.get("TerminateTLS"):
        sys.stderr.write(
            f"Error: port {port} is already configured as an HTTPS/TLS Tailscale Serve listener.\n"
        )
        sys.exit(1)

    fwd = entry.get("TCPForward")
    allowed = {
        f"127.0.0.1:{port}",
        f"localhost:{port}",
        f"tcp://127.0.0.1:{port}",
        f"tcp://localhost:{port}",
    }
    if fwd and fwd not in allowed:
        sys.stderr.write(
            f"Error: port {port} is already forwarded to '{fwd}' in Tailscale Serve.\n"
        )
        sys.exit(1)
    if not fwd and entry:
        sys.stderr.write(
            f"Error: port {port} already has an incompatible Tailscale Serve config: {entry!r}\n"
        )
        sys.exit(1)
PY
}

POSTGRES_PORT="$(read_env_var POSTGRES_PORT 5432)"
NEO4J_HTTP_PORT="$(read_env_var NEO4J_HTTP_PORT 7474)"
NEO4J_BOLT_PORT="$(read_env_var NEO4J_BOLT_PORT 7687)"
RABBITMQ_PORT="$(read_env_var RABBITMQ_PORT 5672)"

validate_port POSTGRES_PORT "$POSTGRES_PORT"
validate_port NEO4J_HTTP_PORT "$NEO4J_HTTP_PORT"
validate_port NEO4J_BOLT_PORT "$NEO4J_BOLT_PORT"
validate_port RABBITMQ_PORT "$RABBITMQ_PORT"

PORTS=("$POSTGRES_PORT" "$NEO4J_HTTP_PORT" "$NEO4J_BOLT_PORT" "$RABBITMQ_PORT")
if (( $(printf '%s\n' "${PORTS[@]}" | sort -u | wc -l) != 4 )); then
  echo "Error: all four infrastructure ports must be distinct (got: ${PORTS[*]})." >&2
  exit 1
fi

ACTION="${1:-apply}"
case "$ACTION" in
  apply)
    check_conflicts "${PORTS[@]}"
    for port in "${PORTS[@]}"; do
      tailscale serve --bg --yes --tcp="$port" "tcp://localhost:$port"
    done
    tailscale serve status
    ;;
  off)
    check_conflicts "${PORTS[@]}"
    for port in "${PORTS[@]}"; do
      tailscale serve --tcp="$port" off || true
    done
    tailscale serve status
    ;;
  status)
    echo "Resolved ports: postgres=$POSTGRES_PORT neo4j_http=$NEO4J_HTTP_PORT neo4j_bolt=$NEO4J_BOLT_PORT rabbitmq=$RABBITMQ_PORT"
    tailscale serve status
    ;;
  *)
    echo "Usage: $0 [apply|off|status]" >&2
    exit 1
    ;;
esac
