#!/usr/bin/env bash
# Gravis SMP - season world backup.
#
#   sudo /usr/local/bin/gravis-backup-world.sh
#
# Must run as root: world/playerdata is 600 minecraft, so the deploy
# account cannot read it. The archive lands next to the season folders in
# /opt/minecraft/backups and the newest KEEP archives are retained.
#
# Overrides for tests:
#   GRAVIS_MC           default /opt/minecraft
#   GRAVIS_BACKUP_DIR   default $GRAVIS_MC/backups
#   GRAVIS_BACKUP_KEEP  default 4

set -euo pipefail

MC=${GRAVIS_MC:-/opt/minecraft}
DEST=${GRAVIS_BACKUP_DIR:-$MC/backups}
KEEP=${GRAVIS_BACKUP_KEEP:-4}

if [ ! -d "$MC/world" ]; then
    echo "no world at $MC/world" >&2
    exit 1
fi

mkdir -p "$DEST"

STAMP=$(date +%Y%m%d-%H%M%S)
OUT="$DEST/world-$STAMP.tar.gz"

tar -C "$MC" -czf "$OUT" world
chmod 640 "$OUT"

# Keep the newest KEEP archives, drop the rest.
if [ "$KEEP" -gt 0 ]; then
    ls -1t "$DEST"/world-*.tar.gz 2>/dev/null \
        | tail -n +$((KEEP + 1)) \
        | xargs -r rm -f
fi

echo "world backup: $OUT ($(du -h "$OUT" | cut -f1))"
