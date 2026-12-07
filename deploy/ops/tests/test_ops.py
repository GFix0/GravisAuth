"""Unit tests for the Gravis control plane.

Run from ``deploy/ops``:

    PYTHONPATH=. python3 -m unittest discover -s tests -v
"""

from __future__ import annotations

import json
import os
import socket
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from gravislib import actions, audit, backups, chunky, console, fsutil, health, props
from gravislib import state as state_mod
from gravislib import whitelist
from gravislib.paths import Paths


def make_paths(root: Path) -> Paths:
    paths = Paths(
        mc=root / "mc",
        state_dir=root / "state",
        run_dir=root / "run",
        site_public=root / "public",
        db_config=root / "database.php",
        www_uid=os.getuid() if hasattr(os, "getuid") else 0,
        www_gid=os.getgid() if hasattr(os, "getgid") else 0,
        owner_name="GFix0",
    )
    for folder in (paths.mc, paths.state_dir, paths.run_dir, paths.site_public,
                   paths.mods, paths.world, paths.world_backups):
        folder.mkdir(parents=True, exist_ok=True)
    (paths.world / "level.dat").write_bytes(b"level")
    (paths.world / "region").mkdir(exist_ok=True)
    (paths.world / "region" / "r.0.0.mca").write_bytes(b"chunk" * 100)
    (paths.mods / "gravis-1.5.9.jar").write_bytes(b"jar")
    paths.props.write_text(
        "# managed by tests\n"
        "motd=old\n"
        "white-list=false\n"
        "enforce-whitelist=false\n"
        "online-mode=true\n",
        encoding="utf-8",
    )
    paths.whitelist.write_text("[]\n", encoding="utf-8")
    return paths


