#!/usr/bin/env bash
# Gravis SMP — restart the server after warning everyone.
#
#   bash /opt/minecraft/scripts/restart.sh      (sudo only for the fallback)
#
# The warning is the in-game /restart command, sent over RCON: players see
# the "Server Restart..." title counting down from ten. The command saves
# the world and exits with status 75, which Restart=on-failure turns into
# a fresh start after RestartSec.
#
# If RCON does not answer (a hung server), the script falls back to
# systemctl, which sends SIGTERM and also saves the world; that path needs
# root.

set -euo pipefail

MC=/opt/minecraft
RCON=(python3 "$MC/scripts/rcon.py")

before=$(systemctl show -p MainPID --value minecraft)

if ! systemctl is-active --quiet minecraft; then
    echo "minecraft is not running, starting it"
    [ "$(id -u)" -eq 0 ] || { echo "error: run with sudo for this" >&2; exit 1; }
    systemctl start minecraft
elif ! "${RCON[@]}" restart >/dev/null 2>&1; then
    echo "rcon did not answer, restarting through systemd" >&2
    [ "$(id -u)" -eq 0 ] || { echo "error: run with sudo for this" >&2; exit 1; }
    systemctl restart minecraft
fi

echo "waiting for minecraft to come back..."
for _ in $(seq 1 150); do
    pid=$(systemctl show -p MainPID --value minecraft)

    if [ "$pid" != "0" ] && [ "$pid" != "$before" ] \
            && "${RCON[@]}" list >/dev/null 2>&1; then
        echo "minecraft is back (pid $pid)"
        exit 0
    fi

    sleep 2
done

echo "minecraft did not answer rcon within five minutes" >&2
exit 1
