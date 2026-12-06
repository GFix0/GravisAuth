#!/usr/bin/env bash
# Gravis SMP — install the opening helper, its oneshot unit and the narrow
# sudo rule used by the web admin panel.
#
# Run: sudo bash /opt/minecraft/scripts/install-gravis-open.sh
#
# The staged files are expected next to this script (they are copied there by
# the deploy). The installed helper is root-owned on purpose: the web panel
# must not be able to replace code that runs as root.

set -euo pipefail

SRC=$(cd "$(dirname "$0")" && pwd)
STATE=/var/lib/gravis-open

[ "$(id -u)" -eq 0 ] || { echo "error: run with sudo" >&2; exit 1; }

[ -f "$SRC/gravis-open" ] || { echo "error: $SRC/gravis-open missing" >&2; exit 1; }
[ -f "$SRC/gravis-open.service" ] || { echo "error: $SRC/gravis-open.service missing" >&2; exit 1; }
[ -f "$SRC/gravis-open.sudoers" ] || { echo "error: $SRC/gravis-open.sudoers missing" >&2; exit 1; }

echo "=== helper ==="
install -o root -g root -m 0755 "$SRC/gravis-open" /usr/local/sbin/gravis-open
/usr/local/sbin/gravis-open --help >/dev/null 2>&1 || true

echo "=== systemd unit ==="
install -o root -g root -m 0644 "$SRC/gravis-open.service" \
    /etc/systemd/system/gravis-open.service
systemctl daemon-reload

echo "=== sudo rule ==="
install -o root -g root -m 0440 "$SRC/gravis-open.sudoers" \
    /etc/sudoers.d/gravis-open
/usr/sbin/visudo -cf /etc/sudoers.d/gravis-open

echo "=== state directory ==="
install -d -o root -g www-data -m 1770 "$STATE"

echo "=== self-test as www-data ==="
sudo -u www-data sudo -n /usr/local/sbin/gravis-open status --json >/dev/null \
    && echo "status: ok" \
    || echo "warn: status self-test failed"
sudo -u www-data sudo -n /usr/local/sbin/gravis-open preflight --json >/dev/null \
    && echo "preflight: ok" \
    || echo "warn: preflight reported a problem (see: gravis-open preflight)"
sudo -u www-data sudo -n /usr/local/sbin/gravis-open console --json >/dev/null \
    && echo "console: ok" \
    || echo "warn: console self-test failed"

printf '{"command":"list"}\n' > "$STATE/console.json"
chmod 0640 "$STATE/console.json"
sudo -u www-data sudo -n /usr/local/sbin/gravis-open console-send --json >/dev/null \
    && echo "console-send: ok" \
    || echo "warn: console-send self-test failed (server down?)"
rm -f "$STATE/console.json"

echo
echo "installed. CLI:"
echo "  sudo gravis-open status"
echo "  sudo gravis-open preflight"
echo "  sudo gravis-open open                  # unlock after maintenance (whitelist only)"
echo "  sudo gravis-open season --countdown 10 # full season opening"
echo "  sudo gravis-open close --maintenance   # staff only, stays online"
echo "  sudo gravis-open close                 # stop the server"
echo "  sudo gravis-open restart               # apply the current MOTD"
echo "  sudo gravis-open console               # tail the log"
echo
echo "The web panel is at /admin/server. To undo:"
echo "  rm -f /usr/local/sbin/gravis-open /etc/sudoers.d/gravis-open \\"
echo "        /etc/systemd/system/gravis-open.service"
echo "  systemctl daemon-reload"
