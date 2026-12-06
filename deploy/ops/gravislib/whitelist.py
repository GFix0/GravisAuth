"""Whitelist from verified site accounts, using the GravisAuth UUID formula."""

from __future__ import annotations

import hashlib
import json
import os
import re
import uuid
from pathlib import Path

from .fsutil import write_json
from .paths import PATHS, Paths
from .util import run

NAME_RE = re.compile(r"^[A-Za-z0-9_]{1,16}$")
UUID_NS = uuid.UUID("6ba7b810-9dad-11d1-80b4-00c04fd430c8")
UUID_SELF_TEST = ("gfix.dev:gravis:2", "834f3c64-7f52-50d7-b655-5e23564afb96")

PHP_ROWS = (
    '$pdo = require getenv("GRAVIS_DB") ?: "/etc/gravis/database.php";'
    '$sql = %s;'
    '$stmt = $pdo->query($sql);'
    'while ($row = $stmt->fetch(PDO::FETCH_ASSOC)) {'
    'echo $row["id"], "\\t", $row["username"], "\\n";'
    '}'
)
SQL_VERIFIED = "SELECT id, username FROM users WHERE email_verified = 1 ORDER BY id"
SQL_STAFF = (
    "SELECT id, username FROM users WHERE role IN ('admin', 'support') ORDER BY id"
)


class WhitelistError(RuntimeError):
    pass


def uuid_v5(user_id: int) -> str:
    name = "gfix.dev:gravis:%d" % user_id
    digest = bytearray(hashlib.sha1(UUID_NS.bytes + name.encode()).digest()[:16])
    digest[6] = (digest[6] & 0x0F) | 0x50
    digest[8] = (digest[8] & 0x3F) | 0x80
    return str(uuid.UUID(bytes=bytes(digest)))


def self_test() -> None:
    name, expected = UUID_SELF_TEST
    if uuid_v5(2) != expected:
        raise WhitelistError("UUID formula does not match GravisAuth, aborting")


def site_rows(paths: Paths = PATHS, staff: bool = False) -> list:
    """Read (id, username) rows from the site database via PHP."""
    code = PHP_ROWS % json.dumps(SQL_STAFF if staff else SQL_VERIFIED)
    env = dict(os.environ)
    env["GRAVIS_DB"] = str(paths.db_config)
    try:
        proc = run(["php", "-r", code], timeout=30, env=env)
    except (OSError, Exception) as exc:  # noqa: BLE001 - report any failure
        raise WhitelistError(f"cannot run php: {exc}") from exc
    if proc.returncode != 0:
        message = (proc.stderr or proc.stdout or "php failed").strip()
        raise WhitelistError(message[:300])
    rows = []
    for line in proc.stdout.splitlines():
        if "\t" not in line:
            continue
        raw_id, name = line.split("\t", 1)
        try:
            rows.append((int(raw_id), name))
        except ValueError:
            continue
    return rows


def env_config(path: Path = Path("/etc/gravis/open.env")) -> dict:
    config = {}
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return config
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        config[key.strip()] = value.strip().strip("'\"")
    return config


def owner_names(paths: Paths = PATHS) -> set:
    """Owner names from the game config plus the optional env override."""
    names = set()
    try:
        config = json.loads(paths.game_config.read_text(encoding="utf-8"))
        for key, value in config.items():
            if "owner" in key.lower() and isinstance(value, str):
                if NAME_RE.match(value.strip()):
                    names.add(value.strip())
    except (OSError, ValueError):
        pass
    for name in env_config().get("OPEN_LOCKDOWN_EXTRA", "").split(","):
        name = name.strip()
        if NAME_RE.match(name):
            names.add(name)
    if not names:
        names.add(paths.owner_name)
    return names


def build_all(rows) -> tuple:
    self_test()
    entries, seen, skipped = [], {}, []
    for uid, player in rows:
        if not NAME_RE.match(player or ""):
            skipped.append(player)
            continue
        key = player.lower()
        if key in seen:
            skipped.append("%s (duplicate of %s)" % (player, seen[key]))
            continue
        seen[key] = player
        entries.append({"uuid": uuid_v5(uid), "name": player})
    entries.sort(key=lambda entry: entry["name"].lower())
    return entries, skipped


def build_staff(paths: Paths = PATHS) -> tuple:
    """Staff roles plus the configured owner for maintenance mode."""
    self_test()
    chosen, skipped = {}, []

    for uid, name in site_rows(paths, staff=True):
        if NAME_RE.match(name):
            chosen[name.lower()] = {"uuid": uuid_v5(uid), "name": name}

    verified = {name.lower(): (uid, name) for uid, name in site_rows(paths)}

    current = {}
    for entry in load_entries(paths):
        if isinstance(entry, dict) and "name" in entry:
            current[entry["name"].lower()] = entry

    for name in owner_names(paths):
        key = name.lower()
        if key in chosen:
            continue
        if key in verified:
            uid, real = verified[key]
            chosen[key] = {"uuid": uuid_v5(uid), "name": real}
        elif key in current:
            chosen[key] = {
                "uuid": current[key]["uuid"],
                "name": current[key]["name"],
            }
        else:
            skipped.append(name)

    entries = sorted(chosen.values(), key=lambda entry: entry["name"].lower())
    return entries, skipped


def load_entries(paths: Paths = PATHS) -> list:
    try:
        data = json.loads(paths.whitelist.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return []
    return data if isinstance(data, list) else []


def count(paths: Paths = PATHS):
    try:
        data = json.loads(paths.whitelist.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    return len(data) if isinstance(data, list) else None


def install(paths: Paths, entries) -> None:
    write_json(
        paths.whitelist,
        entries,
        mode=0o644,
        owner="minecraft",
        group="minecraft",
    )


def entries_for(mode: str, paths: Paths = PATHS) -> tuple:
    """Return ``(entries, skipped)`` for a whitelist mode.

    ``none`` is deliberately empty; ``all`` and ``staff`` refuse to produce an
    empty list, because an enforced whitelist with zero entries locks everyone
    out and looks like a crash.
    """
    if mode == "none":
        return [], []
    if mode == "staff":
        entries, skipped = build_staff(paths)
        if not entries:
            raise WhitelistError("the staff whitelist would be empty")
        return entries, skipped
    if mode == "all":
        entries, skipped = build_all(site_rows(paths))
        if not entries:
            raise WhitelistError("the whitelist would be empty")
        return entries, skipped
    raise WhitelistError("unknown whitelist mode: %s" % mode)
