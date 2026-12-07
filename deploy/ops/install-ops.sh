#!/bin/bash
# Install or upgrade the Gravis control plane from this directory.
#
#   sudo bash install-ops.sh              install and enable gravisd (no start)
#   sudo bash install-ops.sh --start      also (re)start gravisd now
#   sudo bash install-ops.sh --retire-helper
#                                         disable the old gravis-open helper
#   sudo bash install-ops.sh --no-systemd  files only (containers, review)
#
# The daemon itself is only started on request: the live server is usually
# pregenerating, and the supervisor cutover is a separate, explicit step.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
LIB=/usr/local/lib/gravis
SBIN=/usr/local/sbin
STATE_DIR=/var/lib/gravis
RUN_DIR=/run/gravis
CONSOLE_GROUP=gravis-console

START=0
RETIRE=0
NO_SYSTEMD=0

say() { echo; echo "=== $* ==="; }
die() { echo "install-ops: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --start) START=1; shift ;;
        --retire-helper) RETIRE=1; shift ;;
        --no-systemd) NO_SYSTEMD=1; shift ;;
        -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ "$(id -u)" -eq 0 ] || die "run this with sudo"
[ -d "$ROOT/gravislib" ] || die "gravislib/ not found next to the installer"
command -v python3 >/dev/null || die "python3 is required"

say "console group"
if ! getent group "$CONSOLE_GROUP" >/dev/null; then
    groupadd --system "$CONSOLE_GROUP"
    echo "created group $CONSOLE_GROUP"
else
    echo "group $CONSOLE_GROUP exists"
fi
if id -u minecraft >/dev/null 2>&1; then
    usermod -aG "$CONSOLE_GROUP" minecraft
    echo "minecraft is in $CONSOLE_GROUP"
else
    echo "warn: user minecraft does not exist yet"
fi

say "library"
install -d -o root -g root -m 0755 "$LIB" "$LIB/gravislib"
rm -rf "$LIB/gravislib"
cp -a "$ROOT/gravislib" "$LIB/gravislib"
find "$LIB/gravislib" -name __pycache__ -type d -prune -exec rm -rf {} +
find "$LIB/gravislib" -type d -exec chmod 0755 {} +
find "$LIB/gravislib" -type f -exec chmod 0644 {} +
install -o root -g root -m 0644 "$ROOT/README.md" "$LIB/README.md"
chown -R root:root "$LIB"
python3 - "$LIB" <<'PY'
import sys
sys.path.insert(0, sys.argv[1])
import gravislib
from gravislib import whitelist
whitelist.self_test()
print("library import and UUID self-test ok (version %s)" % gravislib.__version__)
PY

say "executables"
for name in gravisd gravisctl gravis-supervisor gravis-give-rods chunky-map; do
    install -o root -g root -m 0755 "$ROOT/$name" "$SBIN/$name"
    echo "$SBIN/$name"
done

say "directories"
install -d -o root -g www-data -m 0750 "$STATE_DIR"
install -d -o root -g "$CONSOLE_GROUP" -m 0775 "$RUN_DIR"

if [ ! -f "$STATE_DIR/state.json" ]; then
    install -o root -g www-data -m 0644 "$ROOT/state.example.json" \
        "$STATE_DIR/state.json"
    echo "created $STATE_DIR/state.json from state.example.json"
else
    echo "kept existing $STATE_DIR/state.json"
fi

say "units"
install -d -o root -g root -m 0755 /etc/tmpfiles.d
install -o root -g root -m 0644 "$ROOT/units/gravisd.service" \
    /etc/systemd/system/gravisd.service
install -o root -g root -m 0644 "$ROOT/units/gravis.tmpfiles.conf" \
    /etc/tmpfiles.d/gravis.conf
if command -v systemd-tmpfiles >/dev/null 2>&1; then
    systemd-tmpfiles --create /etc/tmpfiles.d/gravis.conf || true
fi

if [ "$NO_SYSTEMD" -eq 0 ]; then
    systemctl daemon-reload
    systemctl enable gravisd.service >/dev/null
    echo "gravisd.service installed and enabled"
else
    echo "systemctl skipped (--no-systemd)"
fi

say "state check"
"$SBIN/gravisd" --check

if [ "$RETIRE" -eq 1 ]; then
    say "retire the old helper"
    systemctl stop gravis-open.service 2>/dev/null || true
    systemctl disable gravis-open.service 2>/dev/null || true
    rm -f /etc/sudoers.d/gravis-open
    echo "gravis-open unit disabled, sudoers rule removed"
    echo "the old /usr/local/sbin/gravis-open binary is left in place"
fi

if [ "$START" -eq 1 ]; then
    say "start gravisd"
    systemctl restart gravisd.service
    sleep 1
    systemctl --no-pager --lines=0 status gravisd.service || true
    "$SBIN/gravisctl" status || true
fi

say "done"
cat <<EOF
Next steps:
  1. Set the real season/MOTD/whitelist values in $STATE_DIR/state.json
     (or through gravisctl once the daemon runs).
  2. Cut the minecraft unit over to the supervisor:
       sudo bash $ROOT/cutover-supervisor.sh --dry-run   # review
       sudo bash $ROOT/cutover-supervisor.sh             # rewrite, no restart
  3. Pause Chunky before the restart, then continue it afterwards:
       python3 /opt/minecraft/scripts/rcon.py "chunky pause"
       sudo systemctl restart minecraft
       python3 /opt/minecraft/scripts/rcon.py "chunky continue"
  4. Wire the site panel to the socket (includes/control.php) and drop the
     old sudo/exec helper calls.
EOF
