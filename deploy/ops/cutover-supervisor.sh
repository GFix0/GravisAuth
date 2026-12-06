#!/bin/bash
# Wrap the live minecraft unit in gravis-supervisor (the PTY console).
#
#   sudo bash cutover-supervisor.sh --dry-run   print the new unit, change nothing
#   sudo bash cutover-supervisor.sh             rewrite the unit, do not restart
#
# It keeps every existing line, only:
#   - prefixes ExecStart with /usr/local/sbin/gravis-supervisor --,
#   - adds SupplementaryGroups=gravis-console,
#   - raises TimeoutStopSec to at least 120.
# A timestamped backup of the unit is written next to it.
#
# The server is NOT restarted here. Pause Chunky first, restart the unit, then
# continue it:
#   python3 /opt/minecraft/scripts/rcon.py "chunky pause"
#   sudo systemctl restart minecraft
#   python3 /opt/minecraft/scripts/rcon.py "chunky continue"
set -euo pipefail

UNIT=${GRAVIS_MC_UNIT:-/etc/systemd/system/minecraft.service}
SUPERVISOR=${GRAVIS_SUPERVISOR:-/usr/local/sbin/gravis-supervisor}
DRY_RUN=0

say() { echo; echo "=== $* ==="; }
die() { echo "cutover: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --dry-run) DRY_RUN=1; shift ;;
        -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ "$DRY_RUN" -eq 1 ] || [ "$(id -u)" -eq 0 ] || die "run this with sudo (or use --dry-run)"
[ -f "$UNIT" ] || die "$UNIT not found"
[ -x "$SUPERVISOR" ] || die "$SUPERVISOR is not installed; run install-ops.sh first"

STAMP=$(date +%Y%m%d-%H%M%S)

NEW=$(mktemp)
trap 'rm -f "$NEW"' EXIT

python3 - "$UNIT" "$NEW" "$SUPERVISOR" <<'PY'
import sys
from pathlib import Path

source = Path(sys.argv[1])
target = Path(sys.argv[2])
supervisor = sys.argv[3]
lines = source.read_text(encoding="utf-8", errors="replace").splitlines()

out = []
wrapped = False
has_group = False
has_killmode = False
has_restart = False
timeout = False

for line in lines:
    stripped = line.strip()

    if stripped.startswith("ExecStart="):
        raw = stripped[len("ExecStart="):]
        ignore_failure = raw.startswith("-")
        command = raw[1:].lstrip() if ignore_failure else raw.strip()
        prefix = "-" if ignore_failure else ""
        if "/gravis-supervisor" in command:
            wrapped = True
            out.append(line)
        else:
            out.append("ExecStart=%s%s -- %s"
                       % (prefix, supervisor, command))
            wrapped = True
        continue

    if stripped.startswith("Restart="):
        has_restart = True
        out.append("Restart=on-failure")
        continue

    if stripped.startswith("SupplementaryGroups="):
        has_group = True
        groups = [item.strip() for item in stripped.split("=", 1)[1].split()]
        if "gravis-console" not in groups:
            groups.append("gravis-console")
        out.append("SupplementaryGroups=" + " ".join(groups))
        continue

    if stripped.startswith("KillMode="):
        has_killmode = True
        out.append("KillMode=mixed")
        continue

    if stripped.startswith("TimeoutStopSec="):
        timeout = True
        try:
            value = int(stripped.split("=", 1)[1].strip())
        except ValueError:
            value = 0
        out.append("TimeoutStopSec=%d" % max(value, 120))
        continue

    out.append(line)

if not wrapped:
    raise SystemExit("error: no ExecStart= line in the unit")

exec_index = next(
    (i for i, line in enumerate(out) if line.strip().startswith("ExecStart=")),
    0,
)

if not has_group:
    out.insert(exec_index + 1, "SupplementaryGroups=gravis-console")

if not has_restart:
    out.insert(exec_index + 1, "Restart=on-failure")

if not timeout:
    insert_at = exec_index + 1
    for i, line in enumerate(out):
        if line.strip().startswith("RestartSec="):
            insert_at = i + 1
            break
    out.insert(insert_at, "TimeoutStopSec=120")

if not has_killmode:
    timeout_index = next(
        (i for i, line in enumerate(out)
         if line.strip().startswith("TimeoutStopSec=")),
        exec_index + 1,
    )
    out.insert(timeout_index + 1, "KillMode=mixed")

target.write_text("\n".join(out) + "\n", encoding="utf-8")
PY

say "new unit"
cat "$NEW"

if [ "$DRY_RUN" -eq 1 ]; then
    say "dry run; nothing changed"
    exit 0
fi

say "install"
cp -a "$UNIT" "$UNIT.bak-$STAMP"
install -m 0644 "$NEW" "$UNIT"
systemctl daemon-reload
echo "backup: $UNIT.bak-$STAMP"
echo "unit rewritten; the running server is untouched until you restart it"
echo
echo "Next, in this order:"
echo "  python3 /opt/minecraft/scripts/rcon.py \"chunky pause\""
echo "  sudo systemctl restart minecraft"
echo "  python3 /opt/minecraft/scripts/rcon.py \"chunky continue\""
echo "  sudo gravisctl status"
