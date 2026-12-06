"""Filesystem layout and limits.

Every path is derived from a few roots, so tests can point the whole library
at a temporary tree with a handful of environment variables:

    GRAVIS_MC            server root            /opt/minecraft
    GRAVIS_STATE_DIR     state / audit / locks  /var/lib/gravis
    GRAVIS_RUN_DIR       sockets, console log  /run/gravis
    GRAVIS_SITE_PUBLIC   site docroot           /var/www/html/public
    GRAVIS_DB_CONFIG     site PDO config       /etc/gravis/database.php
    GRAVIS_PROPS         server.properties      $GRAVIS_MC/server.properties
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path


def _env(name: str, default: str) -> str:
    value = os.environ.get(name)
    return value if value else default


def _path(name: str, default: str) -> Path:
    return Path(_env(name, default))


MINECRAFT_UNIT = "minecraft"
SERVER_NAME = "Gravis"
SUPERVISOR_EXIT_RESTART = 75

MAX_MOTD = 200
MAX_MESSAGE = 120
MAX_CONSOLE_COMMAND = 256
MAX_CONSOLE_LINES = 1000
DEFAULT_CONSOLE_LINES = 150

# A backup older than this makes preflight warn.
BACKUP_WARN_DAYS = 7

SEASONS_KEEP = ("season0", "season1", "season2")


@dataclass
class Paths:
    mc: Path = field(default_factory=lambda: _path("GRAVIS_MC", "/opt/minecraft"))
    state_dir: Path = field(
        default_factory=lambda: _path("GRAVIS_STATE_DIR", "/var/lib/gravis")
    )
    run_dir: Path = field(
        default_factory=lambda: _path("GRAVIS_RUN_DIR", "/run/gravis")
    )
    site_public: Path = field(
        default_factory=lambda: _path("GRAVIS_SITE_PUBLIC", "/var/www/html/public")
    )
    db_config: Path = field(
        default_factory=lambda: _path("GRAVIS_DB_CONFIG", "/etc/gravis/database.php")
    )
    www_uid: int = field(default_factory=lambda: int(_env("GRAVIS_WWW_UID", "33")))
    www_gid: int = field(default_factory=lambda: int(_env("GRAVIS_WWW_GID", "33")))
    owner_name: str = field(default_factory=lambda: _env("GRAVIS_OWNER", "GFix0"))

    # -- minecraft server -------------------------------------------------
    @property
    def props(self) -> Path:
        return _path("GRAVIS_PROPS", str(self.mc / "server.properties"))

    @property
    def whitelist(self) -> Path:
        return self.mc / "whitelist.json"

    @property
    def ops_json(self) -> Path:
        return self.mc / "ops.json"

    @property
    def world(self) -> Path:
        return self.mc / "world"

    @property
    def user_cache(self) -> Path:
        return self.mc / "usercache.json"

    @property
    def mods(self) -> Path:
        return self.mc / "mods"

    @property
    def game_config(self) -> Path:
        return self.mc / "config" / "gravis.json"

    @property
    def grimac(self) -> Path:
        return self.mc / "config" / "GrimAC"

    @property
    def logs(self) -> Path:
        return self.mc / "logs"

    @property
    def latest_log(self) -> Path:
        return self.logs / "latest.log"

    @property
    def backups(self) -> Path:
        return self.mc / "backups"

    @property
    def world_backups(self) -> Path:
        return self.backups / "worlds"

    @property
    def rcon_script(self) -> Path:
        return self.mc / "scripts" / "rcon.py"

    # -- control plane ----------------------------------------------------
    @property
    def state_file(self) -> Path:
        return self.state_dir / "state.json"

    @property
    def lock_file(self) -> Path:
        return self.state_dir / "gravis.lock"

    @property
    def audit_log(self) -> Path:
        return self.state_dir / "audit.log"

    @property
    def daemon_log(self) -> Path:
        return self.state_dir / "gravisd.log"

    @property
    def control_socket(self) -> Path:
        return self.run_dir / "control.sock"

    @property
    def console_socket(self) -> Path:
        return self.run_dir / "console.sock"

    @property
    def console_log(self) -> Path:
        return self.run_dir / "console.log"

    @property
    def supervisor_state(self) -> Path:
        return self.run_dir / "supervisor.json"

    # -- site -------------------------------------------------------------
    @property
    def season_json(self) -> Path:
        return self.site_public / "season.json"


PATHS = Paths()
