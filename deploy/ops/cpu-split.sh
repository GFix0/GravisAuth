#!/bin/bash
# Split the two vCPUs:
#   CPU 1 -> minecraft.slice (the Java server and its PTY supervisor)
#   CPU 0 -> system.slice, user.slice, machine.slice (daemon, apache, mariadb,
#            ssh, cron and everything else systemd manages)
#
# Uses systemd cgroup v2 AllowedCPUs, so it persists across reboots and applies
# to every process in the slice, not just the main PID.
#
#   sudo bash cpu-split.sh             apply
#   sudo bash cpu-split.sh --revert    give everything both CPUs again
#
# Kernel IRQs/init.scope still see both CPUs; full isolation needs isolcpus on
# the boot command line and a reboot.
set -euo pipefail

MINECRAFT_CPU=${MINECRAFT_CPU:-1}
SYSTEM_CPU=${SYSTEM_CPU:-0}
# CPU lists are allowed: e.g. MINECRAFT_CPU=0-1 SYSTEM_CPU=0. With only two
# vCPUs, giving Minecraft 0-1 means it shares CPU0 with system.slice.
UNIT_DIR=/etc/systemd/system

say() { echo; echo "=== $* ==="; }
die() { echo "cpu-split: $*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "run this with sudo"
command -v systemctl >/dev/null || die "systemd is required"

TOTAL_CPUS=$(nproc --all)
ALL_CPUS=0-$(( TOTAL_CPUS - 1 ))

if [ "${1:-}" = "--revert" ]; then
    say "revert"
    rm -f "$UNIT_DIR/minecraft.slice.d/affinity.conf" \
          "$UNIT_DIR/system.slice.d/affinity.conf" \
          "$UNIT_DIR/user.slice.d/affinity.conf" \
          "$UNIT_DIR/machine.slice.d/affinity.conf" \
          "$UNIT_DIR/minecraft.service.d/slice.conf"
    systemctl daemon-reload
    for slice in system.slice user.slice machine.slice minecraft.slice; do
        systemctl set-property --runtime "$slice" AllowedCPUs="$ALL_CPUS" \
            2>/dev/null || true
    done
    # The apply step also set a per-service runtime cpuset; the slice
    # alone is not enough because the service's own AllowedCPUs wins.
    # Set the properties one at a time: an unsupported CPUAffinity must
    # not discard the AllowedCPUs change.
    if ! systemctl set-property --runtime minecraft.service \
            AllowedCPUs="$ALL_CPUS" 2>/tmp/cpu-split.err; then
        echo "warn: service AllowedCPUs not applied: $(cat /tmp/cpu-split.err)" >&2
    fi
    if ! systemctl set-property --runtime minecraft.service \
            CPUAffinity="$ALL_CPUS" 2>/tmp/cpu-split.err; then
        echo "warn: service CPUAffinity not applied: $(cat /tmp/cpu-split.err)" >&2
    fi
    echo "minecraft.service AllowedCPUs: $(systemctl show -p AllowedCPUs --value minecraft.service)"

    # The old unit drop-in also set CPUAffinity, which systemd cannot
    # change at runtime. Reset the live supervisor and its Java child
    # directly; new threads inherit the new mask.
    pid=$(systemctl show -p MainPID --value minecraft.service)
    if [ -n "$pid" ] && [ "$pid" != "0" ]; then
        children=$(pgrep -P "$pid" 2>/dev/null || true)
        for target in "$pid" $children; do
            taskset -apc "$ALL_CPUS" "$target" >/dev/null 2>&1 || true
        done
        echo "live CPU masks:"
        for target in "$pid" $children; do
            echo "  pid $target: $(grep Cpus_allowed_list /proc/$target/status 2>/dev/null | awk '{print $2}')"
        done
    fi

    echo "all slices and minecraft.service use $ALL_CPUS"
    exit 0
fi

[ "$TOTAL_CPUS" -ge 2 ] || die "need at least two CPUs"
[ "$(stat -fc %T /sys/fs/cgroup)" = "cgroup2fs" ] \
    || die "cgroup v2 is required for AllowedCPUs"

for dir in \
    "$UNIT_DIR/minecraft.slice.d" \
    "$UNIT_DIR/system.slice.d" \
    "$UNIT_DIR/user.slice.d" \
    "$UNIT_DIR/machine.slice.d" \
    "$UNIT_DIR/minecraft.service.d"
do
    install -d -o root -g root -m 0755 "$dir"
done

say "drop-ins"
cat > "$UNIT_DIR/minecraft.slice.d/affinity.conf" <<EOF
[Slice]
AllowedCPUs=$MINECRAFT_CPU
EOF

cat > "$UNIT_DIR/system.slice.d/affinity.conf" <<EOF
[Slice]
AllowedCPUs=$SYSTEM_CPU
EOF

cat > "$UNIT_DIR/user.slice.d/affinity.conf" <<EOF
[Slice]
AllowedCPUs=$SYSTEM_CPU
EOF

cat > "$UNIT_DIR/machine.slice.d/affinity.conf" <<EOF
[Slice]
AllowedCPUs=$SYSTEM_CPU
EOF

cat > "$UNIT_DIR/minecraft.service.d/slice.conf" <<EOF
[Service]
Slice=minecraft.slice
CPUAffinity=$MINECRAFT_CPU
AllowedCPUs=$MINECRAFT_CPU
EOF

for file in \
    "$UNIT_DIR/minecraft.slice.d/affinity.conf" \
    "$UNIT_DIR/system.slice.d/affinity.conf" \
    "$UNIT_DIR/user.slice.d/affinity.conf" \
    "$UNIT_DIR/machine.slice.d/affinity.conf" \
    "$UNIT_DIR/minecraft.service.d/slice.conf"
do
    chmod 0644 "$file"
    echo "  $file"
done

say "apply"
systemctl daemon-reload

# Apply now to the running system; the drop-ins are the boot-time copy.
for slice in system.slice user.slice machine.slice; do
    if systemctl set-property --runtime "$slice" AllowedCPUs="$SYSTEM_CPU" \
        2>/tmp/cpu-split.err; then
        echo "  $slice -> CPU $SYSTEM_CPU"
    else
        echo "  warn: $slice not applied: $(cat /tmp/cpu-split.err)" >&2
    fi
done

systemctl set-property --runtime minecraft.slice AllowedCPUs="$MINECRAFT_CPU" \
    2>/dev/null || true
systemctl set-property --runtime minecraft.service \
    AllowedCPUs="$MINECRAFT_CPU" 2>/dev/null || true
systemctl set-property --runtime minecraft.service \
    CPUAffinity="$MINECRAFT_CPU" 2>/dev/null || true

say "check"
systemctl show system.slice -p AllowedCPUs
systemctl show user.slice -p AllowedCPUs
systemctl show minecraft.slice -p AllowedCPUs || true
echo
echo "Minecraft is moved to CPU $MINECRAFT_CPU on its next restart."
echo "Everything in system/user/machine.slice is on CPU $SYSTEM_CPU now."
