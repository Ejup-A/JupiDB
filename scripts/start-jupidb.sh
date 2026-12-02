#!/usr/bin/env bash
set -euo pipefail

if [[ -z "${JUPIDB_ADMIN_PASSWORD:-}" ]]; then
  echo "ERROR: JUPIDB_ADMIN_PASSWORD environment variable is required and not set." >&2
  echo "Refusing to start without an explicit administrator password (no fallback password)." >&2
  exit 1
fi

if [[ "${#JUPIDB_ADMIN_PASSWORD}" -lt 8 ]]; then
  echo "ERROR: JUPIDB_ADMIN_PASSWORD must be at least 8 characters." >&2
  exit 1
fi

JAR_PATH="${JUPIDB_JAR_PATH:-/opt/jupidb/jupidb-server.jar}"
if [[ ! -f "$JAR_PATH" && -f "backend/jupidb-server/target/jupidb-server-0.1.0.jar" ]]; then
  JAR_PATH="backend/jupidb-server/target/jupidb-server-0.1.0.jar"
fi

if [[ ! -f "$JAR_PATH" ]]; then
  echo "ERROR: JupiDB server jar not found. Build it with: mvn -f backend/pom.xml package" >&2
  exit 1
fi

export JUPIDB_DATA_DIR="${JUPIDB_DATA_DIR:-./data/jupidb}"
export JUPIDB_HTTP_PORT="${JUPIDB_HTTP_PORT:-8081}"
export JUPIDB_WIRE_PORT="${JUPIDB_WIRE_PORT:-5433}"
export JUPIDB_API_URL="${JUPIDB_API_URL:-http://127.0.0.1:${JUPIDB_HTTP_PORT}}"
export JUPIDB_REQUIRE_ADMIN_PASSWORD="true"
export JUPIDB_ADMIN_PASSWORD

mkdir -p "$JUPIDB_DATA_DIR"

java -jar "$JAR_PATH" &
BACKEND_PID=$!

cleanup() {
  kill "$BACKEND_PID" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

for _ in $(seq 1 40); do
  if ! kill -0 "$BACKEND_PID" 2>/dev/null; then
    echo "ERROR: jupidb-server exited unexpectedly during startup." >&2
    wait "$BACKEND_PID" || exit 1
  fi
  if command -v curl >/dev/null 2>&1 && curl -sf "http://127.0.0.1:${JUPIDB_HTTP_PORT}/api/v1/auth/status" >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done

if [[ "${JUPIDB_BACKEND_ONLY:-false}" == "true" ]]; then
  wait "$BACKEND_PID"
  exit $?
fi

if [[ -f "/opt/jupidb/studio/server.js" ]]; then
  PORT="${PORT:-3000}" HOSTNAME="0.0.0.0" node /opt/jupidb/studio/server.js
elif [[ -f ".next/BUILD_ID" ]]; then
  npm run start:next -- --port "${PORT:-3000}"
else
  npm run dev -- --port "${PORT:-3000}"
fi
