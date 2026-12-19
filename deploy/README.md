# Running the platform on a server

The short reference. `DEPLOYMENT-GUIDE.md` is the full walk-through, with the why and the checks; start there the
first time. `GO-LIVE-READINESS.md` says what is proven, what must happen before real clients, and what is left.

## 1. What runs where

One Debian 13 server, everything as systemd services, no Docker (2026-11-20;
the sign-in inside the backend since 2026-12-01, .scratch/own-java-login):

| Service | What | Listens on |
|---|---|---|
| `caddy` | HTTPS for `APP_DOMAIN`: the console, `/api`, and the sign-in paths (`/login`, `/oauth2`, `/.well-known`, `/connect`, `/userinfo`) | 80, 443 |
| `platform-backend` | The system and its sign-in (`/opt/platform/current/lifeplatform.jar`) | 127.0.0.1:8080, management :9090 |
| `postgresql@16-main` | The `lifeplatform` database, logins included (the `login` schema) | localhost:5432 |
| `seaweedfs` | Documents (S3) | 127.0.0.1:8333 |
| `platform-mock-mobile-money` | The money mock: no money moves | 127.0.0.1:8089 |

Files on the server:

| Where | What |
|---|---|
| `~/platform` (deploy user) | `.env`, the scripts below, `backups/`, `RELEASED` |
| `/opt/platform/releases/<v>`, `current` | The last five releases; `current` is in service |
| `/etc/platform/*.env` | Each service's own settings, written from `.env` by every release |
| `/var/lib/seaweedfs` | The documents |

## 2. First deploy

```bash
scp deploy/bootstrap-server.sh deploy/server/.env.example root@SERVER:
ssh root@SERVER bash bootstrap-server.sh       # Debian 13
ssh deploy@SERVER nano platform/.env           # APP_DOMAIN, SMS, SUPPORT_PHONE, TURNSTILE_SECRET, FIRST_ADMIN_PASSWORD,
                                               # FIRST_ADMIN_PHONE, ALERT_PHONES, backups
cp deploy/release.env.example deploy/release.env   # DEPLOY_HOST, TURNSTILE_SITE_KEY
deploy/release.sh v1.0.0
```

The backend makes `platform.admin` on its first start, with `FIRST_ADMIN_PASSWORD`. Sign in with it and the code texted
to `FIRST_ADMIN_PHONE`, remove those two lines from `.env`, then create a second administrator. Keep a copy of
`LOGIN_KEY_ENCRYPTION_KEY` and `BACKUP_CRYPT_PASSWORD` off the server.

## 3. Releasing and rolling back

```bash
deploy/release.sh v1.1.0                # builds backend + console here, ships, runs remote-release.sh there
deploy/release.sh --rollback v1.0.0     # relinks /opt/platform/current and restarts; migrations are not undone
```

On the server, `./remote-release.sh --rollback "$(cat RELEASED)"` re-applies `.env` to the services without a build.

## 4. Backups and restoring

```bash
./backup.sh manual                         # lifeplatform (logins included) + documents, then encrypted off-server
./restore.sh backups/STAMP --scratch       # into a throwaway database, touching nothing live
./restore.sh backups/STAMP                 # REPLACES live data (asks first)
./fetch-backup.sh [daily/STAMP]            # lists, or brings back, an off-server copy
```

Rebuilding after losing the server: the guide, section 5 ("Lost server").

## 5. Logins the console cannot make

```bash
./add-user.sh regulator tira.inspector --first-name Salum --last-name Tira
./add-user.sh staff asha.juma --roles ADMIN --home-branch DSM --phone +255712345678 --first-name Asha --last-name Juma
./add-user.sh agent john.mwita --party-id 7ddd05c3-... --first-name John --last-name Mwita
```

Writes the login straight into the database and prints a one-time password; the person chooses their own at first
sign-in. Staff, agents and customers are normally added from the console.

## 6. The sign-in

Part of the backend; no admin screen of its own. Ten wrong passwords in 15 minutes pause a username until they age
out. Every sign-in also asks for a code texted to the person's phone.

```bash
# Sign-in history for one username (FAILED = wrong password, REFUSED_LOCKED = tried while paused)
sudo -u postgres psql -d lifeplatform -c "SELECT at, username, kind, ip FROM login.sign_in_event
  WHERE lower(username) = lower('asha.juma') ORDER BY at DESC LIMIT 30"

# Rotate the token-signing key (nobody is signed out; the old key checks its tokens for one more hour)
sudo -u postgres psql -d lifeplatform -c "UPDATE login.signing_key SET retired_at = now() WHERE retired_at IS NULL"
sudo systemctl restart platform-backend

# The key may have leaked: delete it instead (everyone signed in signs in again)
sudo -u postgres psql -d lifeplatform -c "DELETE FROM login.signing_key"
sudo systemctl restart platform-backend
```

The signing key is stored encrypted with `LOGIN_KEY_ENCRYPTION_KEY`. If that value is lost or changed, nobody can sign
in and the backend's log asks "is app.login.key-encryption-key the value it was stored with?". Put the saved value
back and run `./remote-release.sh --rollback "$(cat RELEASED)"`; if it is gone for good, keep the new value and delete
the stored keys as above. No data is lost either way.

## 7. Watching it

```bash
./status.sh                                # version, services, disk, last backup, backend health
sudo journalctl -u platform-backend -f     # or caddy, seaweedfs, postgresql@16-main
./smoke.sh                                 # the release's last gate, any time
./watch.sh --check                         # the watcher's seven checks, once
./watch.sh --test-text                     # text ALERT_PHONES a test message
```

`platform-watch.timer` runs `./watch.sh` every 5 minutes and texts `ALERT_PHONES` through NextSMS when something breaks,
lasts (every 6 hours) or clears, plus a Monday 08:00 "still watching" text. The rules are `server/watch-rules.sh`;
`deploy/test/watch-test.sh` proves them.

## 8. Versions

`server/versions.env` pins Postgres's major version, Flyway, SeaweedFS, WireMock, rclone, and Caddy with its
rate-limit module. Change one there and release; `install-tools.sh` and `install-caddy.sh` install exactly that.

## 9. Rate limits

Caddy is built with `caddy-ratelimit` by `server/install-caddy.sh` (dpkg-divert over the apt binary, so an upgrade
cannot drop it). Per visitor address a minute: 60 sign-in posts (`/login`, `/login/*`), 30 `/api/public` calls, 600
other `/api` calls. `RATE_LIMIT_EXEMPT` in `.env` lists office addresses that skip the sign-in and `/api` limits. Prove
changes locally with `deploy/test/rate-limit-rehearsal.sh` (Git Bash, Docker) before releasing.
