"""Daemon audit log: one JSON object per line."""

from __future__ import annotations

import json
import os
import shutil

from .paths import PATHS, Paths
from .util import now_iso

try:
    import pwd
except ImportError:  # pragma: no cover - Windows
    pwd = None


def peer_name(uid: int) -> str:
    if pwd is None:
        return str(uid)
    try:
        return pwd.getpwuid(uid).pw_name
    except KeyError:
        return str(uid)


def record(
    action: str,
    ok: bool,
    paths: Paths = PATHS,
    peer_uid=None,
    detail=None,
) -> None:
    entry = {
        "time": now_iso(),
        "action": action,
        "ok": bool(ok),
        "peer": peer_name(peer_uid) if peer_uid is not None else "internal",
    }
    if detail:
        entry["detail"] = str(detail)[:300]

    line = json.dumps(entry, ensure_ascii=False) + "\n"
    try:
        paths.state_dir.mkdir(parents=True, exist_ok=True)
        fd = os.open(
            paths.audit_log,
            os.O_WRONLY | os.O_CREAT | os.O_APPEND
            | getattr(os, "O_NOFOLLOW", 0),
            0o640,
        )
        with os.fdopen(fd, "a", encoding="utf-8", newline="\n") as handle:
            handle.write(line)
        try:
            shutil.chown(paths.audit_log, 0, paths.www_gid)
        except (LookupError, PermissionError, OSError, NotImplementedError):
            pass
    except OSError:
        # Audit must never take the control plane down.
        pass
