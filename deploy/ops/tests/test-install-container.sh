#!/bin/bash
# Run the installer in a disposable container (root, no systemd):
#
#   docker run --rm -v "$PWD:/src:ro" debian:trixie-slim \
#       bash /src/tests/test-install-container.sh
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)

apt-get update -qq >/dev/null
apt-get install -y -qq python3 >/dev/null 2>&1

if ! id minecraft >/dev/null 2>&1; then
    useradd -r -M minecraft
fi

bash "$ROOT/install-ops.sh" --no-systemd

echo "--- permissions ---"
stat -c '%U:%G %a %n' \
    /usr/local/lib/gravis/gravislib \
    /var/lib/gravis \
    /run/gravis \
    /usr/local/sbin/gravisd \
    /usr/local/sbin/gravisctl \
    /usr/local/sbin/gravis-supervisor

test "$(stat -c '%a' /var/lib/gravis)" = "750"
test "$(stat -c '%a' /run/gravis)" = "775"
grep -q "white-list" /usr/local/lib/gravis/gravislib/props.py

echo "--- state check ---"
/usr/local/sbin/gravisd --check

echo "--- cli ---"
/usr/local/sbin/gravisctl --help | head -4

echo "installer container test: ok"
