"""Chunky pregeneration status parsed from RCON output."""

from __future__ import annotations

import re

from . import rcon
from .paths import PATHS, Paths

PROGRESS_RE = re.compile(r"progress[^0-9]{0,10}([0-9]+(?:\.[0-9]+)?)\s*%", re.I)
PERCENT_RE = re.compile(r"\(([0-9]+(?:\.[0-9]+)?)%\)")
RADIUS_RE = re.compile(r"radius[^0-9]{0,10}([0-9]+)", re.I)
CENTER_RE = re.compile(r"cent(?:er|re)[^0-9-]{0,10}(-?[0-9]+)\s*[, ]\s*(-?[0-9]+)", re.I)
ETA_RE = re.compile(r"(?:eta|remaining)[:\s]+([0-9][0-9hmsd: ]*)", re.I)
RATE_RE = re.compile(r"rate[:\s]+([0-9.]+\s*\w+)", re.I)


def parse(text: str) -> dict:
    raw = (text or "").strip()
    lowered = raw.lower()
    progress = PROGRESS_RE.search(raw) or PERCENT_RE.search(raw)
    radius = RADIUS_RE.search(raw)
    center = CENTER_RE.search(raw)
    eta = ETA_RE.search(raw)
    rate = RATE_RE.search(raw)
    if progress:
        progress_value = float(progress.group(1))
    else:
        progress_value = None
    running = bool(raw) and "running" in lowered and not any(
        phrase in lowered
        for phrase in (
            "not running",
            "no tasks running",
            "no tasks",
            "no task",
            "cancelled",
            "canceled",
        )
    )
    done = "not running" not in lowered and (
        "complete" in lowered or "finished" in lowered
        or (progress_value is not None and progress_value >= 100)
    )
    return {
        "available": bool(raw),
        "running": running and not done,
        "done": done,
        "progress": progress_value,
        "radius": int(radius.group(1)) if radius else None,
        "center": [int(center.group(1)), int(center.group(2))] if center else None,
        "eta": eta.group(1).strip() if eta else None,
        "rate": rate.group(1).strip() if rate else None,
        "raw": raw[-2000:],
    }


def status(paths: Paths = PATHS) -> dict:
    from . import systemd

    if systemd.is_active() != "active":
        return {
            "available": False, "running": False, "done": False,
            "progress": None, "radius": None, "center": None,
            "eta": None, "rate": None, "raw": "",
        }
    data = parse(rcon.quiet_command("chunky progress", paths))
    return data


def start(radius: int, center, paths: Paths = PATHS) -> str:
    rcon.command(f"chunky radius {int(radius)}", paths)
    rcon.command(f"chunky center {int(center[0])} {int(center[1])}", paths)
    return rcon.command("chunky start", paths)


def pause(paths: Paths = PATHS) -> str:
    return rcon.command("chunky pause", paths)


def resume(paths: Paths = PATHS) -> str:
    return rcon.command("chunky continue", paths)


def cancel(paths: Paths = PATHS) -> str:
    return rcon.command("chunky cancel", paths)
