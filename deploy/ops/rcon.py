#!/usr/bin/env python3
"""Tiny RCON client for the Gravis scripts.

Reads the password from server.properties at run time and never prints it.
LuckPerms answers asynchronously and returns nothing over RCON on Fabric, so
this collects every response packet and keeps reading until the socket is quiet.
"""

import socket
import struct
import sys
import time

PROPS = "/opt/minecraft/server.properties"
QUIET_SECONDS = 2.0
MAX_TOTAL = 10.0


def prop(name):
    for line in open(PROPS, encoding="utf-8", errors="replace"):
        if line.startswith(name + "="):
            return line.split("=", 1)[1].strip()
    raise SystemExit("missing " + name)


def packet(rid, ptype, body):
    payload = struct.pack("<ii", rid, ptype) + body.encode() + b"\x00\x00"
    return struct.pack("<i", len(payload)) + payload


def read_one(sock):
    head = sock.recv(4)
    if len(head) < 4:
        return None
    length = struct.unpack("<i", head)[0]
    data = b""
    while len(data) < length:
        chunk = sock.recv(length - len(data))
        if not chunk:
            break
        data += chunk
    if len(data) < 8:
        return None
    return struct.unpack("<ii", data[:8]) + (data[8:-2].decode(errors="replace"),)


def main():
    cmd = " ".join(sys.argv[1:])
    if not cmd:
        raise SystemExit("usage: rcon.py <command>")

    sock = socket.create_connection(("127.0.0.1", int(prop("rcon.port"))), timeout=8)
    sock.sendall(packet(1, 3, prop("rcon.password")))
    auth = read_one(sock)
    if not auth or auth[0] == -1:
        sock.close()
        raise SystemExit("rcon auth failed")

    sock.sendall(packet(2, 2, cmd))

    out = []
    deadline = time.time() + MAX_TOTAL
    while time.time() < deadline:
        sock.settimeout(QUIET_SECONDS)
        try:
            resp = read_one(sock)
        except socket.timeout:
            break
        if resp is None:
            break
        if resp[2]:
            out.append(resp[2])

    sock.close()
    print("\n".join(out).rstrip() if out else "")


if __name__ == "__main__":
    main()
