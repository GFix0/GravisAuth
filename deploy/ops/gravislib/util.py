"""Small shared helpers: timestamps, text sanitising, safe process runs."""

from __future__ import annotations

import re
import subprocess
import sys
from datetime import datetime, timezone

CONTROL_CHARS = re.compile(r"[\x00-\x1f\x7f]")


def now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat()


def clean_text(value, limit: int, fallback: str = "") -> str:
    """Strip control characters, collapse whitespace, cap the length."""
    text = CONTROL_CHARS.sub(" ", str(value or ""))
    text = re.sub(r"\s+", " ", text).strip()
    if not text:
        return fallback
    return text[:limit]


def clean_motd(value, limit: int, fallback: str = "") -> str:
    """MOTD keeps literal backslash-n (the properties escape) but no controls."""
    text = CONTROL_CHARS.sub("", str(value or "")).strip()
    if not text:
        return fallback
    return text[:limit]


def run(args, timeout: int = 30, env=None) -> subprocess.CompletedProcess:
    return subprocess.run(
        args,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
        env=env,
    )


def die(message: str, code: int = 1):
    print("gravis: " + message, file=sys.stderr, flush=True)
    raise SystemExit(code)
