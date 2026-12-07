"""server.properties editing that never rewrites unrelated lines."""

from __future__ import annotations

import os
from pathlib import Path

from .fsutil import write_atomic

WHITELIST_KEYS = {
    "white-list": "true",
    "enforce-whitelist": "true",
}


def read_props(path: Path) -> dict:
    props = {}
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            for line in handle:
                line = line.rstrip("\n")
                if not line or line.lstrip().startswith("#") or "=" not in line:
                    continue
                key, value = line.split("=", 1)
                props[key.strip()] = value
    except OSError:
        pass
    return props


def get_prop(path: Path, name: str, default: str = "") -> str:
    return read_props(path).get(name, default)


def set_props(path: Path, updates: dict) -> None:
    """Rewrite only the keys in *updates*, keeping order and comments."""
    path = Path(path)
    try:
        st = path.stat()
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        st = None
        lines = []

    remaining = dict(updates)
    out = []
    for line in lines:
        stripped = line.lstrip()
        if stripped.startswith("#") or "=" not in line:
            out.append(line)
            continue
        key = line.split("=", 1)[0].strip()
        if key in remaining:
            out.append(f"{key}={remaining.pop(key)}")
        else:
            out.append(line)

    for key, value in remaining.items():
        out.append(f"{key}={value}")

    mode = (st.st_mode & 0o777) if st else 0o644
    owner = st.st_uid if st else "minecraft"
    group = st.st_gid if st else "minecraft"
    write_atomic(path, "\n".join(out) + "\n", mode, owner, group)


def set_whitelist_flags(path: Path, enabled: bool) -> None:
    """Write both flags together; they are only meaningful as a pair."""
    value = "true" if enabled else "false"
    set_props(path, {"white-list": value, "enforce-whitelist": value})


def enforce_whitelist(path: Path) -> None:
    set_whitelist_flags(path, True)


def whitelist_flags(path: Path) -> tuple:
    props = read_props(path)
    return (
        props.get("white-list", "").strip().lower() == "true",
        props.get("enforce-whitelist", "").strip().lower() == "true",
    )


def whitelist_flags_ok(path: Path, expected: bool = True) -> bool:
    white, enforce = whitelist_flags(path)
    return white is expected and enforce is expected


def active_motd(path: Path) -> str:
    return get_prop(path, "motd")


def write_motd(path: Path, motd: str) -> None:
    set_props(path, {"motd": motd})


def prop_mode(path: Path) -> int:
    try:
        return os.stat(path).st_mode & 0o777
    except OSError:
        return 0o644
