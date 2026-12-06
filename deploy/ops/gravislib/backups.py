"""World archives with a sidecar manifest, plus list/delete/retention."""

from __future__ import annotations

import json
import re
import shutil
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path

from . import rcon, systemd
from .errors import failed, invalid, not_found
from .paths import PATHS, Paths
from .util import now_iso, run

SLUG_RE = re.compile(r"[^a-z0-9]+")


def _slug(text: str) -> str:
    slug = SLUG_RE.sub("-", str(text or "").strip().lower()).strip("-")
    return slug or "world"


def _stamp() -> str:
    return time.strftime("%Y%m%d-%H%M%S", time.gmtime())


def _sidecar(archive: Path) -> Path:
    return archive.with_suffix(archive.suffix + ".json")


def _size_gb(size: int) -> str:
    return "%.1f GiB" % (size / (1024 ** 3))


def create(paths: Paths = PATHS, state=None, label=None, verify: bool = True) -> dict:
    world = paths.world
    if not (world / "level.dat").is_file():
        raise failed("world folder is missing or has no level.dat")

    paths.world_backups.mkdir(parents=True, exist_ok=True)
    state = state or {}
    season = state.get("season", {})
    base = label or season.get("label") or "world"
    stem = f"{_slug(base)}-{_stamp()}"
    archive = paths.world_backups / f"{stem}.tar.gz"
    counter = 2
    while archive.exists():
        archive = paths.world_backups / f"{stem}-{counter}.tar.gz"
        counter += 1

    started = time.time()
    service = systemd.is_active()
    if service in ("activating", "deactivating", "reloading"):
        raise failed("the service is %s; try again when it settles" % service)
    running = service == "active"
    saved_off = False

    if running:
        try:
            rcon.command("save-off", paths)
            saved_off = True
            rcon.command("save-all flush", paths)
        except rcon.RconError as exc:
            raise failed(
                "the server is running but RCON did not answer; "
                "refusing an inconsistent backup: %s" % exc
            ) from exc
        time.sleep(2)

    try:
        proc = run(
            ["tar", "czf", str(archive), "-C", str(paths.mc), "world"],
            timeout=6 * 3600,
        )
        if proc.returncode != 0:
            raise failed("tar failed: %s" % (proc.stderr or proc.stdout).strip()[:200])
    except subprocess.TimeoutExpired as exc:
        raise failed("tar did not finish within the time limit") from exc
    finally:
        if saved_off:
            rcon.quiet_command("save-on", paths)

    if verify:
        proc = subprocess.run(
            ["tar", "tzf", str(archive)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
            text=True,
            timeout=6 * 3600,
        )
        if proc.returncode != 0:
            raise failed("archive verification failed: %s"
                         % (proc.stderr or "").strip()[:200])

    size = archive.stat().st_size
    manifest = {
        "id": archive.name[:-len(".tar.gz")],
        "file": archive.name,
        "size": size,
        "size_human": _size_gb(size),
        "created": now_iso(),
        "season": season.get("label"),
        "phase": (state.get("phase") if state else None),
        "label": base,
        "duration_seconds": int(time.time() - started),
        "online": running,
    }
    Path(_sidecar(archive)).write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )

    return {
        "id": manifest["id"],
        "file": str(archive),
        "size": size,
        "manifest": str(_sidecar(archive)),
        "season": manifest["season"],
        "phase": manifest["phase"],
    }


def list_backups(paths: Paths = PATHS) -> list:
    entries = []
    try:
        archives = list(paths.world_backups.glob("*.tar.gz"))
    except OSError:
        archives = []

    for archive in archives:
        try:
            stat = archive.stat()
        except OSError:
            continue
        manifest = {}
        sidecar = Path(_sidecar(archive))
        try:
            manifest = json.loads(sidecar.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            manifest = {}
        created = manifest.get("created") or datetime.fromtimestamp(
            stat.st_mtime, timezone.utc
        ).replace(microsecond=0).isoformat()
        entries.append({
            "id": archive.name[:-len(".tar.gz")],
            "file": archive.name,
            "size": stat.st_size,
            "size_human": _size_gb(stat.st_size),
            "created": created,
            "season": manifest.get("season"),
            "phase": manifest.get("phase"),
            "manifest": bool(manifest),
        })
    entries.sort(key=lambda item: item["created"], reverse=True)
    return entries


def _find(paths: Paths, backup_id: str) -> Path:
    name = str(backup_id or "").strip()
    if (
        not name
        or "\x00" in name
        or name != Path(name).name
        or name in (".", "..")
        or name.startswith(".")
    ):
        raise invalid("invalid backup id")
    archive = paths.world_backups / (name + ".tar.gz")
    if archive.is_symlink() or not archive.is_file():
        raise not_found("no such backup: %s" % name)
    return archive


def delete(paths: Paths = PATHS, backup_id: str = "", confirm: str = "") -> dict:
    archive = _find(paths, backup_id)
    if str(confirm or "") != archive.name[:-len(".tar.gz")]:
        raise invalid("confirmation does not match the backup id")
    sidecar = Path(_sidecar(archive))
    try:
        archive.unlink()
        sidecar.unlink(missing_ok=True)
    except OSError as exc:
        raise failed("cannot delete the backup: %s" % exc) from exc
    return {"deleted": archive.name[:-len(".tar.gz")]}


def retention(paths: Paths = PATHS, keep_named=(), keep_last: int = 5,
              apply: bool = False) -> list:
    """Return (and optionally delete) archives beyond the retention policy.

    Named seasons in *keep_named* are never touched. Everything else keeps the
    newest *keep_last* archives.
    """
    entries = list_backups(paths)
    named = [e for e in entries if any(key in e["file"] for key in keep_named)]
    named_ids = {e["id"] for e in named}
    ordinary = [e for e in entries if e["id"] not in named_ids]
    doomed = ordinary[keep_last:] if keep_last >= 0 else []
    if apply:
        for item in doomed:
            try:
                Path(paths.world_backups / item["file"]).unlink()
                Path(_sidecar(paths.world_backups / item["file"])).unlink(
                    missing_ok=True
                )
            except OSError:
                continue
    return [item["id"] for item in doomed]


def disk_usage(paths: Paths = PATHS) -> str:
    try:
        return _size_gb(
            sum(p.stat().st_size for p in paths.world_backups.glob("*.tar.gz"))
        )
    except OSError:
        return "0.0 GiB"


def total_backups(paths: Paths = PATHS) -> int:
    try:
        return len(list(paths.world_backups.glob("*.tar.gz")))
    except OSError:
        return 0
