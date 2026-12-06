"""Minimal RCON client (fallback and query path).

The real console is the PTY supervisor; RCON is only used when the supervisor
is not running, or for quick queries that already have an RCON answer.
"""

from __future__ import annotations

import socket
import struct
import time

from .paths import PATHS, Paths
from .props import read_props

QUIET_SECONDS = 2.0
MAX_TOTAL = 10.0


class RconError(RuntimeError):
    pass


def _packet(rid: int, ptype: int, body: str) -> bytes:
    payload = struct.pack("<ii", rid, ptype) + body.encode() + b"\x00\x00"
    return struct.pack("<i", len(payload)) + payload


def _read_one(sock):
    head = sock.recv(4)
    if len(head) < 4:
        return None
    length = struct.unpack("<i", head)[0]
    if length < 8 or length > 1_000_000:
        return None
    data = b""
    while len(data) < length:
        chunk = sock.recv(length - len(data))
        if not chunk:
            break
        data += chunk
    if len(data) < 8:
        return None
    return struct.unpack("<ii", data[:8]) + (data[8:-2].decode(errors="replace"),)


def command(text: str, paths: Paths = PATHS, timeout: int = 15) -> str:
    props = read_props(paths.props)
    password = props.get("rcon.password", "")
    try:
        port = int(props.get("rcon.port", "25575"))
    except ValueError:
        port = 25575
    if not password:
        raise RconError("rcon is not configured")

    try:
        sock = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    except OSError as exc:
        raise RconError("rcon is not answering: %s" % exc) from exc

    try:
        sock.sendall(_packet(1, 3, password))
        auth = _read_one(sock)
        if not auth or auth[0] == -1:
            raise RconError("rcon authentication failed")
        sock.sendall(_packet(2, 2, text))

        out = []
        deadline = time.time() + MAX_TOTAL
        while time.time() < deadline:
            sock.settimeout(QUIET_SECONDS)
            try:
                response = _read_one(sock)
            except socket.timeout:
                break
            if response is None:
                break
            if response[2]:
                out.append(response[2])
        return "\n".join(out).rstrip()
    finally:
        sock.close()


def quiet_command(text: str, paths: Paths = PATHS) -> str:
    """Like :func:`command` but returns ``""`` instead of raising."""
    try:
        return command(text, paths)
    except (RconError, OSError):
        return ""
