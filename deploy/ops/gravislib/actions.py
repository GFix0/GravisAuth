"""Every control action, shared by the daemon and the CLI.

A mutating action assumes the caller holds :func:`state.locked`. Read-only
actions (status, preflight, console reads) never take the lock.
"""

from __future__ import annotations

import copy
import json
import os
import shutil
import subprocess
import time

from . import backups, chunky, console, health, props, rcon, site, state as state_mod
from . import systemd, whitelist
from .errors import ActionError, failed, invalid, unavailable
from .paths import (
    DEFAULT_CONSOLE_LINES,
    MAX_CONSOLE_LINES,
    MAX_MESSAGE,
    MAX_MOTD,
    PATHS,
    Paths,
)
from .util import clean_motd, clean_text, now_iso

COUNTDOWNS = (0, 10, 20, 30, 60)

DEFAULT_OPEN_MESSAGE = "The server is opening!"
DEFAULT_UNLOCK_MESSAGE = "The server is open."
DEFAULT_CLOSE_MESSAGE = "The server is closing."
DEFAULT_MAINTENANCE_MESSAGE = "The server is going into maintenance."
DEFAULT_RESTART_MESSAGE = "The server is restarting."
DEFAULT_SEASON_MESSAGE = "A new season is starting!"

MUTATING = frozenset({
    "start", "stop",
    "player.kick", "player.op", "player.deop",
    "open", "maintenance", "close", "restart", "season.start",
    "motd.save", "whitelist.set",
    "backup.create", "backup.delete",
    "chunky.start", "chunky.status", "chunky.pause", "chunky.resume",
    "chunky.cancel", "wipe",
})


# ---------------------------------------------------------------- helpers

def _as_int(data, key, default, low, high):
    value = data.get(key, default)
    if isinstance(value, bool) or not isinstance(value, (int, str)):
        raise invalid("%s must be an integer" % key)
    try:
        value = int(value)
    except (TypeError, ValueError):
        raise invalid("%s must be an integer" % key) from None
    if not low <= value <= high:
        raise invalid("%s is out of range" % key)
    return value


def _countdown_seconds(data):
    value = _as_int(data, "countdown", 10, 0, 3600)
    if value not in COUNTDOWNS:
        raise invalid("countdown must be one of: "
                      + ", ".join(str(item) for item in COUNTDOWNS))
    return value


def _message(data, fallback):
    return clean_text(data.get("message"), MAX_MESSAGE, fallback)


def _lines(value):
    if value is None:
        return DEFAULT_CONSOLE_LINES
    try:
        value = int(value)
    except (TypeError, ValueError):
        raise invalid("lines must be an integer") from None
    if not 1 <= value <= MAX_CONSOLE_LINES:
        raise invalid("lines must be between 1 and %d" % MAX_CONSOLE_LINES)
    return value


def _announce(paths, message):
    rcon.quiet_command(
        "tellraw @a " + json.dumps({"text": "[Gravis] " + message, "color": "gold"}),
        paths,
    )


def _countdown(paths, seconds, message, final="OPEN!", color="green"):
    """Run the on-screen countdown. Parse the seconds with
    :func:`_countdown_seconds`; the names must stay distinct."""
    if systemd.is_active() != "active":
        return
    rcon.quiet_command("title @a times 0 30 10", paths)
    _announce(paths, message)
    if seconds <= 0:
        time.sleep(1)
        return
    for number in range(seconds, 0, -1):
        rcon.quiet_command(
            "title @a title "
            + json.dumps({"text": str(number), "color": "gold", "bold": True}),
            paths,
        )
        rcon.quiet_command(
            "title @a subtitle "
            + json.dumps({"text": message, "color": "gray"}),
            paths,
        )
        time.sleep(1)
    rcon.quiet_command(
        "title @a title "
        + json.dumps({"text": final, "color": color, "bold": True}),
        paths,
    )


def _wait_rcon(paths, seconds=240):
    deadline = time.time() + seconds
    while time.time() < deadline:
        if "There are" in rcon.quiet_command("list", paths):
            return True
        time.sleep(2)
    return False


def _phase_key(state):
    return "closed" if state["phase"] == "pregen" else state["phase"]


def _entries_for(mode, paths):
    try:
        return whitelist.entries_for(mode, paths)
    except whitelist.WhitelistError as exc:
        raise failed(str(exc)) from exc


