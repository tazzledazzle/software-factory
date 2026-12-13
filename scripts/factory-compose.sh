#!/usr/bin/env bash
# Thin wrapper around `docker compose` for the factory stack. Sets the variables compose needs:
#   FACTORY_DATA_DIR  absolute host path for worktrees, mirrors, Temporal DB and traces (default ./.factory-data)
#   FACTORY_UID/GID   the host user, so files sandboxes write into worktrees belong to you, not root
# Always enables the `build` profile so the sandbox images are built alongside the workers.
#
#   ./scripts/factory-compose.sh up -d --build
#   ./scripts/factory-compose.sh logs -f builder verifier
#   ./scripts/factory-compose.sh down
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
export FACTORY_DATA_DIR="${FACTORY_DATA_DIR:-$ROOT/.factory-data}"
export FACTORY_UID="${FACTORY_UID:-$(id -u)}"
export FACTORY_GID="${FACTORY_GID:-$(id -g)}"

case "$FACTORY_DATA_DIR" in
  /*) ;;
  *) echo "FACTORY_DATA_DIR must be an absolute path (sandbox containers bind-mount it from the host)" >&2; exit 1 ;;
esac

mkdir -p "$FACTORY_DATA_DIR"/{temporal,traces,worktrees,mirrors}

cd "$ROOT"
exec docker compose --profile build "$@"
