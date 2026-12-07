"""Status and preflight checks shared by the daemon, CLI and the panel."""

from __future__ import annotations

import re
import shutil

from . import chunky, props, rcon, state as state_mod, systemd, whitelist
from .paths import BACKUP_WARN_DAYS, PATHS, Paths
from .util import now_iso

PLAYERS_RE = re.compile(
    r"There are (\d+) of a max of (\d+) players online:?\s*(.*)"
)


def players(paths: Paths = PATHS):
    if systemd.is_active() != "active":
        return None
    for line in rcon.quiet_command("list", paths).splitlines():
        match = PLAYERS_RE.search(line)
        if match:
            names = [
                name.strip() for name in match.group(3).split(",") if name.strip()
            ]
            return int(match.group(1)), int(match.group(2)), names
    return None


def enabled_jars(paths: Paths = PATHS) -> list:
    try:
        return sorted(
            path.name
            for path in paths.mods.glob("gravis-*.jar")
            if re.match(r"gravis-[0-9]", path.name)
        )
    except OSError:
        return []


def ops_names(paths: Paths = PATHS) -> list:
    import json

    try:
        data = json.loads(paths.ops_json.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return []
    if not isinstance(data, list):
        return []
    return [
        str(entry.get("name"))
        for entry in data
        if isinstance(entry, dict) and entry.get("name")
    ]


def disk(paths: Paths = PATHS) -> dict:
    try:
        usage = shutil.disk_usage(paths.mc)
    except OSError:
        return {"free_gb": -1, "total_gb": -1}
    return {
        "free_gb": usage.free // (1024 ** 3),
        "total_gb": usage.total // (1024 ** 3),
    }


def newest_backup_age_days(paths: Paths = PATHS):
    import time

    newest = None
    for folder in (paths.world_backups, paths.backups):
        try:
            paths_iter = folder.glob("*.tar.gz")
        except OSError:
            continue
        for path in paths_iter:
            try:
                mtime = path.stat().st_mtime
            except OSError:
                continue
            if newest is None or mtime > newest:
                newest = mtime
    if newest is None:
        return None
    return int((time.time() - newest) // 86400)


def status(paths: Paths = PATHS) -> dict:
    current, error = state_mod.load_safe(paths)
    service = systemd.is_active()
    pid = systemd.main_pid()
    online = players(paths)
    whitelist_count = whitelist.count(paths)
    chunky_state = chunky.status(paths)
    chunky_state.setdefault("radius", current["chunky"].get("radius"))
    if chunky_state.get("center") is None:
        chunky_state["center"] = current["chunky"].get("center")

    jars = enabled_jars(paths)
    version = systemd.running_version(paths.latest_log)
    if not version and jars:
        name = jars[0]
        version = name[len("gravis-"):-len(".jar")] if name.endswith(".jar") else ""

    return {
        "time": now_iso(),
        "service": service,
        "pid": pid,
        "uptime_seconds": systemd.uptime_seconds(pid),
        "version": version,
        "helper": {
            "version": 1,
            "capabilities": list(CAPABILITIES),
        },
        "players": online[0] if online else 0,
        "max": online[1] if online else None,
        "player_names": online[2] if online else [],
        "ops": ops_names(paths),
        "whitelist": {
            "mode": current["whitelist"],
            "entries": whitelist_count,
            "enforced": current["whitelist"] != "all",
        },
        "phase": current["phase"],
        "season": current["season"],
        "motd": props.active_motd(paths.props),
        "motd_config": current["motd"],
        "chunky": chunky_state,
        "disk": disk(paths),
        "last_action": current["last_action"],
        "state_error": error,
    }


def preflight(paths: Paths = PATHS) -> dict:
    checks = []

    def add(check_id, label, status, detail):
        checks.append({
            "id": check_id,
            "label": label,
            "status": status,
            "detail": str(detail)[:300],
        })

    current, error = state_mod.load_safe(paths)
    add(
        "state",
        "State file",
        "ok" if error is None else "fail",
        "valid" if error is None else error,
    )

    service = systemd.is_active()
    add(
        "service",
        "Minecraft service",
        "ok" if service in ("active", "inactive", "failed") else "warn",
        service,
    )

    free = disk(paths)["free_gb"]
    add(
        "disk",
        "Disk space",
        "ok" if free >= 5 else "warn" if free >= 2 else "fail",
        "%d GiB free" % free,
    )

    jars = enabled_jars(paths)
    add(
        "jar",
        "Gravis jar",
        "ok" if len(jars) == 1 else "fail",
        ", ".join(jars) if jars else "no gravis-*.jar enabled",
    )

    level = paths.world / "level.dat"
    add(
        "world",
        "World folder",
        "ok" if level.is_file() else "fail",
        str(paths.world),
    )

    try:
        count = len(whitelist.site_rows(paths))
        add(
            "whitelist_source",
            "Verified site accounts",
            "ok" if count > 0 else "warn",
            "%d verified account(s)" % count,
        )
    except Exception as exc:  # noqa: BLE001
        add("whitelist_source", "Verified site accounts", "fail", exc)

    flags_ok = props.whitelist_flags_ok(
        paths.props, expected=current["whitelist"] != "all")
    expected_text = (
        "disabled (GravisAuth only)" if current["whitelist"] == "all"
        else "enabled (both flags true)"
    )
    add(
        "whitelist_flags",
        "Whitelist enforcement",
        "ok" if flags_ok else "fail",
        expected_text if flags_ok else
        "white-list/enforce-whitelist do not match whitelist mode "
        + current["whitelist"] + "; expected " + expected_text,
    )

    expected_key = "closed" if current["phase"] == "pregen" else current["phase"]
    expected = current["motd"].get(expected_key, "")
    active = props.active_motd(paths.props)
    add(
        "motd",
        "MOTD matches phase",
        "ok" if active == expected else "warn",
        "current: %s" % (active or "(missing)"),
    )

    age = newest_backup_age_days(paths)
    add(
        "backup",
        "Latest world backup",
        "ok" if age is not None and age <= BACKUP_WARN_DAYS else "warn",
        "%d day(s) old" % age if age is not None else "no world archive found",
    )

    chunky_state = chunky.status(paths)
    if chunky_state.get("running"):
        add(
            "chunky",
            "Chunky pregeneration",
            "warn",
            "running at %s%%; do not restart the server"
            % chunky_state.get("progress"),
        )
    else:
        add("chunky", "Chunky pregeneration", "ok", "not running")

    add(
        "console",
        "Console supervisor",
        "ok" if paths.console_socket.exists() else "warn",
        str(paths.console_socket)
        if paths.console_socket.exists()
        else "socket missing; console falls back to the log tail",
    )

    return {
        "time": now_iso(),
        "ok": all(check["status"] != "fail" for check in checks),
        "checks": checks,
    }


CAPABILITIES = (
    "status", "preflight",
    "start", "stop",
    "player.kick", "player.op", "player.deop",
    "console.read", "console.send",
    "open", "maintenance", "close", "restart", "season.start",
    "motd.save", "whitelist.set",
    "backup.create", "backup.list", "backup.delete",
    "chunky.start", "chunky.status", "chunky.pause", "chunky.resume",
    "chunky.cancel", "wipe",
)
