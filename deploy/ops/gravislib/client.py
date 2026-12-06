"""Client for the ``gravisd`` control socket."""

from __future__ import annotations

import json
import socket
import uuid

from .errors import ActionError, unavailable

SHORT_ACTIONS = frozenset({"status", "preflight", "console.read", "console.send",
                           "backup.list", "chunky.status"})


class ClientError(RuntimeError):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


def available(paths) -> bool:
    return paths.control_socket.exists()


def request(action: str, data=None, paths=None, timeout=None):
    from .paths import PATHS

    paths = paths or PATHS
    if not paths.control_socket.exists():
        raise unavailable("the control daemon is not running")

    if timeout is None:
        timeout = 30 if action in SHORT_ACTIONS else 900

    payload = {
        "id": uuid.uuid4().hex[:12],
        "action": action,
        "data": dict(data or {}),
    }
    payload["data"].setdefault("wait", True)

    sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        sock.connect(str(paths.control_socket))
        sock.sendall((json.dumps(payload) + "\n").encode("utf-8"))
        sock.shutdown(socket.SHUT_WR)
        chunks = []
        size = 0
        while True:
            chunk = sock.recv(65536)
            if not chunk:
                break
            size += len(chunk)
            if size > 8 * 1024 * 1024:
                raise ClientError("invalid", "response is too large")
            chunks.append(chunk)
    except socket.timeout as exc:
        raise ClientError("timeout", "the daemon did not answer in time") from exc
    except OSError as exc:
        raise ClientError("unavailable", "cannot reach the daemon: %s" % exc) from exc
    finally:
        sock.close()

    raw = b"".join(chunks).decode("utf-8", "replace").strip()
    if not raw:
        raise ClientError("failed", "the daemon closed the connection")
    try:
        response = json.loads(raw)
    except ValueError as exc:
        raise ClientError("failed", "the daemon sent invalid JSON") from exc

    if not response.get("ok"):
        error = response.get("error") or {}
        raise ClientError(
            str(error.get("code") or "failed"),
            str(error.get("message") or "the action failed"),
        )
    return response.get("data")
