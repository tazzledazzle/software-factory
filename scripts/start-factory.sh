#!/usr/bin/env bash
# Design C: single-machine factory bootstrap
# Starts: Temporal dev server → OTel Collector → Worker JVM
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$SCRIPT_DIR/.."
AGENTS_DIR="$ROOT/factory-core/build/agents"
OTEL_AGENT_VERSION="2.11.0"
OTEL_AGENT_JAR="$AGENTS_DIR/opentelemetry-javaagent.jar"
TRACES_DIR="/tmp/factory-traces"

# ── 1. Temporal dev server ───────────────────────────────────────────────────
if ! command -v temporal &>/dev/null; then
  echo "ERROR: temporal CLI not found. Install via: brew install temporal" >&2
  exit 1
fi

mkdir -p "$TRACES_DIR"

echo "▶ Starting Temporal dev server (SQLite, UI on :8233)…"
temporal server start-dev \
  --db-filename /tmp/temporal-factory.db \
  --ui-port 8233 &
TEMPORAL_PID=$!
sleep 2   # give the server a moment to bind

# ── 2. OTel Collector ────────────────────────────────────────────────────────
if command -v otelcol &>/dev/null; then
  echo "▶ Starting OTel Collector…"
  otelcol --config "$ROOT/otel-collector-config.yaml" &
  COLLECTOR_PID=$!
elif command -v otelcol-contrib &>/dev/null; then
  echo "▶ Starting OTel Collector (contrib)…"
  otelcol-contrib --config "$ROOT/otel-collector-config.yaml" &
  COLLECTOR_PID=$!
else
  echo "WARN: otelcol not found — traces will not be collected."
  echo "      Install: brew install opentelemetry-collector"
  COLLECTOR_PID=""
fi

# ── 3. OTel Java agent ───────────────────────────────────────────────────────
mkdir -p "$AGENTS_DIR"
if [[ ! -f "$OTEL_AGENT_JAR" ]]; then
  echo "▶ Downloading OTel Java agent ${OTEL_AGENT_VERSION}..."
  curl -fsSL \
    "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v${OTEL_AGENT_VERSION}/opentelemetry-javaagent.jar" \
    -o "$OTEL_AGENT_JAR"
fi

# ── 4. Worker ────────────────────────────────────────────────────────────────
echo "▶ Starting factory worker…"
cd "$ROOT"
# The verifier runs ./gradlew :holdout:run from here; the holdout sources never enter a sandbox.
export FACTORY_ROOT="$(pwd -P)"
./gradlew :factory-core:run \
  -PjvmArgs="-javaagent:$OTEL_AGENT_JAR" \
  --console=plain &
WORKER_PID=$!

echo ""
echo "Factory running:"
echo "  Temporal UI  → http://localhost:8233"
echo "  Traces dir   → $TRACES_DIR"
echo ""
echo "To start a sample workflow:"
echo "  ./gradlew :factory-core:runStarter --args='<repoUrl> <specPath> [LOW|MEDIUM|HIGH]'"
echo "  (HIGH tier waits for: ./gradlew :factory-core:runStarter --args='--approve <workflowId>')"
echo ""
echo "Press Ctrl+C to stop all processes."

cleanup() {
  echo "Stopping…"
  kill "$WORKER_PID" 2>/dev/null || true
  [[ -n "$COLLECTOR_PID" ]] && kill "$COLLECTOR_PID" 2>/dev/null || true
  kill "$TEMPORAL_PID" 2>/dev/null || true
}
trap cleanup EXIT INT TERM
wait "$WORKER_PID"
