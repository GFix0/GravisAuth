"""systemd queries and tiny wrappers around the unit."""

from __future__ import annotations

import re
import shutil
import subprocess

from .paths import MINECRAFT_UNIT
from .util import run

SYSTEMCTL = shutil.which("systemctl") or "/usr/bin/systemctl"


def available() -> bool:
    return shutil.which("systemctl") is not None


def is_active(unit: str = MINECRAFT_UNIT) -> str:
    if not available():
        return "unknown"
    try:
        out = run([SYSTEMCTL, "is-active", unit], timeout=15).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return "unknown"
    return out or "unknown"


def main_pid(unit: str = MINECRAFT_UNIT) -> int:
    if not available():
        return 0
    try:
        out = run(
            [SYSTEMCTL, "show", "-p", "MainPID", "--value", unit], timeout=15
        ).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return 0
    try:
        return int(out or 0)
    except ValueError:
        return 0


def uptime_seconds(pid: int) -> int:
    if pid <= 0:
        return 0
    try:
        out = run(["ps", "-o", "etimes=", "-p", str(pid)], timeout=10).stdout.strip()
    except (OSError, subprocess.SubprocessError, ValueError):
        return 0
    try:
        return int(out or 0)
    except ValueError:
        return 0


def _unit_action(action: str, unit: str = MINECRAFT_UNIT, timeout: int = 180):
    return run([SYSTEMCTL, action, unit], timeout=timeout)


def start(unit: str = MINECRAFT_UNIT, timeout: int = 180):
    return _unit_action("start", unit, timeout)


def stop(unit: str = MINECRAFT_UNIT, timeout: int = 120):
    return _unit_action("stop", unit, timeout)


def restart(unit: str = MINECRAFT_UNIT, timeout: int = 180):
    return _unit_action("restart", unit, timeout)


ACTIVE_STATES = ("active", "activating", "deactivating", "reloading")


def wait_inactive(unit: str = MINECRAFT_UNIT, seconds: int = 120) -> str:
    import time

    deadline = time.time() + seconds
    while time.time() < deadline and is_active(unit) in ACTIVE_STATES:
        time.sleep(1)
    return is_active(unit)


def wait_active(unit: str = MINECRAFT_UNIT, seconds: int = 120) -> str:
    import time

    deadline = time.time() + seconds
    while time.time() < deadline and is_active(unit) != "active":
        time.sleep(1)
    return is_active(unit)


VERSION_RE = re.compile(r"Gravis ([0-9][0-9.]*) server functionality")


def running_version(latest_log) -> str:
    try:
        data = latest_log.read_bytes()[-400_000:].decode("utf-8", "replace")
    except OSError:
        return ""
    found = VERSION_RE.findall(data)
    return found[-1] if found else ""
