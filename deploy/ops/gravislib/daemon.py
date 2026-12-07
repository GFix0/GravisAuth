"""``gravisd``: the root control daemon on the local Unix socket.

One JSON request per connection. Peer credentials are checked (root or
www-data), the action must be in the allowlist, mutating actions are serialised
with a file lock, and every attempt is audited.
"""

from __future__ import annotations

import json
import logging
import os
import shutil
import signal
import socket
import socketserver
import struct
import sys
import threading
import time
import traceback
from pathlib import Path

from . import actions, audit, site, state as state_mod
from .errors import ActionError, busy
from .fsutil import Busy, FileLock
from .paths import PATHS, Paths
from .util import die, now_iso

LOG = logging.getLogger("gravisd")
MAX_REQUEST = 1 << 20

LONG_ACTIONS = frozenset({
    "start", "stop",
    "open", "maintenance", "close", "restart", "season.start",
    "backup.create", "wipe",
})
AUDITED = actions.MUTATING | {"console.send"}


class Jobs:
    """Serialises mutating actions and exposes the current/last job."""

    def __init__(self, paths: Paths):
        self.paths = paths
        self._lock = threading.Lock()
        self._job = None
        self._last = None
        self._stopping = False

    def begin_shutdown(self) -> None:
        with self._lock:
            self._stopping = True

    def snapshot(self) -> dict:
        with self._lock:
            job = dict(self._job) if self._job else None
            last = dict(self._last) if self._last else None
        return {"running": bool(job), "current": job, "last": last}

    def busy(self) -> bool:
        with self._lock:
            return self._job is not None

    def submit(self, action: str, data: dict, peer_uid) -> dict:
        with self._lock:
            if self._stopping:
                raise busy("the daemon is shutting down")
            if self._job is not None:
                raise busy()
            self._job = {
                "action": action,
                "started_at": now_iso(),
                "peer": audit.peer_name(peer_uid) if peer_uid is not None else "?",
            }
            job = dict(self._job)
        threading.Thread(
            target=self._run,
            args=(action, data, peer_uid),
            name="gravisd-job",
            daemon=True,
        ).start()
        return {"accepted": True, "action": action, "job": job}

    def run_sync(self, action: str, data: dict, peer_uid):
        if self._stopping and action in actions.MUTATING:
            raise busy("the daemon is shutting down")
        self._enter(action, peer_uid)
        ok, error = False, None
        try:
            result = self._execute(action, data, peer_uid)
            ok = True
            return result
        except ActionError as exc:
            error = str(exc)
            raise
        except Busy as exc:
            error = str(exc)
            raise busy(str(exc)) from exc
        except Exception:
            error = "internal error"
            raise
        finally:
            self._leave(action, ok, error)

    def _enter(self, action, peer_uid):
        with self._lock:
            if self._job is not None:
                raise busy()
            self._job = {
                "action": action,
                "started_at": now_iso(),
                "peer": audit.peer_name(peer_uid) if peer_uid is not None else "?",
            }

    def _leave(self, action, ok, error):
        with self._lock:
            entry = {
                "action": action,
                "ok": ok,
                "finished_at": now_iso(),
            }
            if error:
                entry["error"] = str(error)[:300]
            self._last = entry
            self._job = None

    def _run(self, action: str, data: dict, peer_uid):
        ok, error = False, None
        try:
            self._execute(action, data, peer_uid)
            ok = True
        except ActionError as exc:
            error = str(exc)
        except Busy as exc:
            error = str(exc)
        except Exception as exc:  # noqa: BLE001 - last resort
            error = "internal error: %s" % exc
            LOG.error("action %s failed:\n%s", action, traceback.format_exc())
        finally:
            self._leave(action, ok, error)

    def _execute(self, action: str, data: dict, peer_uid):
        try:
            with state_mod.locked(self.paths):
                try:
                    result = actions.run(action, data, self.paths, source="api")
                except ActionError as exc:
                    if action in AUDITED:
                        audit.record(action, False, self.paths, peer_uid, exc)
                    self._stamp(action, False)
                    raise
                except Busy as exc:
                    if action in AUDITED:
                        audit.record(action, False, self.paths, peer_uid, exc)
                    self._stamp(action, False)
                    raise busy(str(exc)) from exc
                except Exception as exc:
                    if action in AUDITED:
                        audit.record(action, False, self.paths, peer_uid, exc)
                    self._stamp(action, False)
                    raise

                self._stamp(action, True)
                if action in AUDITED:
                    audit.record(action, True, self.paths, peer_uid)
                return result
        except Busy as exc:
            if action in AUDITED:
                audit.record(action, False, self.paths, peer_uid, exc)
            raise busy(str(exc)) from exc

    def _stamp(self, action: str, ok: bool) -> None:
        """Caller holds the state lock (see :meth:`_execute`)."""
        if action not in actions.MUTATING:
            return
        try:
            current = state_mod.load(self.paths)
            state_mod.record_action(current, action, ok)
            state_mod.save(current, self.paths)
        except Exception:  # noqa: BLE001 - never mask the real result
            pass


def _error(request_id, code, message):
    return {
        "id": request_id,
        "ok": False,
        "data": None,
        "error": {"code": code, "message": message},
    }


