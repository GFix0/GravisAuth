#!/bin/bash
# End-to-end smoke of gravisd + gravisctl against a throwaway tree.
# Never touches /opt/minecraft or the live socket.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
TMP=$(mktemp -d)
trap 'kill "${DPID:-}" 2>/dev/null || true; rm -rf "$TMP"' EXIT

export GRAVIS_MC=$TMP/mc
export GRAVIS_STATE_DIR=$TMP/state
export GRAVIS_RUN_DIR=$TMP/run
export GRAVIS_SITE_PUBLIC=$TMP/public
export GRAVIS_PROPS=$TMP/mc/server.properties
export GRAVIS_WWW_UID=$(id -u)
export GRAVIS_WWW_GID=$(id -g)

mkdir -p "$GRAVIS_MC/mods" "$GRAVIS_MC/world" "$GRAVIS_SITE_PUBLIC" \
    "$GRAVIS_STATE_DIR" "$GRAVIS_RUN_DIR"
printf 'motd=test\nwhite-list=true\nenforce-whitelist=true\n' \
    > "$GRAVIS_PROPS"
echo level > "$GRAVIS_MC/world/level.dat"
echo jar > "$GRAVIS_MC/mods/gravis-1.5.9.jar"
echo '[]' > "$GRAVIS_MC/whitelist.json"

cd "$ROOT"
python3 gravisd --check

python3 gravisd >"$TMP/daemon.log" 2>&1 &
DPID=$!
for _ in $(seq 1 50); do
    [ -S "$GRAVIS_RUN_DIR/control.sock" ] && break
    sleep 0.1
done
[ -S "$GRAVIS_RUN_DIR/control.sock" ] || {
    cat "$TMP/daemon.log" >&2
    echo "daemon did not create the socket" >&2
    exit 1
}

echo "--- second daemon is refused"
if python3 gravisd >/dev/null 2>&1; then
    echo "a second gravisd started" >&2
    exit 1
fi

echo "--- status"
python3 gravisctl status

echo "--- whitelist none"
python3 gravisctl whitelist none --json

echo "--- status json assertions"
python3 gravisctl status --json | python3 -c '
import json, sys
data = json.load(sys.stdin)
assert data["phase"] == "closed", data["phase"]
assert data["whitelist"]["mode"] == "none", data["whitelist"]
assert data["job"]["running"] is False, data["job"]
assert data["season"]["label"] == "Season I", data["season"]
print("status assertions ok")
'

echo "--- season.json"
python3 -c '
import json, os
path = os.environ["GRAVIS_SITE_PUBLIC"] + "/season.json"
data = json.load(open(path))
assert data["phase"] == "closed", data
print("season.json ok:", data["label"], data["phase"])
'

echo "--- preflight (expected to warn about the fake tree)"
python3 gravisctl preflight || true

echo "=== smoke ok ==="