class StateTests(unittest.TestCase):
    def test_default_state_is_valid(self):
        normalized = state_mod.validate(state_mod.default_state())
        self.assertEqual(normalized["phase"], "closed")
        self.assertEqual(normalized["whitelist"], "none")

    def test_bad_phase_rejected(self):
        state = state_mod.default_state()
        state["phase"] = "opened"
        with self.assertRaises(fsutil.StateError):
            state_mod.validate(state)

    def test_control_chars_in_motd_rejected(self):
        state = state_mod.default_state()
        state["motd"]["open"] = "hello\x00world"
        with self.assertRaises(fsutil.StateError):
            state_mod.validate(state)

    def test_roundtrip_and_corrupt(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            state = state_mod.default_state()
            state["phase"] = "pregen"
            state["whitelist"] = "none"
            state_mod.save(state, paths)
            self.assertEqual(state_mod.load(paths)["phase"], "pregen")

            paths.state_file.write_text("{not json", encoding="utf-8")
            loaded, error = state_mod.load_safe(paths)
            self.assertIsNotNone(error)
            self.assertEqual(loaded["phase"], "closed")


class PropsTests(unittest.TestCase):
    def test_edits_only_named_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            props.enforce_whitelist(paths.props)
            props.write_motd(paths.props, "§6Gravis\\n§5Season I")
            text = paths.props.read_text(encoding="utf-8")
            self.assertIn("# managed by tests", text)
            self.assertIn("online-mode=true", text)
            self.assertIn("white-list=true", text)
            self.assertIn("enforce-whitelist=true", text)
            self.assertIn("motd=§6Gravis\\n§5Season I", text)
            self.assertTrue(props.whitelist_flags_ok(paths.props))


class WhitelistTests(unittest.TestCase):
    def test_uuid_formula(self):
        name, expected = whitelist.UUID_SELF_TEST
        self.assertEqual(whitelist.uuid_v5(2), expected)

    def test_build_all(self):
        rows = [(1, "Alice"), (2, "bob"), (3, "Alice"), (4, "bad name!")]
        entries, skipped = whitelist.build_all(rows)
        self.assertEqual([e["name"] for e in entries], ["Alice", "bob"])
        self.assertEqual(len(skipped), 2)

    def test_modes(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            paths.game_config.parent.mkdir(parents=True, exist_ok=True)
            paths.game_config.write_text('{"owner": "GFix0"}', encoding="utf-8")

            def rows(paths=None, staff=False):
                if staff:
                    return [(7, "Mod")]
                return [(1, "Alice"), (2, "GFix0")]

            with mock.patch.object(whitelist, "site_rows", side_effect=rows):
                all_entries, _ = whitelist.entries_for("all", paths)
                staff_entries, _ = whitelist.entries_for("staff", paths)
                none_entries, _ = whitelist.entries_for("none", paths)
            self.assertEqual(len(all_entries), 2)
            self.assertEqual(
                [e["name"] for e in staff_entries], ["GFix0", "Mod"])
            self.assertEqual(none_entries, [])

    def test_empty_all_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch.object(whitelist, "site_rows", return_value=[]):
                with self.assertRaises(whitelist.WhitelistError):
                    whitelist.entries_for("all", paths)


class ApplyTests(unittest.TestCase):
    def test_apply_writes_derived_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            state = state_mod.default_state()
            state["phase"] = "maintenance"
            state["whitelist"] = "none"
            entries, _ = actions._apply(paths, state)
            self.assertEqual(entries, [])
            self.assertEqual(json.loads(paths.whitelist.read_text()), [])
            self.assertTrue(props.whitelist_flags_ok(paths.props))
            self.assertEqual(
                props.active_motd(paths.props), state["motd"]["maintenance"])
            season = json.loads(paths.season_json.read_text())
            self.assertEqual(season["phase"], "maintenance")
            self.assertEqual(state_mod.load(paths)["phase"], "maintenance")

    def test_open_all_disables_vanilla_whitelist(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            state = state_mod.default_state()
            state["phase"] = "open"
            state["whitelist"] = "all"
            with mock.patch.object(
                    whitelist, "site_rows", return_value=[(1, "Alice")]):
                actions._apply(paths, state)
            self.assertTrue(props.whitelist_flags_ok(paths.props, expected=False))
            self.assertFalse(props.whitelist_flags_ok(paths.props, expected=True))


class BackupTests(unittest.TestCase):
    def test_create_list_delete(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            state = state_mod.default_state()
            with mock.patch("gravislib.systemd.is_active", return_value="inactive"):
                created = backups.create(paths, state, label="Season I", verify=True)
                listing = backups.list_backups(paths)
            self.assertEqual(len(listing), 1)
            self.assertTrue(Path(created["file"]).is_file())
            self.assertEqual(listing[0]["season"], "Season I")

            with self.assertRaises(Exception):
                backups.delete(paths, created["id"], "wrong")
            backups.delete(paths, created["id"], created["id"])
            self.assertEqual(backups.list_backups(paths), [])

    def test_online_backup_refuses_without_rcon(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            state = state_mod.default_state()
            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch("gravislib.rcon.command",
                            side_effect=backups.rcon.RconError("down")):
                with self.assertRaises(Exception) as ctx:
                    backups.create(paths, state, verify=False)
            self.assertIn("RCON", str(ctx.exception))
            self.assertEqual(backups.list_backups(paths), [])

    def test_delete_rejects_traversal(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            for bad in ("../world", "/etc/passwd", "..", ".hidden"):
                with self.assertRaises(Exception):
                    backups.delete(paths, bad, bad)


class ConsoleTests(unittest.TestCase):
    def test_clean_command(self):
        self.assertEqual(console.clean_command("/say hi\x00there"), "say hi there")
        with self.assertRaises(console.ConsoleError):
            console.clean_command("   ")
        with self.assertRaises(console.ConsoleError):
            console.clean_command("x" * 300)


class ChunkyTests(unittest.TestCase):
    def test_parse_running(self):
        text = ("Task running for minecraft:overworld, center: 0, 0, "
                "radius: 10000, progress: 42.5%, rate: 120 chunks/s, "
                "eta: 1h 2m")
        data = chunky.parse(text)
        self.assertTrue(data["running"])
        self.assertEqual(data["progress"], 42.5)
        self.assertEqual(data["radius"], 10000)
        self.assertEqual(data["center"], [0, 0])
        self.assertEqual(data["eta"], "1h 2m")

    def test_parse_not_running(self):
        self.assertFalse(chunky.parse("Chunky is not running")["running"])

    def test_parse_no_tasks_running(self):
        self.assertFalse(chunky.parse(
            "[Chunky] No tasks running.")["running"])

    def test_parse_cancelled(self):
        self.assertFalse(chunky.parse(
            "[Chunky] Task cancelled.")["running"])

    def test_parse_live_format(self):
        text = ("[Chunky] Task running for minecraft:overworld. "
                "Processed: 216697 chunks (13.85%), ETA: 20:34:49, "
                "Rate: 18.2 cps, Current: -164, 254")
        data = chunky.parse(text)
        self.assertTrue(data["running"])
        self.assertEqual(data["progress"], 13.85)
        self.assertEqual(data["eta"], "20:34:49")
        self.assertEqual(data["rate"], "18.2 cps")


class LockTests(unittest.TestCase):
    def test_second_lock_is_busy(self):
        with tempfile.TemporaryDirectory() as tmp:
            lock_path = Path(tmp) / "test.lock"
            first = fsutil.FileLock(lock_path).acquire()
            try:
                with self.assertRaises(fsutil.Busy):
                    fsutil.FileLock(lock_path).acquire()
            finally:
                first.release()


class AuditTests(unittest.TestCase):
    def test_record_line(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            audit.record("status", True, paths, peer_uid=0)
            line = paths.audit_log.read_text(encoding="utf-8").strip()
            entry = json.loads(line)
            self.assertEqual(entry["action"], "status")
            self.assertTrue(entry["ok"])


class DaemonTests(unittest.TestCase):
    def test_socket_status_and_unknown_action(self):
        from gravislib import client, daemon

        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            sock = paths.control_socket
            server = daemon.ControlServer(str(sock), daemon.Handler, paths)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                data = client.request("status", {}, paths, timeout=10)
                self.assertIn("phase", data)
                self.assertEqual(data["phase"], "closed")
                with self.assertRaises(client.ClientError) as ctx:
                    client.request("nope", {}, paths, timeout=10)
                self.assertEqual(ctx.exception.code, "invalid")
            finally:
                server.shutdown()
                server.server_close()
                try:
                    sock.unlink()
                except OSError:
                    pass


class GuardTests(unittest.TestCase):
    def test_wipe_requires_confirm(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with self.assertRaises(Exception):
                actions.wipe({"confirm": "wipe", "backup": True}, paths)
            with self.assertRaises(Exception):
                actions.wipe({"confirm": "WIPE"}, paths)

    def test_wipe_refuses_when_players_cannot_be_verified(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch.object(health, "players", return_value=None):
                with self.assertRaises(Exception) as ctx:
                    actions.wipe({"confirm": "WIPE", "backup": True}, paths)
            self.assertIn("RCON", str(ctx.exception))

    def test_wipe_rolls_the_world_back_when_start_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            archive = {"file": str(paths.world_backups / "pre-wipe.tar.gz")}

            with mock.patch("gravislib.systemd.is_active",
                            return_value="inactive"), \
                 mock.patch.object(actions.chunky, "status",
                                   return_value={"running": False,
                                                 "progress": None}), \
                 mock.patch.object(backups, "create", return_value=archive), \
                 mock.patch.object(actions, "_service_start",
                                   side_effect=actions.failed("boom")):
                with self.assertRaises(Exception) as ctx:
                    actions.wipe({"confirm": "WIPE", "backup": True}, paths)

            self.assertIn("boom", str(ctx.exception))
            self.assertTrue((paths.world / "level.dat").is_file())
            self.assertEqual(list(paths.mc.glob("world-old-*")), [])
            self.assertEqual(state_mod.load(paths)["phase"], "closed")


class ActionFlowTests(unittest.TestCase):
    def _rows(self, paths=None, staff=False):
        if staff:
            return [(7, "Mod")]
        return [(1, "Alice"), (2, "GFix0")]

    def test_player_actions(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch.object(health, "players",
                                   return_value=(1, 64, ["Alice"])), \
                 mock.patch.object(actions.rcon, "command",
                                   return_value="Kicked Alice"):
                kicked = actions.player_kick(
                    {"name": "Alice", "reason": "afk"}, paths)
                self.assertEqual(kicked["name"], "Alice")
                self.assertIn("Kicked", kicked["output"])

            with mock.patch.object(actions.rcon, "command", return_value="ok"):
                self.assertEqual(
                    actions.player_op({"name": "Alice"}, paths)["name"],
                    "Alice")
                self.assertEqual(
                    actions.player_deop({"name": "Alice"}, paths)["name"],
                    "Alice")

            with self.assertRaises(Exception):
                actions.player_op({"name": "bad name!"}, paths)

    def test_start_and_stop(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch("gravislib.systemd.is_active",
                            return_value="inactive"), \
                 mock.patch.object(actions.systemd, "start",
                                   return_value=mock.Mock(returncode=0)), \
                 mock.patch.object(actions, "_wait_rcon", return_value=True), \
                 mock.patch.object(health, "players", return_value=(0, 64, [])):
                started = actions.start_server({}, paths)
            self.assertTrue(started["started"])

            with mock.patch("gravislib.systemd.is_active",
                            return_value="active"), \
                 mock.patch.object(actions.systemd, "stop",
                                   return_value=mock.Mock(returncode=0)), \
                 mock.patch.object(actions.systemd, "wait_inactive",
                                   return_value="inactive"):
                stopped = actions.stop_server({}, paths)
            self.assertTrue(stopped["stopped"])
            self.assertEqual(stopped["service"], "inactive")

    def test_open_unlocks_without_restart_or_motd(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            paths.game_config.parent.mkdir(parents=True, exist_ok=True)
            paths.game_config.write_text('{"owner": "GFix0"}', encoding="utf-8")
            before = props.active_motd(paths.props)

            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch.object(actions, "_announce"), \
                 mock.patch.object(whitelist, "site_rows", side_effect=self._rows), \
                 mock.patch.object(health, "players", return_value=(0, 64, [])):
                result = actions.open_server({"message": "hi"}, paths)

            self.assertFalse(result["restarted"])
            self.assertFalse(result["started"])
            self.assertEqual(result["whitelist"], 2)
            state = state_mod.load(paths)
            self.assertEqual(state["phase"], "open")
            self.assertEqual(state["whitelist"], "all")
            self.assertEqual(props.active_motd(paths.props), before)
            self.assertFalse(props.whitelist_flags_ok(paths.props, expected=True))
            names = [e["name"] for e in json.loads(paths.whitelist.read_text())]
            self.assertEqual(names, ["Alice", "GFix0"])

    def test_maintenance_installs_staff_and_motd(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            paths.game_config.parent.mkdir(parents=True, exist_ok=True)
            paths.game_config.write_text('{"owner": "GFix0"}', encoding="utf-8")

            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch.object(actions, "_countdown"), \
                 mock.patch.object(actions.rcon, "quiet_command", return_value=""), \
                 mock.patch.object(whitelist, "site_rows", side_effect=self._rows), \
                 mock.patch.object(health, "players",
                                   return_value=(2, 64, ["Mod", "Alice"])):
                result = actions.maintenance({"countdown": 0}, paths)

            state = state_mod.load(paths)
            self.assertEqual(state["phase"], "maintenance")
            self.assertEqual(state["whitelist"], "staff")
            self.assertEqual(result["kicked"], ["Alice"])
            names = [e["name"] for e in json.loads(paths.whitelist.read_text())]
            self.assertEqual(names, ["GFix0", "Mod"])
            self.assertEqual(
                props.active_motd(paths.props), state["motd"]["maintenance"])

    def test_close_empties_and_stops(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch.object(actions, "_countdown"), \
                 mock.patch.object(actions.systemd, "stop",
                                   return_value=mock.Mock(returncode=0)), \
                 mock.patch.object(actions.systemd, "wait_inactive",
                                   return_value="inactive"):
                result = actions.close({"countdown": 0}, paths)

            self.assertEqual(result["service"], "inactive")
            state = state_mod.load(paths)
            self.assertEqual(state["phase"], "closed")
            self.assertEqual(state["whitelist"], "none")
            self.assertEqual(json.loads(paths.whitelist.read_text()), [])
            self.assertEqual(
                props.active_motd(paths.props), state["motd"]["closed"])

    def test_restart_parses_countdown_without_mocking_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch.object(actions.rcon, "quiet_command", return_value=""), \
                 mock.patch.object(actions.systemd, "restart",
                                   return_value=mock.Mock(returncode=0)), \
                 mock.patch.object(actions, "_wait_rcon", return_value=True):
                result = actions.restart({"countdown": 0}, paths)

            self.assertEqual(result["service"], "active")

    def test_season_opens_and_restarts(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = make_paths(Path(tmp))
            with mock.patch("gravislib.systemd.is_active", return_value="active"), \
                 mock.patch.object(actions.systemd, "restart",
                                   return_value=mock.Mock(returncode=0)), \
                 mock.patch.object(actions, "_countdown"), \
                 mock.patch.object(actions, "_wait_rcon", return_value=True), \
                 mock.patch.object(actions.health, "preflight",
                                   return_value={"ok": True, "checks": []}), \
                 mock.patch.object(whitelist, "site_rows", side_effect=self._rows):
                result = actions.season_start(
                    {"countdown": 0, "label": "Season II", "number": 2}, paths)

            state = state_mod.load(paths)
            self.assertEqual(state["phase"], "open")
            self.assertEqual(state["whitelist"], "all")
            self.assertEqual(state["season"]["number"], 2)
            self.assertEqual(state["season"]["label"], "Season II")
            self.assertIsNotNone(state["season"]["opened_at"])
            self.assertEqual(result["whitelist"], 2)
            self.assertEqual(
                props.active_motd(paths.props), state["motd"]["open"])
            season_json = json.loads(paths.season_json.read_text())
            self.assertEqual(season_json["phase"], "open")
            self.assertEqual(season_json["label"], "Season II")


if __name__ == "__main__":
    unittest.main()
