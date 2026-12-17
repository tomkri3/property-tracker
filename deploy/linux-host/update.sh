#!/usr/bin/env bash
# Update the stack on the Linux host: new code and compose files, new image, restart what changed.
# Idempotent; run it from anywhere. Prints no secrets (it never shows the resolved config).
set -euo pipefail

DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$DEPLOY_DIR/../.." && pwd)"
ENV_FILE="${ENV_FILE:-$REPO_DIR/../.env}"

[[ -f "$ENV_FILE" ]] || { echo "update: $ENV_FILE not found (copy .env.example there)" >&2; exit 1; }

cd "$REPO_DIR"
dc() {
  docker compose --env-file "$ENV_FILE" \
    -f docker-compose.yml -f deploy/linux-host/compose.override.yaml "$@"
}

echo "== git pull"
git pull --ff-only

echo "== pull images"
dc pull --quiet

echo "== up"
dc up -d --remove-orphans

echo "== prune dangling and old unused images (older than 7 days)"
docker image prune -f --filter "until=168h" >/dev/null

echo "== status"
dc ps --format 'table {{.Service}}\t{{.Status}}'
