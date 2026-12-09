#!/usr/bin/env bash
#
# Update the Jactl playground backend on the VM: build the jar locally, copy it
# up, swap it in, restart the service and smoke test.
#
# Usage (from anywhere):
#   playground-server/deploy/update.sh            # build + deploy
#   playground-server/deploy/update.sh --no-build # deploy the already-built jar
#
# Overrides (environment): VM_HOST, VM_USER, SSH_KEY
#
# Only needed when the backend or the Jactl language runtime changes. The
# frontend (jactl.io/playground) is part of the docs site and deploys separately.
# For nginx/systemd changes use the full provision.sh path (see README.md).
#
set -euo pipefail

VM_HOST="${VM_HOST:-api.jactl.io}"
VM_USER="${VM_USER:-ubuntu}"
REMOTE="$VM_USER@$VM_HOST"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/oraclevm.key}"
SSH_OPTS=(-i "$SSH_KEY" -o IdentitiesOnly=yes)

APP_DIR="/opt/jactl-playground"
APP_USER="jactl-playground"
SERVICE="jactl-playground"

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
VERSION="$(sed -n "s/^version[[:space:]]*'\(.*\)'.*/\1/p" "$REPO_ROOT/playground-server/build.gradle")"
JAR="$REPO_ROOT/playground-server/build/libs/jactl-playground-$VERSION.jar"

if [[ ! -f "$SSH_KEY" ]]; then
  echo "SSH key not found: $SSH_KEY" >&2
  exit 1
fi

if [[ "${1:-}" != "--no-build" ]]; then
  echo "==> Building jar"
  (cd "$REPO_ROOT" && ./gradlew :playground-server:shadowJar)
fi

if [[ -z "$VERSION" || ! -f "$JAR" ]]; then
  echo "Jar not found: $JAR" >&2
  exit 1
fi

echo "==> Copying $(basename "$JAR") to $REMOTE"
scp "${SSH_OPTS[@]}" "$JAR" "$REMOTE:/tmp/jactl-playground.jar"

echo "==> Installing jar and restarting $SERVICE"
# Keep the previous jar as .prev for quick rollback. Always restart (never leave
# the old JVM running against a replaced jar).
ssh "${SSH_OPTS[@]}" "$REMOTE" "set -e
  sudo cp -p $APP_DIR/jactl-playground.jar $APP_DIR/jactl-playground.jar.prev 2>/dev/null || true
  sudo install -m 0644 -o $APP_USER -g $APP_USER /tmp/jactl-playground.jar $APP_DIR/jactl-playground.jar
  rm -f /tmp/jactl-playground.jar
  sudo systemctl restart $SERVICE
  sleep 2
  sudo systemctl --no-pager status $SERVICE | head -5
  curl -fsS http://127.0.0.1:8080/health
  echo"

echo "==> Smoke test through nginx"
curl -fsS "https://$VM_HOST/health"; echo
curl -fsS "https://$VM_HOST/run" -d '{"script":"2+2"}'; echo

echo "==> Done. Rollback if needed:"
echo "     ssh -i $SSH_KEY $REMOTE 'sudo cp $APP_DIR/jactl-playground.jar.prev $APP_DIR/jactl-playground.jar && sudo systemctl restart $SERVICE'"