def _apply(paths, state, write_motd=True, entries=None):
    """Write whitelist, flags, MOTD and public season.json from *state*."""
    # "all" means GravisAuth is the only gate; vanilla whitelist is disabled.
    props.set_whitelist_flags(paths.props, state["whitelist"] != "all")
    if entries is None:
        entries, skipped = _entries_for(state["whitelist"], paths)
    else:
        skipped = []
    whitelist.install(paths, entries)
    if write_motd:
        props.write_motd(paths.props, state["motd"][_phase_key(state)])
    state_mod.save(state, paths)
    site.write_season(state, paths)
    return entries, skipped


def _service_start(paths):
    try:
        proc = systemd.start()
    except subprocess.TimeoutExpired as exc:
        raise failed("systemctl start did not finish in time") from exc
    if proc.returncode != 0:
        raise failed("systemctl start failed: %s"
                     % (proc.stderr or proc.stdout).strip()[:200])
    return _wait_rcon(paths)


def _service_restart(paths):
    try:
        proc = systemd.restart()
    except subprocess.TimeoutExpired as exc:
        raise failed("systemctl restart did not finish in time") from exc
    if proc.returncode != 0:
        raise failed("systemctl restart failed: %s"
                     % (proc.stderr or proc.stdout).strip()[:200])
    return _wait_rcon(paths)


def _service_stop():
    try:
        proc = systemd.stop()
    except subprocess.TimeoutExpired as exc:
        raise failed("systemctl stop did not finish in time") from exc
    if proc.returncode != 0:
        raise failed("systemctl stop failed: %s"
                     % (proc.stderr or proc.stdout).strip()[:200])
    service = systemd.wait_inactive()
    if service in systemd.ACTIVE_STATES:
        raise failed("the server did not stop (service is %s)" % service)
    return service


def _snapshot_config(paths, stamp):
    target = paths.backups / ("opening-" + stamp)
    target.mkdir(parents=True, exist_ok=False)
    for path in (paths.whitelist, paths.props, paths.ops_json):
        if path.exists():
            shutil.copy2(path, target / path.name)
    return target


# ---------------------------------------------------------------- actions

def status(data=None, paths: Paths = PATHS, source="api"):
    return health.status(paths)


def preflight(data=None, paths: Paths = PATHS, source="api"):
    return health.preflight(paths)


def console_read(data, paths: Paths = PATHS, source="api"):
    since = data.get("since")
    if since is not None:
        try:
            since = int(since)
        except (TypeError, ValueError):
            raise invalid("since must be an integer") from None
        if since < 0:
            raise invalid("since must not be negative")
    return console.read(paths, _lines(data.get("lines")), since)


def console_send(data, paths: Paths = PATHS, source="api"):
    return console.send(paths, data.get("command") or "")


def start_server(data=None, paths: Paths = PATHS, source="api"):
    service = systemd.is_active()
    if service in systemd.ACTIVE_STATES:
        return {"service": service, "started": False}

    if not _service_start(paths):
        raise failed("the server did not answer after start")
    online = health.players(paths)
    return {
        "service": systemd.is_active(),
        "started": True,
        "players": online[0] if online else 0,
    }


def stop_server(data=None, paths: Paths = PATHS, source="api"):
    service = systemd.is_active()
    if service not in systemd.ACTIVE_STATES:
        return {"service": service, "stopped": False}

    return {"service": _service_stop(), "stopped": True}


def _player_name(data):
    name = str(data.get("name") or "").strip()
    if not whitelist.NAME_RE.match(name):
        raise invalid("invalid player name")
    return name


def _player_rcon(command, paths):
    try:
        return rcon.command(command, paths)
    except rcon.RconError as exc:
        raise unavailable("the server console is not answering: %s" % exc) from exc


def player_kick(data, paths: Paths = PATHS, source="api"):
    name = _player_name(data)
    reason = clean_text(data.get("reason"), MAX_MESSAGE,
                        "Kicked by an admin")
    online = health.players(paths)
    if online is None:
        raise unavailable("the server is not answering")
    if name.lower() not in {item.lower() for item in online[2]}:
        raise failed("%s is not online" % name)
    output = _player_rcon("kick %s %s" % (name, reason), paths)
    return {"name": name, "reason": reason, "output": output}


def player_op(data, paths: Paths = PATHS, source="api"):
    name = _player_name(data)
    return {
        "name": name,
        "output": _player_rcon("op %s" % name, paths),
    }


