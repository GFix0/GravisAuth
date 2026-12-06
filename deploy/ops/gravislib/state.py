"""The single source of truth: ``/var/lib/gravis/state.json``.

Only ``gravisd`` (and the CLI while the daemon is down) writes this file. The
minecraft unit and the public site are derived from it, never edited by hand.
"""

from __future__ import annotations

import copy
import json
from pathlib import Path

from .fsutil import FileLock, StateError, read_text_nofollow, write_json
from .paths import MAX_MOTD, PATHS, Paths

PHASES = ("closed", "maintenance", "open", "pregen")
WHITELIST_MODES = ("none", "staff", "all")

DEFAULT_OPEN_MOTD = "§6§lGravis§r\\n§5Season I"
DEFAULT_MAINTENANCE_MOTD = "§6§lGravis§r\\n§5Maintenance"
DEFAULT_CLOSED_MOTD = "§6§lGravis§r\\n§5Season I - preparing"


def default_state() -> dict:
    return {
        "version": 1,
        "season": {
            "number": 1,
            "label": "Season I",
            "opened_at": None,
        },
        "phase": "closed",
        "whitelist": "none",
        "motd": {
            "open": DEFAULT_OPEN_MOTD,
            "maintenance": DEFAULT_MAINTENANCE_MOTD,
            "closed": DEFAULT_CLOSED_MOTD,
        },
        "chunky": {
            "radius": 10000,
            "center": [0, 0],
            "task": None,
        },
        "last_action": {
            "action": None,
            "at": None,
            "ok": None,
        },
    }


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise StateError(message)


def _text(value, name: str, limit: int, allow_empty: bool = False) -> str:
    _require(isinstance(value, str), f"{name} must be a string")
    text = value.strip()
    _require(allow_empty or bool(text), f"{name} must not be empty")
    _require(len(text) <= limit, f"{name} is longer than {limit} characters")
    _require(
        not any(ord(ch) < 32 or ord(ch) == 127 for ch in text),
        f"{name} contains control characters",
    )
    return text


def validate(state) -> dict:
    """Return a normalised copy of *state* or raise :class:`StateError`."""
    _require(isinstance(state, dict), "state must be a JSON object")

    out = copy.deepcopy(state)
    out["version"] = _int(out.get("version", 1), "version", 0, 99)
    _require(out["version"] == 1, "unsupported state version")

    season = out.get("season")
    _require(isinstance(season, dict), "season must be an object")
    season["number"] = _int(season.get("number"), "season.number", 0, 9999)
    season["label"] = _text(season.get("label"), "season.label", 40)
    opened = season.get("opened_at")
    if opened is not None:
        opened = _text(opened, "season.opened_at", 40)
    season["opened_at"] = opened

    _require(
        out.get("phase") in PHASES,
        "phase must be one of: " + ", ".join(PHASES),
    )
    _require(
        out.get("whitelist") in WHITELIST_MODES,
        "whitelist must be one of: " + ", ".join(WHITELIST_MODES),
    )

    motd = out.get("motd")
    _require(isinstance(motd, dict), "motd must be an object")
    for key in ("open", "maintenance", "closed"):
        motd[key] = _text(motd.get(key), f"motd.{key}", MAX_MOTD)

    chunky = out.get("chunky")
    _require(isinstance(chunky, dict), "chunky must be an object")
    chunky["radius"] = _int(chunky.get("radius", 0), "chunky.radius", 0, 100_000)
    center = chunky.get("center", [0, 0])
    _require(
        isinstance(center, list) and len(center) == 2,
        "chunky.center must be [x, z]",
    )
    chunky["center"] = [
        _int(center[0], "chunky.center[0]", -30_000_000, 30_000_000),
        _int(center[1], "chunky.center[1]", -30_000_000, 30_000_000),
    ]
    task = chunky.get("task")
    if task is not None:
        task = _text(task, "chunky.task", 120)
    chunky["task"] = task

    last = out.get("last_action")
    _require(isinstance(last, dict), "last_action must be an object")
    action = last.get("action")
    if action is not None:
        action = _text(action, "last_action.action", 60)
    at = last.get("at")
    if at is not None:
        at = _text(at, "last_action.at", 40)
    ok = last.get("ok")
    _require(ok is None or isinstance(ok, bool), "last_action.ok must be boolean")
    last.update({"action": action, "at": at, "ok": ok})

    return out


def _int(value, name: str, low: int, high: int) -> int:
    _require(isinstance(value, int) and not isinstance(value, bool),
             f"{name} must be an integer")
    _require(low <= value <= high, f"{name} is out of range")
    return value


def load(paths: Paths = PATHS) -> dict:
    try:
        raw = read_text_nofollow(paths.state_file)
    except FileNotFoundError:
        return default_state()
    except OSError as exc:
        raise StateError("cannot read the state file: %s" % exc) from exc
    try:
        data = json.loads(raw)
    except ValueError as exc:
        raise StateError("state file is not valid JSON: %s" % exc) from exc
    return validate(data)


def load_safe(paths: Paths = PATHS):
    """Return ``(state, error)``; never raises for a corrupt file."""
    try:
        return load(paths), None
    except (StateError, OSError) as exc:
        return default_state(), str(exc)


def save(state, paths: Paths = PATHS) -> dict:
    normalized = validate(state)
    paths.state_dir.mkdir(parents=True, exist_ok=True)
    write_json(
        paths.state_file,
        normalized,
        mode=0o644,
        owner=0 if os_uid() == 0 else None,
        group=paths.www_gid,
    )
    return normalized


def os_uid() -> int:
    import os

    return os.geteuid() if hasattr(os, "geteuid") else -1


def locked(paths: Paths = PATHS, blocking: bool = False) -> FileLock:
    return FileLock(paths.lock_file, blocking=blocking)


def record_action(state: dict, action: str, ok: bool) -> dict:
    from .util import now_iso

    state["last_action"] = {"action": action, "at": now_iso(), "ok": bool(ok)}
    return state
