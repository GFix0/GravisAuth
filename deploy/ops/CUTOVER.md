# Cutover to the control plane

The live server is pregenerating with Chunky. Everything below is done by hand,
with the user's password-protected sudo. Nothing here runs from the site.

## Preconditions

- Chunky is finished, or you are ready to `chunky pause` → cutover →
  `chunky continue`.
- A recent world backup exists (`sudo gravisctl backup create` is available
  only after step 1; before that use the old copy).
- The site checkout that contains `includes/control.php` and the new
  `/admin/server` page is ready to deploy.
- The old helper (`gravis-open`) is still installed: it is the rollback path
  until the panel is verified on the new client.

## 1. Install the files (no restart)

```bash
scp -r deploy/ops gravis-admin:/tmp/gravis-ops
ssh gravis-admin
sudo bash /tmp/gravis-ops/install-ops.sh          # no --start
sudo systemctl start gravisd
sudo gravisctl status
sudo gravisctl preflight
```

The daemon is passive at this point: it reads the server, writes
`public/season.json`, and does not touch `server.properties` or the whitelist
until an action runs. `state.json` starts as Season I / closed / empty
whitelist, which matches the live closed server.

Do not retire `gravis-open` yet.

## 2. Cut the unit over to the supervisor

```bash
sudo bash /tmp/gravis-ops/cutover-supervisor.sh --dry-run
sudo bash /tmp/gravis-ops/cutover-supervisor.sh
```

This only rewrites `ExecStart`, adds `SupplementaryGroups=gravis-console`,
`KillMode=mixed`, `TimeoutStopSec=120`, and keeps a timestamped backup of the
unit. The running server is untouched.

## 3. Restart around Chunky

```bash
python3 /opt/minecraft/scripts/rcon.py "chunky pause"
sudo systemctl restart minecraft
python3 /opt/minecraft/scripts/rcon.py "chunky continue"
```

Verify the real console after the restart:

```bash
sudo gravisctl status            # service active, players, MOTD, whitelist
sudo gravisctl console --lines 80
sudo gravisctl send list
```

## 4. Deploy the site client, then verify the panel

Push and deploy the branch that contains `includes/control.php` and the new
`/admin/server`:

```bash
# local
git push origin wasteland-dev:main

# server
cd /var/www/html
bash bin/deploy.sh
```

Log in as admin and check:

- status card shows Online, Season I, whitelist entries;
- console shows lines and `list` returns output;
- `/admin/server/?preflight=1` renders;
- a harmless action (MOTD save) redirects with the notice;
- `/admin/audit` records it.

Only after this works:

```bash
sudo bash /tmp/gravis-ops/install-ops.sh --retire-helper
```

## 5. Open the season (only when ready)

```bash
sudo gravisctl season --number 1 --label "Season I" --countdown 10
```

This rebuilds the full whitelist, writes the open MOTD, announces, restarts,
and updates `public/season.json`.

## Rollback

```bash
# unit back to plain java
sudo cp /etc/systemd/system/minecraft.service.bak-<stamp> /etc/systemd/system/minecraft.service
sudo systemctl daemon-reload
sudo systemctl restart minecraft

# daemon off; the old helper is still installed if it was not retired
sudo systemctl stop gravisd
```

The world and the whitelist are untouched by these steps; only the panel and
the unit change.

## Aftermath

- Old test worlds: `sudo rm -rf /opt/minecraft/world-old-*` (keep
  `world-season0..2`).
- Take a fresh archive after the season opens:
  `sudo gravisctl backup create --label "season-1-open"`.
- `docs/RUNBOOK.md` describes the control plane; `opening.sh` and
  `wipe-season.sh` are retired.