def player_deop(data, paths: Paths = PATHS, source="api"):
    name = _player_name(data)
    return {
        "name": name,
        "output": _player_rcon("deop %s" % name, paths),
    }


def open_server(data, paths: Paths = PATHS, source="api"):
    message = _message(data, DEFAULT_UNLOCK_MESSAGE)
    state = state_mod.load(paths)
    state["phase"] = "open"
    state["whitelist"] = "all"
    entries, skipped = _apply(paths, state, write_motd=False)

    started = False
    if systemd.is_active() == "active":
        _set_runtime_whitelist(paths, "all")
        _announce(paths, message)
    else:
        started = True
        if not _service_start(paths):
            raise failed("the server did not answer after start")
        _announce(paths, message)

    online = health.players(paths)
    return {
        "whitelist": len(entries),
        "skipped": skipped,
        "players": online[0] if online else 0,
        "restarted": False,
        "started": started,
    }


def maintenance(data, paths: Paths = PATHS, source="api"):
    countdown = _countdown_seconds(data)
    message = _message(data, DEFAULT_MAINTENANCE_MESSAGE)
    state = state_mod.load(paths)

    entries, skipped = _entries_for("staff", paths)
    if not entries:
        raise failed("the staff whitelist would be empty")

    _countdown(paths, countdown, message, "MAINTENANCE", "yellow")

    state["phase"] = "maintenance"
    state["whitelist"] = "staff"
    _apply(paths, state, entries=entries)
    _set_runtime_whitelist(paths, "staff")

    allowed = {entry["name"].lower() for entry in entries}
    online = health.players(paths)
    kicked = []
    if online:
        for name in online[2]:
            if name.lower() in allowed:
                continue
            rcon.quiet_command("kick %s Server is in maintenance" % name, paths)
            kicked.append(name)

    return {
        "whitelist": len(entries),
        "skipped": skipped,
        "kicked": kicked,
        "motd_written": True,
    }


def close(data, paths: Paths = PATHS, source="api"):
    countdown = _countdown_seconds(data)
    message = _message(data, DEFAULT_CLOSE_MESSAGE)
    state = state_mod.load(paths)

    _countdown(paths, countdown, message, "CLOSING", "red")

    state["phase"] = "closed"
    state["whitelist"] = "none"
    _apply(paths, state)

    service = _service_stop()
    return {"service": service, "ok": True}


def restart(data, paths: Paths = PATHS, source="api"):
    countdown = _countdown_seconds(data)
    message = _message(data, DEFAULT_RESTART_MESSAGE)
    state = state_mod.load(paths)

    _countdown(paths, countdown, message, "RESTARTING", "yellow")
    props.set_whitelist_flags(paths.props, state["whitelist"] != "all")
    props.write_motd(paths.props, state["motd"][_phase_key(state)])
    site.write_season(state, paths)

    up = _service_restart(paths)
    if not up:
        raise failed("the server did not answer after restart")
    return {"service": systemd.is_active()}


def season_start(data, paths: Paths = PATHS, source="api"):
    check = health.preflight(paths)
    if not check["ok"] and not data.get("force"):
        failed_checks = [
            c["label"] for c in check["checks"] if c["status"] == "fail"
        ]
        raise failed("preflight failed: " + ", ".join(failed_checks))

    number = data.get("number")
    label = data.get("label")
    state = state_mod.load(paths)

    pregen = chunky.status(paths)
    if pregen.get("running") and not data.get("force"):
        raise failed(
            "Chunky is still pregenerating (%s%%); finish or pause it first, "
            "or pass force" % pregen.get("progress")
        )

    if number is not None:
        state["season"]["number"] = _as_int(data, "number", 1, 0, 9999)
    if label is not None:
        label = clean_text(label, 40)
        if not label:
            raise invalid("label must not be empty")
        state["season"]["label"] = label
    state["season"]["opened_at"] = now_iso()
    state["phase"] = "open"
    state["whitelist"] = "all"

    entries, skipped = _apply(paths, state)
    _snapshot_config(paths, time.strftime("%Y%m%d-%H%M%S"))

    countdown = _countdown_seconds(data)
    message = _message(data, DEFAULT_SEASON_MESSAGE)
    _countdown(paths, countdown, message, "OPEN!", "green")

    if systemd.is_active() == "active":
        up = _service_restart(paths)
    else:
        up = _service_start(paths)
    if not up:
        raise failed("the server did not answer after the season opening")

    return {
        "whitelist": len(entries),
        "skipped": skipped,
        "season": state["season"],
        "motd": state["motd"]["open"],
        "service": systemd.is_active(),
    }


