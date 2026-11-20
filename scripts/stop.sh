#!/usr/bin/env bash
# Gravis SMP — stop the server after warning everyone.
#
#   bash /opt/minecraft/scripts/stop.sh        (sudo only for the fallback)
#
# The warning is the in-game /stop command, sent over RCON, so players get
# the same "Server Restart..." title with the ten second countdown. The
# command stops the server with exit status 0, which systemd treats as a
# deliberate stop: the unit stays down.
#
# RCON is the only route that works while the server is up. If it does not
# answer (a hung server), the script falls back to systemd and that needs
# root.

set -euo pipefail

MC=/opt/minecraft
RCON=(python3 "$MC/scripts/rcon.py")

if ! systemctl is-active --quiet minecraft; then
    echo "minecraft is not running"
    exit 0
fi

if ! "${RCON[@]}" stop >/dev/null 2>&1; then
    echo "rcon did not answer, stopping through systemd" >&2
    [ "$(id -u)" -eq 0 ] || { echo "error: run with sudo for this" >&2; exit 1; }
    systemctl stop minecraft
fi

for _ in $(seq 1 60); do
    if ! systemctl is-active --quiet minecraft; then
        echo "minecraft stopped"
        exit 0
    fi
    sleep 1
done

echo "minecraft is still running after 60 seconds" >&2
exit 1