class Handler(socketserver.StreamRequestHandler):
    server: "ControlServer"

    def _peer(self):
        try:
            raw = self.request.getsockopt(
                socket.SOL_SOCKET, socket.SO_PEERCRED, struct.calcsize("3i")
            )
            pid, uid, gid = struct.unpack("3i", raw)
            return pid, uid, gid
        except (AttributeError, OSError, struct.error):
            return None, None, None

    def _allowed(self, uid, gid) -> bool:
        if uid is None:
            return False
        paths = self.server.paths
        return uid == 0 or uid == paths.www_uid or gid == paths.www_gid

    def _reply(self, payload: dict) -> None:
        blob = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
        try:
            self.wfile.write(blob)
            self.wfile.flush()
        except OSError:
            pass

    def handle(self):
        try:
            self.request.settimeout(10.0)
            line = self.rfile.readline(MAX_REQUEST)
        except OSError:
            return
        if not line:
            return
        try:
            request = json.loads(line.decode("utf-8", "replace"))
        except ValueError:
            self._reply(_error(None, "invalid", "invalid JSON"))
            return

        request_id = str(request.get("id") or "")[:64] or None
        action = str(request.get("action") or "")
        data = request.get("data")
        _pid, uid, gid = self._peer()

        if not self._allowed(uid, gid):
            LOG.warning("denied uid=%s gid=%s action=%s", uid, gid, action)
            audit.record("denied", False, self.server.paths, uid, action)
            self._reply(_error(
                request_id, "forbidden",
                "this socket is only for root and www-data",
            ))
            return

        if not isinstance(data, dict):
            self._reply(_error(request_id, "invalid", "data must be an object"))
            return

        wait = bool(data.pop("wait", False))
        server: ControlServer = self.server
        jobs = server.jobs

        try:
            if action in actions.MUTATING and not wait and action in LONG_ACTIONS:
                result = jobs.submit(action, data, uid)
            elif action in actions.MUTATING:
                result = jobs.run_sync(action, data, uid)
            else:
                result = actions.run(action, data, server.paths, source="api")
                if action in ("status", "preflight"):
                    result = dict(result)
                    result["job"] = jobs.snapshot()
            self._reply({"id": request_id, "ok": True, "data": result,
                         "error": None})
        except ActionError as exc:
            if action not in actions.MUTATING:
                audit.record(action or "unknown", False,
                             server.paths, uid, exc)
            self._reply(_error(request_id, exc.code, str(exc)))
        except Busy as exc:
            self._reply(_error(request_id, "busy", str(exc)))
        except Exception as exc:  # noqa: BLE001
            LOG.error("action %s crashed:\n%s", action, traceback.format_exc())
            self._reply(_error(request_id, "failed", "internal error"))


class ControlServer(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
    daemon_threads = True

    def __init__(self, address, handler, paths: Paths):
        self.paths = paths
        self.jobs = Jobs(paths)
        super().__init__(address, handler)


def prepare_dirs(paths: Paths) -> None:
    paths.state_dir.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(paths.state_dir, 0o750)
        if os.geteuid() == 0:
            shutil.chown(paths.state_dir, 0, paths.www_gid)
    except (OSError, LookupError, NotImplementedError):
        pass

    paths.run_dir.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(paths.run_dir, 0o775)
        if os.geteuid() == 0:
            try:
                shutil.chown(paths.run_dir, 0, "gravis-console")
            except (LookupError, OSError, NotImplementedError):
                shutil.chown(paths.run_dir, 0, paths.www_gid)
    except (OSError, PermissionError, NotImplementedError):
        pass


def main(argv=None) -> int:
    import argparse

    parser = argparse.ArgumentParser(prog="gravisd")
    parser.add_argument("--run-dir", default=None)
    parser.add_argument("--state-dir", default=None)
    parser.add_argument("--check", action="store_true",
                        help="validate state and exit")
    args = parser.parse_args(argv)

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(message)s",
        stream=sys.stderr,
    )

    paths = PATHS
    if args.run_dir:
        paths.run_dir = Path(args.run_dir)
    if args.state_dir:
        paths.state_dir = Path(args.state_dir)

    if args.check:
        current, error = state_mod.load_safe(paths)
        if error:
            die("state is invalid: %s" % error)
        print("state ok: phase=%s whitelist=%s"
              % (current["phase"], current["whitelist"]))
        return 0

    prepare_dirs(paths)

    try:
        instance_lock = FileLock(paths.state_dir / "gravisd.lock").acquire()
    except Busy:
        die("another gravisd is already running")

    try:
        current, error = state_mod.load_safe(paths)
        if error is None:
            try:
                site.write_season(current, paths)
            except Exception:  # noqa: BLE001 - the site file is best effort
                LOG.warning("cannot write the public season file", exc_info=True)

        socket_path = paths.control_socket
        for suffix in ("", "-lock"):
            try:
                Path(str(socket_path) + suffix).unlink()
            except FileNotFoundError:
                pass
            except OSError:
                pass

        server = ControlServer(str(socket_path), Handler, paths)
        try:
            os.chmod(socket_path, 0o660)
            if os.geteuid() == 0:
                shutil.chown(socket_path, 0, paths.www_gid)
        except (OSError, LookupError, NotImplementedError):
            pass

        LOG.info("listening on %s", socket_path)

        def stop_when_idle():
            while server.jobs.busy():
                time.sleep(0.5)
            server.shutdown()

        def shutdown(signum, frame):  # noqa: ARG001
            LOG.info("signal %s, stopping", signum)
            server.jobs.begin_shutdown()
            target = stop_when_idle if server.jobs.busy() else server.shutdown
            threading.Thread(target=target, daemon=True).start()

        signal.signal(signal.SIGTERM, shutdown)
        signal.signal(signal.SIGINT, shutdown)

        try:
            server.serve_forever(poll_interval=0.5)
        finally:
            server.server_close()
            try:
                socket_path.unlink()
            except OSError:
                pass
    finally:
        instance_lock.release()
    return 0
