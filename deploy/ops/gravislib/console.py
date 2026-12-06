"""Console access: talk to the PTY supervisor, fall back to the log tail."""

from __future__ import annotations

import json
import re
import socket
import time

from . import rcon
from .paths import DEFAULT_CONSOLE_LINES, MAX_CONSOLE_COMMAND, MAX_CONSOLE_LINES
from .paths import PATHS, Paths

ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
CONTROL_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")


class ConsoleError(RuntimeError):
    pass


def _request(paths: Paths, payload: dict, timeout: float = 3.0):
    if not paths.console_socket.exists():
        return None
    deadline = time.time() + timeout
    sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        sock.connect(str(paths.console_socket))
        sock.sendall((json.dumps(payload) + "\n").encode("utf-8"))
        sock.shutdown(socket.SHUT_WR)
        chunks = []
        while True:
            remaining = deadline - time.time()
            if remaining <= 0:
                break
            sock.settimeout(remaining)
            chunk = sock.recv(65536)
            if not chunk:
                break
            chunks.append(chunk)
        raw = b"".join(chunks).decode("utf-8", "replace").strip()
        if not raw:
            return None
        return json.loads(raw)
    except (OSError, ValueError):
        return None
    finally:
        sock.close()


def tail_log(paths: Paths, lines: int) -> list:
    source = paths.latest_log
    if paths.console_log.exists():
        try:
            if (not source.exists()
                    or paths.console_log.stat().st_mtime
                    >= source.stat().st_mtime):
                source = paths.console_log
        except OSError:
            source = paths.latest_log
    try:
        size = source.stat().st_size
        with open(source, "rb") as handle:
            handle.seek(max(0, size - 400_000))
            text = handle.read().decode("utf-8", "replace")
    except OSError:
        return []
    return [ANSI_RE.sub("", line) for line in text.splitlines()[-lines:]]


def read(paths: Paths = PATHS, lines: int = DEFAULT_CONSOLE_LINES, since=None) -> dict:
    lines = max(1, min(int(lines), MAX_CONSOLE_LINES))
    response = _request(paths, {"op": "read", "lines": lines, "since": since})
    if response and response.get("ok"):
        data = response.get("data") or {}
        data["source"] = "supervisor"
        return data
    tail = tail_log(paths, lines)
    return {
        "lines": tail,
        "cursor": None,
        "running": None,
        "source": "log",
    }


def clean_command(command) -> str:
    text = CONTROL_RE.sub(" ", str(command or "")).strip()
    if text.startswith("/"):
        text = text[1:].lstrip()
    text = re.sub(r"\s+", " ", text)
    if not text:
        raise ConsoleError("empty console command")
    if len(text) > MAX_CONSOLE_COMMAND:
        raise ConsoleError("console command is longer than %d characters"
                           % MAX_CONSOLE_COMMAND)
    return text


def send(paths: Paths = PATHS, command: str = "") -> dict:
    try:
        text = clean_command(command)
    except ConsoleError as exc:
        from .errors import invalid

        raise invalid(str(exc)) from exc

    response = _request(paths, {"op": "write", "command": text}, timeout=5.0)
    if response and response.get("ok"):
        output = ""
        status = _request(paths, {"op": "status"}, timeout=3.0)
        if status and status.get("ok"):
            cursor = (status.get("data") or {}).get("cursor")
            if cursor is not None:
                time.sleep(0.4)
                new = _request(
                    paths,
                    {"op": "read", "lines": 200, "since": cursor},
                    timeout=3.0,
                )
                if new and new.get("ok"):
                    lines = (new.get("data") or {}).get("lines") or []
                    output = "\n".join(lines)[-8000:]
        return {
            "command": text,
            "output": output,
            "transport": "supervisor",
            "wrote": True,
        }

    output = rcon.quiet_command(text, paths)
    if not output:
        from .errors import unavailable

        raise unavailable("console supervisor is not running and rcon did not answer")
    return {
        "command": text,
        "output": output[-8000:],
        "transport": "rcon",
        "wrote": True,
    }


def status(paths: Paths = PATHS) -> dict:
    response = _request(paths, {"op": "status"})
    if response and response.get("ok"):
        return response.get("data") or {}
    return {"available": False}
