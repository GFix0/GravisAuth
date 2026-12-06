#!/bin/bash
# One-shot production cutover. Run from your own shell with sudo:
#
#   sudo bash /tmp/gravis-ops/cutover-run.sh
#   sudo bash /tmp/gravis-ops/cutover-run.sh --skip-site
#
# It installs the control plane, pins the CPUs, cuts the minecraft unit to the
# PTY supervisor, restarts around Chunky, deploys the site and reports status.
# It does NOT retire the old gravis-open helper (that is the rollback path
# until the panel has been checked in a browser).
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
SBIN=/usr/local/sbin
SKIP_SITE=0

say() { echo; echo "=== $* ==="; }
die() { echo "cutover: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --skip-site) SKIP_SITE=1; shift ;;
        -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ "$(id -u)" -eq 0 ] || die "run this with sudo"
[ -f "$ROOT/install-ops.sh" ] || die "$ROOT/install-ops.sh not found"

say "install the control plane"
bash "$ROOT/install-ops.sh"

say "start gravisd"
systemctl start gravisd
for _ in $(seq 1 30); do
    if "$SBIN/gravisctl" status >/dev/null 2>&1; then
        break
    fi
    sleep 1
done
"$SBIN/gravisctl" status || die "gravisd did not answer"

say "CPU split"
bash "$ROOT/cpu-split.sh"

say "cut the unit to the supervisor"
bash "$ROOT/cutover-supervisor.sh"

say "pause Chunky"
python3 /opt/minecraft/scripts/rcon.py "chunky pause" || true

say "restart minecraft (supervisor + console)"
systemctl restart minecraft

say "wait for the server"
UP=0
for _ in $(seq 1 150); do
    if python3 /opt/minecraft/scripts/rcon.py list 2>/dev/null | grep -q "There are"; then
        UP=1
        break
    fi
    sleep 2
done
[ "$UP" -eq 1 ] || die "minecraft did not answer RCON after restart"

PID=$(systemctl show -p MainPID --value minecraft)
echo "minecraft MainPID: $PID"
taskset -pc "$PID" || true
ls -l /run/gravis/console.sock 2>/dev/null || true

say "continue Chunky"
python3 /opt/minecraft/scripts/rcon.py "chunky continue" || true

if [ "$SKIP_SITE" -eq 0 ]; then
    say "deploy the site (as admin)"
    if runuser -l admin -c 'cd /var/www/html && bash bin/deploy.sh'; then
        echo "site deployed"
    else
        echo "warn: site deploy failed; the old panel and helper are still live" >&2
    fi
fi

say "result"
"$SBIN/gravisctl" status || true
"$SBIN/gravisctl" preflight || true

echo
echo "Helper retirement is a separate step after checking the panel:"
echo "  sudo bash $ROOT/install-ops.sh --retire-helper"
