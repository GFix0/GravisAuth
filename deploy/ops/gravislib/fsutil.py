"""Safe file primitives: atomic writes, no-follow reads, advisory locks."""

from __future__ import annotations

import json
import os
import shutil
import tempfile
from pathlib import Path

try:  # POSIX
    import fcntl
except ImportError:  # pragma: no cover - Windows test convenience
    fcntl = None

try:  # Windows test convenience
    import msvcrt
except ImportError:  # pragma: no cover - POSIX
    msvcrt = None


class Busy(RuntimeError):
    """Another action already holds the lock."""


class StateError(RuntimeError):
    """The state file is missing, unreadable or invalid."""


NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)


def ensure_dir(path: Path, mode: int = 0o750) -> Path:
    path = Path(path)
    path.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(path, mode)
    except OSError:
        pass
    return path


def write_atomic(
    path: Path,
    text: str,
    mode: int = 0o644,
    owner=None,
    group=None,
) -> None:
    """Write next to the target and rename over it.

    ``mkstemp`` gives an exclusive random name, so a planted symlink in the
    directory cannot redirect a root write.
    """
    path = Path(path)
    fd, tmp = tempfile.mkstemp(prefix="." + path.name + ".", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(text)
        if owner is not None or group is not None:
            try:
                shutil.chown(tmp, owner, group)
            except (LookupError, PermissionError, OSError, NotImplementedError):
                pass
        os.chmod(tmp, mode)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def read_text_nofollow(path: Path) -> str:
    fd = os.open(path, os.O_RDONLY | NOFOLLOW)
    with os.fdopen(fd, "r", encoding="utf-8") as handle:
        return handle.read()


def read_json_nofollow(path: Path, default=None):
    try:
        return json.loads(read_text_nofollow(path))
    except (OSError, ValueError):
        return default


def write_json(
    path: Path,
    data,
    mode: int = 0o644,
    owner=None,
    group=None,
) -> None:
    write_atomic(
        path,
        json.dumps(data, indent=2, ensure_ascii=False) + "\n",
        mode,
        owner,
        group,
    )


class FileLock:
    """Exclusive advisory lock around one control action.

    Non-blocking by default: a second action gets :class:`Busy` instead of
    queueing forever behind a restart.
    """

    def __init__(self, path: Path, blocking: bool = False):
        self.path = Path(path)
        self.blocking = blocking
        self._fd = None

    def acquire(self, blocking=None) -> "FileLock":
        if blocking is None:
            blocking = self.blocking
        fd = os.open(
            self.path,
            os.O_RDWR | os.O_CREAT | NOFOLLOW,
            0o600,
        )
        try:
            if fcntl is not None:
                flags = fcntl.LOCK_EX | (0 if blocking else fcntl.LOCK_NB)
                fcntl.flock(fd, flags)
            elif msvcrt is not None:  # pragma: no cover - Windows
                os.lseek(fd, 0, os.SEEK_SET)
                msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
            self._fd = fd
            return self
        except OSError as exc:
            os.close(fd)
            if exc.errno in (11, 13, 35) or getattr(exc, "winerror", 0) == 33:
                raise Busy("another action is already running") from exc
            raise

    def release(self) -> None:
        if self._fd is None:
            return
        try:
            if fcntl is not None:
                fcntl.flock(self._fd, fcntl.LOCK_UN)
            elif msvcrt is not None:  # pragma: no cover - Windows
                os.lseek(self._fd, 0, os.SEEK_SET)
                msvcrt.locking(self._fd, msvcrt.LK_UNLCK, 1)
        finally:
            os.close(self._fd)
            self._fd = None

    def __enter__(self) -> "FileLock":
        return self.acquire(self.blocking)

    def __exit__(self, *exc) -> None:
        self.release()