def motd_save(data, paths: Paths = PATHS, source="api"):
    state = state_mod.load(paths)
    changed = False
    for key in ("open", "maintenance", "closed"):
        if key in data:
            value = clean_motd(data.get(key), MAX_MOTD)
            if not value:
                raise invalid("motd.%s must not be empty" % key)
            state["motd"][key] = value
            changed = True
    if not changed:
        raise invalid("nothing to save")

    state_mod.save(state, paths)
    props.write_motd(paths.props, state["motd"][_phase_key(state)])
    return {"motd_config": state["motd"], "active": props.active_motd(paths.props)}


def whitelist_set(data, paths: Paths = PATHS, source="api"):
    mode = str(data.get("mode") or "").strip().lower()
    if mode not in state_mod.WHITELIST_MODES:
        raise invalid("mode must be one of: "
                      + ", ".join(state_mod.WHITELIST_MODES))
    entries, skipped = _entries_for(mode, paths)
    whitelist.install(paths, entries)
    props.set_whitelist_flags(paths.props, mode != "all")

    state = state_mod.load(paths)
    state["whitelist"] = mode
    state_mod.save(state, paths)
    site.write_season(state, paths)
    _set_runtime_whitelist(paths, mode)

    return {"mode": mode, "entries": len(entries), "skipped": skipped}


def backup_create(data, paths: Paths = PATHS, source="api"):
    state = state_mod.load(paths)
    label = clean_text(data.get("label"), 40)
    return backups.create(paths, state, label or None)


def backup_list(data=None, paths: Paths = PATHS, source="api"):
    return {
        "backups": backups.list_backups(paths),
        "total_size": backups.disk_usage(paths),
    }


def backup_delete(data, paths: Paths = PATHS, source="api"):
    return backups.delete(
        paths,
        str(data.get("id") or ""),
        str(data.get("confirm") or ""),
    )


def _set_runtime_whitelist(paths, mode):
    """Apply the on/off state to a running server (properties are startup-only)."""
    if systemd.is_active() == "active":
        command = "whitelist off" if mode == "all" else "whitelist on"
        rcon.quiet_command(command, paths)
        rcon.quiet_command("whitelist reload", paths)
    # The server rewrites server.properties from memory when the whitelist
    # command runs, so the final write must come after it.
    props.set_whitelist_flags(paths.props, mode != "all")


def _chunky_run(func, *args):
    try:
        return func(*args)
    except rcon.RconError as exc:
        raise unavailable("the server console is not answering: %s" % exc) from exc


def chunky_start(data, paths: Paths = PATHS, source="api"):
    radius = _as_int(data, "radius", 10000, 0, 100_000)
    center = data.get("center", [0, 0])
    if (
        not isinstance(center, (list, tuple))
        or len(center) != 2
    ):
        raise invalid("center must be [x, z]")
    center = [
        _as_int({"x": center[0]}, "x", 0, -30_000_000, 30_000_000),
        _as_int({"z": center[1]}, "z", 0, -30_000_000, 30_000_000),
    ]
    if systemd.is_active() != "active":
        raise unavailable("the server must be running to pregenerate")

    output = _chunky_run(chunky.start, radius, center, paths)
    state = state_mod.load(paths)
    state["chunky"]["radius"] = radius
    state["chunky"]["center"] = center
    state["chunky"]["task"] = output[-200:] or "running"
    state["phase"] = "pregen"
    state_mod.save(state, paths)
    site.write_season(state, paths)
    return {"task": state["chunky"]["task"], "status": chunky.status(paths)}


def chunky_status(data=None, paths: Paths = PATHS, source="api"):
    state = state_mod.load(paths)
    status = chunky.status(paths)
    status["radius"] = status.get("radius") or state["chunky"].get("radius")
    status["center"] = status.get("center") or state["chunky"].get("center")
    return status


def chunky_pause(data=None, paths: Paths = PATHS, source="api"):
    output = _chunky_run(chunky.pause, paths)
    _mark_chunky(paths, paused=True)
    return {"output": output, "status": chunky.status(paths)}


def chunky_resume(data=None, paths: Paths = PATHS, source="api"):
    output = _chunky_run(chunky.resume, paths)
    _mark_chunky(paths, task="running")
    return {"output": output, "status": chunky.status(paths)}


