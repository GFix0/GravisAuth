"""PTY supervisor integration test (POSIX only).

Starts the real ``gravis-supervisor`` with a bash child and drives the console
socket, including the restart exit code.
"""

from __future__ import annotations

import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
SUPERVISOR = HERE / "gravis-supervisor"


def _request(path: Path, payload: dict, timeout: float = 2.0):
    sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        sock.connect(str(path))
        sock.sendall((json.dumps(payload) + "\n").encode("utf-8"))
        sock.shutdown(socket.SHUT_WR)
        raw = b""
        while True:
            chunk = sock.recv(65536)
            if not chunk:
                break
            raw += chunk
        return json.loads(raw.decode("utf-8"))
    finally:
        sock.close()


def _read_until(socket_path: Path, needle: str, cursor=None, seconds: float = 10.0):
    deadline = time.time() + seconds
    text = ""
    while time.time() < deadline:
        data = _request(socket_path, {"op": "read", "lines": 200, "since": cursor})
        if data.get("ok"):
            lines = data["data"]["lines"]
            cursor = data["data"].get("cursor", cursor)
            text += "\n".join(lines)
            if needle in text:
                return text, cursor
        time.sleep(0.1)
    raise AssertionError("did not see %r in console output:\n%s" % (needle, text))


@unittest.skipUnless(hasattr(os, "getuid"), "POSIX PTY test")
class SupervisorTests(unittest.TestCase):
    def _start(self, tmp: Path, child: list):
        run_dir = tmp / "run"
        mc = tmp / "mc"
        run_dir.mkdir()
        mc.mkdir()
        env = dict(os.environ)
        env["GRAVIS_RUN_DIR"] = str(run_dir)
        env["GRAVIS_MC"] = str(mc)
        proc = subprocess.Popen(
            [sys.executable, str(SUPERVISOR), "--"] + child,
            cwd=str(mc),
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )
        sock = run_dir / "console.sock"
        deadline = time.time() + 10
        while time.time() < deadline and not sock.exists():
            if proc.poll() is not None:
                raise AssertionError("supervisor exited early:\n" + proc.stdout.read())
            time.sleep(0.05)
        self.assertTrue(sock.exists(), "console socket was not created")
        time.sleep(0.2)
        if proc.poll() is not None:
            raise AssertionError(
                "supervisor exited early (%s):\n%s"
                % (proc.returncode, proc.stdout.read())
            )
        return proc, sock

    def test_console_read_write_and_exit(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            proc, sock = self._start(
                root, ["bash", "-c", "echo boot; read line; echo got:$line; sleep 1"]
            )
            try:
                _read_until(sock, "boot")
                sent = _request(sock, {"op": "write", "command": "hello"})
                self.assertTrue(sent["ok"], sent)
                _read_until(sock, "got:hello")
                self.assertEqual(proc.wait(timeout=10), 0)
            finally:
                if proc.poll() is None:
                    proc.kill()
                proc.wait(timeout=10)
                if proc.stdout:
                    proc.stdout.close()

    def test_restart_requests_exit_75(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            proc, sock = self._start(
                root, ["bash", "-c", "echo boot; read line; exit 0"]
            )
            try:
                _read_until(sock, "boot")
                _request(sock, {"op": "write", "command": "restart"})
                self.assertEqual(proc.wait(timeout=10), 75)
            finally:
                if proc.poll() is None:
                    proc.kill()
                proc.wait(timeout=10)
                if proc.stdout:
                    proc.stdout.close()

    def test_stop_after_restart_wins(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            proc, sock = self._start(
                root, ["bash", "-c", "echo boot; read a; read b; exit 0"]
            )
            try:
                _read_until(sock, "boot")
                _request(sock, {"op": "write", "command": "restart"})
                _request(sock, {"op": "write", "command": "stop"})
                self.assertEqual(proc.wait(timeout=10), 0)
            finally:
                if proc.poll() is None:
                    proc.kill()
                proc.wait(timeout=10)
                if proc.stdout:
                    proc.stdout.close()


if __name__ == "__main__":
    unittest.main()
