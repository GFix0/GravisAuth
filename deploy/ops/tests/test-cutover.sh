#!/bin/bash
# Dry-run check for cutover-supervisor.sh: only rewrites ExecStart and adds
# the console group / stop timeout.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/minecraft.service" <<'EOF'
[Unit]
Description=Test
[Service]
User=minecraft
Group=minecraft
WorkingDirectory=/opt/minecraft
ExecStart=/usr/bin/java -Xms1G -jar server.jar nogui
Restart=on-failure
RestartSec=10
TimeoutStopSec=30
[Install]
WantedBy=multi-user.target
EOF

OUT=$(GRAVIS_MC_UNIT="$TMP/minecraft.service" \
    GRAVIS_SUPERVISOR=/bin/true \
    bash "$ROOT/cutover-supervisor.sh" --dry-run)

echo "$OUT" | grep -q "ExecStart=/bin/true -- /usr/bin/java -Xms1G -jar server.jar nogui"
echo "$OUT" | grep -q "SupplementaryGroups=gravis-console"
echo "$OUT" | grep -q "Restart=on-failure"
echo "$OUT" | grep -q "TimeoutStopSec=120"
echo "$OUT" | grep -q "KillMode=mixed"
echo "$OUT" | grep -q "Group=minecraft"

echo "cutover dry-run: ok"
