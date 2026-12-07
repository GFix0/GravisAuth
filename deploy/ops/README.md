# Gravis ops

All server-side operations live here. The host copies are installed from this
repository by `install-ops.sh`; never edit `/opt/minecraft/scripts` or
`/usr/local/sbin` as the source of truth.

## Control plane

```
Browser -> PHP --+
                 +-- /run/gravis/control.sock -- gravisd (root)
gravisctl -------+        |  /var/lib/gravis/state.json
                          |  backups + manifest, systemd, RCON
                          +-- /run/gravis/console.sock -- gravis-supervisor
                                                             |-- java + PTY
                                                             +-- ring buffer + log
```

- `gravisd` — root daemon. JSON over a Unix socket, peer credentials (root or
  www-data), action allowlist, audit log, one mutating action at a time.
- `gravisctl` — CLI for the same socket. Falls back to running the action
  locally when the daemon is down (mutating actions need root).
- `gravis-give-rods` - console helper that grants orbital-strike rods
  (`sudo gravis-give-rods [-p player] [nuke|stab|cannon ...]`).
- `gravis-supervisor` - the minecraft unit's `ExecStart`. Runs Java under a
  PTY as `minecraft`, serves the real console, keeps a ring buffer, and
  returns exit 75 for a console `restart` so `Restart=on-failure` works.
- `gravislib/` — shared implementation. No logic lives only in a script.

### State

`/var/lib/gravis/state.json` is the only source for season, phase, whitelist
mode and the three MOTDs. `gravisd` writes it atomically and derives:

- `server.properties`: `motd`, and **always** `white-list=true` +
  `enforce-whitelist=true`;
- `whitelist.json`: `none` = empty, `staff` = site admin/support + owner,
  `all` = every verified site account (GravisAuth UUID v5);
- `public/season.json` for the public site.

Phases: `closed`, `maintenance`, `open`, `pregen`. Whitelist modes: `none`,
`staff`, `all`.

### Actions

`status`, `preflight`, `console.read`, `console.send`, `open`, `maintenance`,
`close`, `restart`, `season.start`, `motd.save`, `whitelist.set`,
`backup.create|list|delete`, `chunky.start|status|pause|cancel`, `wipe`.

The web panel sends `"wait": false` for long actions (`open`, `maintenance`,
`close`, `restart`, `season.start`, `backup.create`, `wipe`) and polls
`status.job`; the CLI waits.

## Typical commands

```bash
gravisctl status
gravisctl preflight
gravisctl console --follow          # real console, Ctrl-C to detach
gravisctl send list
gravisctl open --message "The server is open."
gravisctl maintenance --countdown 10
gravisctl season --countdown 10 --label "Season I" --number 1
gravisctl backup create --label "before season I"
gravisctl backup list
gravisctl backup prune --keep 5 --apply   # dry-run without --apply
gravisctl chunky status
gravisctl wipe --confirm WIPE --backup

# orbital-strike rods through the console (target must be online):
sudo gravis-give-rods
sudo gravis-give-rods nuke stab
sudo gravis-give-rods -p polkso nuke

# map the saved chunks (region headers; no restart):
sudo chunky-map --world /opt/minecraft/world --out /tmp/chunky-map.png \
  --task /opt/minecraft/config/chunky/tasks/minecraft/overworld.properties \
  --scale 2 --hut GFix0=-2275,1040 --hut polkso=2445,530
```

`gravisctl open` is the whitelist-only unlock: it never changes the MOTD and
does not restart a running server. `season` is the full opening (whitelist +
open MOTD + restart). `maintenance` installs the staff whitelist, writes the
maintenance MOTD (applied on the next start) and kicks everyone else.

## Wipe rules

Both the CLI and the web panel go through the same `wipe` action:

- `confirm` must be exactly `WIPE`, `backup` must be true;
- no online players, no running Chunky;
- a verified world archive is written before anything moves;
- the old world is moved to `world-old-<stamp>`, never deleted;
- GrimAC history and `usercache.json` are moved to `backups/wipe-<stamp>/`;
- the state goes back to `closed` with an empty whitelist and the closed MOTD,
  then the fresh world is started.

The web panel additionally requires the admin role and 2FA.

## Install / upgrade

```bash
sudo bash install-ops.sh                 # install, enable, do not start
sudo bash install-ops.sh --start         # install and start gravisd
sudo bash install-ops.sh --retire-helper # disable the old gravis-open helper
```

The installer creates the `gravis-console` group, puts `gravislib` in
`/usr/local/lib/gravis`, installs the three executables, creates
`/var/lib/gravis` (root:www-data 0750) and `/run/gravis`
(root:gravis-console 0775), and installs the unit + tmpfiles rule. It never
touches `minecraft.service`; the cutover to the supervisor is explicit:
`sudo bash cutover-supervisor.sh --dry-run`, then without `--dry-run`. That
script only wraps `ExecStart` and adds the console group; it does not restart
the server.

Do not use `--start` while an action is running: it restarts `gravisd`. The
unit waits for the running job on a normal `systemctl stop` (up to
`TimeoutStopSec=3600`), but a `restart` still interrupts it.

## Transitional files

`stop.sh`, `restart.sh`, `wipe-season.sh`, `opening.sh` and `rcon.py` are the
old host scripts kept in git during the transition. `gravisctl` replaces the
first three; `gravis-open` (one level up in `deploy/`) is retired after the
cutover. `rcon.py` stays because `gravislib/rcon.py` uses RCON as a fallback
and scripts on the host still call it.

## Rules

- Installed files are root-owned; neither `www-data` nor `admin` can write
  them.
- The whitelist is only real when both whitelist flags are true; preflight
  fails otherwise and every mode change enforces them.
- No action runs a shell with user input; `gravisd` calls `systemctl`, `tar`
  and `php -r` with fixed argument vectors.
- Do not deploy the daemon or the supervisor while Chunky is pregenerating
  without `chunky pause` → cutover → `chunky continue`.

## Tests

```bash
bash tests/run.sh            # 25 unit tests (state, actions, backups, PTY)
bash tests/smoke-socket.sh   # gravisd + gravisctl against a throwaway tree
bash tests/test-cutover.sh   # cutover-supervisor.sh --dry-run

# installer in a disposable container (no systemd):
docker run --rm -v "$PWD:/src:ro" debian:trixie-slim \
    bash /src/tests/test-install-container.sh
```

The unit suite needs `tar` and a POSIX host (the PTY test is skipped
elsewhere). Nothing in `tests/` touches `/opt/minecraft`, `/var/lib/gravis`
or the live socket.
