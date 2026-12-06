#!/bin/bash
# Gravis SMP — open the server to every Gravis player.
#
# Run: sudo bash /opt/minecraft/scripts/opening.sh [--dry-run] [--no-restart]
#
# The whitelist is rebuilt from the site database. Every account with a verified
# email can log in on the site (login.php requires email_verified = 1), and
# GravisAuth derives the in-game UUID from the site user id:
#
#   v5(DNS namespace, "gfix.dev:gravis:<id>")
#
# so each entry has to be built the same way. `whitelist add <name>` would
# compute a v3 offline UUID instead and the player would be rejected.

set -euo pipefail

MC=/opt/minecraft
STAMP=$(date +%Y%m%d-%H%M%S)
BACKUP="$MC/backups/opening-$STAMP"
WHITELIST="$MC/whitelist.json"
PROPS="$MC/server.properties"
RCON="python3 $MC/scripts/rcon.py"

# Two lines: "Gravis" and "Season 1". Edit this one string for a new season.
OPENING_MOTD='§6§lGravis§r\n§5Season 1'

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

DRY_RUN=0
DO_RESTART=1
for arg in "$@"; do
    case "$arg" in
        --dry-run) DRY_RUN=1 ;;
        --no-restart) DO_RESTART=0 ;;
        *) echo "unknown option: $arg" >&2; exit 2 ;;
    esac
done

say() { echo; echo "=== $* ==="; }

[ "$(id -u)" -eq 0 ] || { echo "error: run with sudo" >&2; exit 1; }
[ -x "$MC/scripts/rcon.py" ] || command -v python3 >/dev/null || { echo "error: python3 missing" >&2; exit 1; }

say "players from the site database"
php -r '
$pdo = require "/etc/gravis/database.php";
$stmt = $pdo->query("SELECT id, username FROM users WHERE email_verified = 1 ORDER BY id");
while ($row = $stmt->fetch(PDO::FETCH_ASSOC)) {
    echo $row["id"], "\t", $row["username"], "\n";
}
' > "$TMP/players.tsv"
echo "verified accounts: $(wc -l < "$TMP/players.tsv")"

say "build whitelist"
python3 - "$TMP/players.tsv" "$TMP/whitelist.json" <<'PY'
import hashlib
import json
import re
import sys
import uuid

src, dst = sys.argv[1], sys.argv[2]
NS = uuid.UUID("6ba7b810-9dad-11d1-80b4-00c04fd430c8")
NAME = re.compile(r"^[A-Za-z0-9_]{1,16}$")


def v5(user_id):
    name = "gfix.dev:gravis:%d" % user_id
    m = bytearray(hashlib.sha1(NS.bytes + name.encode()).digest()[:16])
    m[6] = (m[6] & 0x0F) | 0x50
    m[8] = (m[8] & 0x3F) | 0x80
    return str(uuid.UUID(bytes=bytes(m)))


# Self-test against a known account: site user id 2 is GFix.
if v5(2) != "834f3c64-7f52-50d7-b655-5e23564afb96":
    raise SystemExit("error: UUID formula does not match GravisAuth, aborting")

entries = []
skipped = []
seen = {}
for line in open(src, encoding="utf-8"):
    line = line.rstrip("\n")
    if not line:
        continue
    uid, name = line.split("\t", 1)
    if not NAME.match(name):
        skipped.append(name)
        continue
    # The database keeps usernames unique case-insensitively, so a collision
    # here means the data is not what we expect: report it instead of picking
    # one of the two, which would whitelist the wrong UUID.
    key = name.lower()
    if key in seen:
        skipped.append("%s (duplicate of %s)" % (name, seen[key]))
        continue
    seen[key] = name
    entries.append({"uuid": v5(int(uid)), "name": name})

data = sorted(entries, key=lambda e: e["name"].lower())
with open(dst, "w", encoding="utf-8") as fh:
    json.dump(data, fh, indent=2)
    fh.write("\n")

print("whitelist entries: %d" % len(data))
if skipped:
    print("skipped, not a valid Minecraft name: %s" % ", ".join(skipped))
PY

echo
python3 - "$TMP/whitelist.json" <<'PY'
import json
import sys

data = json.load(open(sys.argv[1], encoding="utf-8"))
for entry in data:
    print("  %s  %s" % (entry["uuid"], entry["name"]))
PY

if [ "$DRY_RUN" -eq 1 ]; then
    say "dry run, nothing changed"
    exit 0
fi

say "backup -> $BACKUP"
mkdir -p "$BACKUP"
cp -a "$WHITELIST" "$BACKUP/whitelist.json"
cp -a "$PROPS" "$BACKUP/server.properties"
cp -a "$MC/ops.json" "$BACKUP/ops.json"
ls -la "$BACKUP"

say "install whitelist"
install -o minecraft -g minecraft -m 644 "$TMP/whitelist.json" "$WHITELIST"
echo "$(python3 -c 'import json,sys; print(len(json.load(open(sys.argv[1]))))' "$WHITELIST") entries installed"

say "motd"
python3 - "$PROPS" "$OPENING_MOTD" <<'PY'
import sys

path, value = sys.argv[1], sys.argv[2]
lines = open(path, encoding="utf-8", errors="replace").read().splitlines()
out = []
found = False
for line in lines:
    if line.startswith("motd="):
        out.append("motd=" + value)
        found = True
    else:
        out.append(line)
if not found:
    out.append("motd=" + value)
open(path, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
print("motd ->", value)
PY

if [ "$DO_RESTART" -eq 1 ]; then
    say "restart minecraft"
    systemctl restart minecraft
    up=0
    for _ in $(seq 1 90); do
        if [ -n "$($RCON list 2>/dev/null || true)" ]; then
            up=1
            break
        fi
        sleep 2
    done
    [ "$up" -eq 1 ] || { echo "error: server did not answer on RCON" >&2; exit 1; }
    systemctl is-active --quiet minecraft && echo "service: active" || { echo "error: service not active" >&2; exit 1; }
else
    say "reload whitelist (no restart, motd not applied)"
    $RCON "whitelist reload"
fi

say "verify"
$RCON "whitelist list" | grep -o 'There are [0-9]* whitelisted player' || true
grep -E 'Done \(|Preparing level' "$MC/logs/latest.log" | tail -2
echo
echo "backup of the previous state: $BACKUP"
echo "to undo: install -o minecraft -g minecraft -m 644 $BACKUP/whitelist.json $WHITELIST"
