# Gravis ops

All server-side operations live here now. The copies on the host are installed
from this repository; never edit `/opt/minecraft/scripts` as the source of truth.

## Current files (transitional)

These are the scripts that were previously only on the server:

- `stop.sh` — RCON `/stop`, waits for the unit to go inactive.
- `restart.sh` — RCON `/restart`, waits for RCON to answer again.
- `wipe-season.sh` — root-only: stop, archive, move the world, reset GrimAC and
  the user cache, install the lockdown whitelist, start. Kept as the emergency
  path until `gravisctl wipe` is live.
- `opening.sh` — legacy whitelist builder (site DB → UUID v5), MOTD, restart.
  Superseded by `gravis-open`; kept for reference until the daemon lands.
- `rcon.py` — tiny RCON client used by the scripts.

`gravis-open`, its unit, its sudoers rule and its installer live one level up
in `deploy/`.

## Target

The transitional scripts above are replaced by one control plane:

- `gravisd` — local daemon on `/run/gravis/control.sock`, JSON actions, state in
  `/var/lib/gravis/state.json`, whitelist/MOTD/season enforcement, backups,
  systemd, console proxy.
- `gravisctl` — CLI client for the same socket; `console` attaches to the real
  PTY console.
- `gravis-supervisor` — the minecraft unit's ExecStart; Java under a PTY,
  `/run/gravis/console.sock`, exit-code propagation (75 = restart).
- One `install-ops.sh` that places the units, the socket dir, the state dir and
  the CLI. Nothing is hand-copied.

Contract: `docs/API.md` and `docs/REWORK.md` in the site repository.

## Rules

- Root-owned installed files; the helper/daemon must not be writable by
  `www-data` or `admin`.
- The whitelist is only real when `white-list=true` and
  `enforce-whitelist=true`. Every mode transition must enforce both.
- Wipes require a backup, no online players, no running Chunky and a typed
  confirmation. The CLI and the web panel both go through the same action.
- The site talks to `gravisd` over the Unix socket; it never runs `sudo`/`exec`.

## Live note

The server is currently closed and pregenerating (Chunky, Season I). Do not
deploy daemon/supervisor changes until the pregen is finished, or pause it with
`chunky pause` and resume with `chunky continue` after the cutover.