def chunky_cancel(data=None, paths: Paths = PATHS, source="api"):
    output = _chunky_run(chunky.cancel, paths)
    _mark_chunky(paths, task=None)
    return {"output": output, "status": chunky.status(paths)}


def _mark_chunky(paths, paused=None, task=""):
    state = state_mod.load(paths)
    if paused:
        state["chunky"]["task"] = "paused"
    elif task is not None:
        state["chunky"]["task"] = task or None
    if state["phase"] == "pregen" and not state["chunky"].get("task"):
        state["phase"] = "closed"
    state_mod.save(state, paths)
    site.write_season(state, paths)


def wipe(data, paths: Paths = PATHS, source="api"):
    if str(data.get("confirm") or "") != "WIPE":
        raise invalid('confirm must be exactly "WIPE"')
    if data.get("backup") is not True:
        raise invalid("backup must be true")

    online = health.players(paths)
    if systemd.is_active() in systemd.ACTIVE_STATES and online is None:
        raise failed("cannot verify online players: RCON is not answering")
    if online and online[0] > 0:
        raise failed("%d player(s) online; the wipe needs an empty server"
                     % online[0])
    pregen = chunky.status(paths)
    if pregen.get("running"):
        raise failed("Chunky is pregenerating; pause or cancel it first")

    state = state_mod.load(paths)

    if not paths.world.is_dir():
        raise failed("the world folder is missing; nothing to wipe")

    if systemd.is_active() in systemd.ACTIVE_STATES:
        _service_stop()

    archive = backups.create(paths, state, "pre-wipe")

    stamp = time.strftime("%Y%m%d-%H%M%S")
    old_world = paths.mc / ("world-old-" + stamp)
    if old_world.exists():
        raise failed("target already exists: %s" % old_world)

    try:
        os.rename(paths.world, old_world)

        grimac = paths.backups / ("wipe-" + stamp)
        grimac.mkdir(parents=True, exist_ok=True)
        for name in ("violations.sqlite", "data"):
            source_path = paths.grimac / name
            if source_path.exists():
                shutil.move(str(source_path), str(grimac / name))
        if paths.user_cache.exists():
            shutil.move(
                str(paths.user_cache), str(grimac / paths.user_cache.name)
            )

        state["phase"] = "closed"
        state["whitelist"] = "none"
        state["season"]["opened_at"] = None
        state["chunky"]["task"] = None
        state_mod.save(state, paths)
        site.write_season(state, paths)
        _apply(paths, state)

        started = _service_start(paths)
    except Exception as exc:  # noqa: BLE001 - roll back what we can
        if old_world.exists() and not paths.world.exists():
            try:
                os.rename(old_world, paths.world)
                rolled_back = True
            except OSError:
                rolled_back = False
        else:
            rolled_back = False

        try:
            state["phase"] = "closed"
            state["whitelist"] = "none"
            state_mod.save(state, paths)
            site.write_season(state, paths)
        except Exception:  # noqa: BLE001
            pass

        if isinstance(exc, ActionError):
            raise
        raise failed(
            "wipe failed after moving the world; old world is %s%s: %s"
            % (
                old_world,
                "" if rolled_back else " (world was recreated; keep it aside)",
                exc,
            )
        ) from exc

    return {
        "archive": archive["file"],
        "old_world": str(old_world),
        "service": systemd.is_active(),
        "started": started,
    }


ACTIONS = {
    "status": status,
    "preflight": preflight,
    "start": start_server,
    "stop": stop_server,
    "player.kick": player_kick,
    "player.op": player_op,
    "player.deop": player_deop,
    "console.read": console_read,
    "console.send": console_send,
    "open": open_server,
    "maintenance": maintenance,
    "close": close,
    "restart": restart,
    "season.start": season_start,
    "motd.save": motd_save,
    "whitelist.set": whitelist_set,
    "backup.create": backup_create,
    "backup.list": backup_list,
    "backup.delete": backup_delete,
    "chunky.start": chunky_start,
    "chunky.status": chunky_status,
    "chunky.pause": chunky_pause,
    "chunky.resume": chunky_resume,
    "chunky.cancel": chunky_cancel,
    "wipe": wipe,
}


def run(action: str, data=None, paths: Paths = PATHS, source="api"):
    handler = ACTIONS.get(action)
    if handler is None:
        raise invalid("unknown action: %s" % action)
    if not isinstance(data, dict):
        raise invalid("data must be an object")
    return handler(copy.deepcopy(data or {}), paths, source)
