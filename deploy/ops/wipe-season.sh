#!/bin/bash
# Gravis SMP — wipe the world and start a fresh season.
#
# Run: sudo bash /opt/minecraft/scripts/wipe-season.sh [--seed <long>]
#
# Nothing is deleted: the old world is archived to backups/ and then moved
# aside, so the wipe is reversible until you remove it by hand.
#
# Survives the wipe: mods/, config/ (LuckPerms, GrimAC settings),
# server.properties, ops.json, whitelist.json, backups/.
# Goes away: the world (region, DIM-1, DIM1, playerdata, stats, advancements,
# poi, entities, ledger.sqlite), usercache.json, GrimAC violation history.

set -euo pipefail

MC=/opt/minecraft
STAMP=$(date +%Y%m%d-%H%M%S)
ARCHIVE="$MC/backups/world-$STAMP.tar.gz"
OLDDIR="world-old-$STAMP"
GRIMBAK="$MC/backups/grimac-$STAMP"
WHITELIST_STAGE="$MC/backups/lockdown-20261110-180257/whitelist-gfix-only.json"
MARKER=$(mktemp /tmp/gravis-start-XXXXXX)

# Same terrain as the previous season unless --seed overrides it.
# Season 0 seed was -3490087055183818679.
SEED=""

say() { echo; echo "=== $* ==="; }
cleanup() { rm -f "$MARKER"; }
trap cleanup EXIT

while [ $# -gt 0 ]; do
    case "$1" in
        --seed) SEED="${2:?--seed needs a value}"; shift 2 ;;
        *) echo "error: unknown argument $1" >&2; exit 2 ;;
    esac
done

[ "$(id -u)" -eq 0 ] || { echo "error: run with sudo" >&2; exit 1; }
[ -d "$MC/world" ] || { echo "error: $MC/world not found" >&2; exit 1; }
[ -e "$MC/$OLDDIR" ] && { echo "error: $MC/$OLDDIR already exists" >&2; exit 1; }

say "preflight"
du -sh "$MC/world"
df -h "$MC" | tail -1
FREE_KB=$(df --output=avail "$MC" | tail -1)
NEED_KB=$(( $(du -sk "$MC/world" | cut -f1) / 2 ))
echo "free: ${FREE_KB} KB, estimated archive: ~${NEED_KB} KB"
[ "$FREE_KB" -gt "$NEED_KB" ] || { echo "error: not enough disk space" >&2; exit 1; }

say "stop minecraft"
systemctl stop minecraft
for _ in $(seq 1 60); do
    systemctl is-active --quiet minecraft || break
    sleep 1
done
systemctl is-active --quiet minecraft && { echo "error: server did not stop" >&2; exit 1; }
echo "stopped"

say "archive world -> $ARCHIVE"
tar czf "$ARCHIVE" -C "$MC" world
tar tzf "$ARCHIVE" >/dev/null
echo "archive ok: $(du -h "$ARCHIVE" | cut -f1)"

say "move world aside -> $OLDDIR"
mv "$MC/world" "$MC/$OLDDIR"
ls -ld "$MC/$OLDDIR"

say "reset GrimAC violation history"
mkdir -p "$GRIMBAK"
[ -f "$MC/config/GrimAC/violations.sqlite" ] && mv "$MC/config/GrimAC/violations.sqlite" "$GRIMBAK/"
[ -d "$MC/config/GrimAC/data" ] && mv "$MC/config/GrimAC/data" "$GRIMBAK/data"
echo "backed up to $GRIMBAK"

say "reset usercache"
[ -f "$MC/usercache.json" ] && mv "$MC/usercache.json" "$GRIMBAK/"
echo "done"

if [ -n "$SEED" ]; then
    say "pin seed $SEED"
    cp -a "$MC/server.properties" "$MC/backups/server.properties-$STAMP"
    if grep -q '^level-seed=' "$MC/server.properties"; then
        sed -i "s/^level-seed=.*/level-seed=$SEED/" "$MC/server.properties"
    else
        printf 'level-seed=%s\n' "$SEED" >> "$MC/server.properties"
    fi
    grep -nE '^level-(seed|name|type)=' "$MC/server.properties"
else
    say "seed"
    echo "left as is: $(grep -E '^level-seed=' "$MC/server.properties")"
fi

say "whitelist"
if [ -f "$WHITELIST_STAGE" ]; then
    install -o minecraft -g minecraft -m 644 "$WHITELIST_STAGE" "$MC/whitelist.json"
    cat "$MC/whitelist.json"
else
    echo "warn: $WHITELIST_STAGE missing, whitelist left as is"
fi

# The marker is older than any log the new session will write. Without it a
# stale latest.log from the previous session already contains "Done (" and
# the wait loop returns before the world has even been created.
touch "$MARKER"

say "start minecraft"
systemctl start minecraft
for _ in $(seq 1 240); do
    if [ -f "$MC/logs/latest.log" ] \
        && [ "$MC/logs/latest.log" -nt "$MARKER" ] \
        && grep -q 'Done (' "$MC/logs/latest.log"; then
        break
    fi
    sleep 2
done

systemctl is-active --quiet minecraft && echo "service: active" || { echo "error: service not active" >&2; exit 1; }

if ! grep -q 'Done (' "$MC/logs/latest.log"; then
    echo "error: server is running but never logged 'Done (' — check $MC/logs/latest.log" >&2
    exit 1
fi

say "startup check"
grep -E 'Preparing level|Done \(|ERROR|Failed to' "$MC/logs/latest.log" | tail -15

say "verify seed of the fresh world"
if [ -f /opt/minecraft/scripts/rcon.py ]; then
    python3 /opt/minecraft/scripts/rcon.py seed || echo "(rcon did not answer)"
else
    echo "(rcon helper missing)"
fi

say "result"
ls -ld "$MC/world" || echo "warn: $MC/world still missing"
ls -ld "$MC/$OLDDIR"
echo "archive: $ARCHIVE"
echo "grimac backup: $GRIMBAK"
[ -f /opt/minecraft/scripts/rcon.py ] && python3 /opt/minecraft/scripts/rcon.py "whitelist list" || true
