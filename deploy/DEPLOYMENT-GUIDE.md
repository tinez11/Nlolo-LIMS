# Deployment guide

Installing and running the life platform on one server. For IT staff. Run every command in **Git Bash** (on Windows)
or a Linux/macOS terminal. `SERVER_IP` is the server's address; `app.insurer.co.tz` stands for your domain.

## 1. What you need

| Item | Detail |
|---|---|
| Server | **Debian 13**, 4 vCPU, 8 GB RAM, 80 GB SSD. Only ports 22, 80, 443 open (the setup does this) |
| Domain | One name, e.g. `app.insurer.co.tz`, with access to its DNS |
| SMS | NextSMS account (messaging-service.co.tz): API key and an approved sender name |
| Cloudflare Turnstile | Free widget for the domain, mode Managed. Keep the **site key** and the **secret key** |
| Backup storage | Any S3-compatible bucket (e.g. Backblaze B2): endpoint, access key, secret key, bucket |
| Phone numbers | First administrator; one or two on-call phones; the support line |
| Your computer | Git, Java 21, Node.js 22, an SSH key (`ssh-keygen -t ed25519`), this repository on `main` with no uncommitted changes |

What gets installed: Caddy (web server, HTTPS), the platform backend (includes the sign-in), PostgreSQL 16,
SeaweedFS (documents), a mobile-money simulator, and a watcher that texts the on-call phones. All are systemd
services; no Docker. Run **one** backend only.

## 2. Install

**Step 1 — Server.** Create it with Debian 13 and your SSH key. Check: `ssh root@SERVER_IP` works without a password.

**Step 2 — Prepare it** (once, ~5 min). From the repository:

```bash
scp deploy/bootstrap-server.sh deploy/server/.env.example root@SERVER_IP:
ssh root@SERVER_IP bash bootstrap-server.sh
```

It installs the packages, creates the `deploy` user (key only, sudo), sets the firewall, swap and nightly backup, and
creates `/home/deploy/platform/.env` with all secrets generated. Check: `ssh deploy@SERVER_IP` works. Use `deploy` from
now on.

**Step 3 — Settings.** `ssh deploy@SERVER_IP`, then `nano platform/.env`. Do not touch the generated secrets. Fill in:

| Setting | Value |
|---|---|
| `APP_DOMAIN` | `app.insurer.co.tz` |
| `ACME_EMAIL` | an address you read (certificate warnings) |
| `SMS_GATEWAY_AUTHORIZATION` | NextSMS key, **in quotes**: `"Basic abc123..."` |
| `SMS_GATEWAY_SENDER_NAME` | the approved sender name |
| `SMS_GATEWAY_ALLOWED_RECIPIENTS` | your team's numbers `255...`, comma-separated. Only these get SMS until go-live |
| `SUPPORT_PHONE` | the support line |
| `ALERT_PHONES` | on-call mobiles, **in quotes**, space-separated: `"+255712000001 +255712000002"` |
| `TURNSTILE_SECRET` | Turnstile secret key |
| `FIRST_ADMIN_PASSWORD` | first administrator's password, 8–64 characters |
| `FIRST_ADMIN_PHONE` | first administrator's mobile, `+255...` |
| `FIRST_ADMIN_HOME_BRANCH` | branch code, e.g. `DSM` |
| `BACKUP_S3_ENDPOINT`, `_ACCESS_KEY`, `_SECRET_KEY`, `_BUCKET` | backup storage |
| `RATE_LIMIT_EXEMPT` | optional: office fixed IPs, in quotes, space-separated |

Leave everything else as it is. Any value with a space must be in quotes.

**Save these three in a password manager now** (needed to recover a lost server): `BACKUP_CRYPT_PASSWORD`,
`LOGIN_KEY_ENCRYPTION_KEY`, `POSTGRES_PASSWORD`. Never commit or send `.env`.

**Step 4 — DNS.** Add `app.insurer.co.tz  A  SERVER_IP`. Check: `nslookup app.insurer.co.tz` returns `SERVER_IP`.

**Step 5 — Release settings** (on your computer):

```bash
cp deploy/release.env.example deploy/release.env
```

Set `DEPLOY_HOST=deploy@SERVER_IP` and `TURNSTILE_SITE_KEY=` the Turnstile site key.

**Step 6 — Release.**

```bash
deploy/release.sh v1.0.0
git push origin v1.0.0
```

The first release takes 10–20 min. It builds, uploads, creates the database, starts everything and ends with automatic
checks. Success ends with `Released v1.0.0.` If it stops, see section 6.

## 3. First sign-in

1. Open `https://app.insurer.co.tz`. Username `platform.admin`, password `FIRST_ADMIN_PASSWORD`, then the code texted
   to `FIRST_ADMIN_PHONE`.
2. Create a second administrator: **Administration › Users › New user**, with a phone.
3. Delete the `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE` lines from `.env`.
4. Hand over to the business team: **Administration › Organisation** (letterhead, branches, signatories),
   **Communications › Message templates** (replace Lipa Namba `000000`), staff users (each needs a phone).

## 4. Go-live checks

Do all of these on the server before real clients are invited:

- [ ] A staff user, an agent and a customer each sign in with the texted code.
- [ ] "Forgot your password?" works for an agent or customer.
- [ ] A backup restores: `./backup.sh manual`, then `./restore.sh backups/STAMP --scratch`.
- [ ] The off-site copy comes back (next day): `./fetch-backup.sh`, `./fetch-backup.sh daily/STAMP`.
- [ ] Rollback works (after a second release): `deploy/release.sh --rollback v1.0.0`.
- [ ] Alerts arrive: `./watch.sh --test-text`; `./watch.sh --check` shows six `ok`.

Server commands run in `~/platform` as `deploy`.

**Go-live:** empty the SMS allowlist so every number gets texts, and apply it:

```bash
sed -i 's/^SMS_GATEWAY_ALLOWED_RECIPIENTS=.*/SMS_GATEWAY_ALLOWED_RECIPIENTS=/' .env
./remote-release.sh --rollback "$(cat RELEASED)"
```

## 5. Daily operations

| Task | Command |
|---|---|
| Release an update | `deploy/release.sh v1.1.0` (new, higher number), then `git push origin v1.1.0` |
| Roll back | `deploy/release.sh --rollback v1.0.0` (database changes are not undone) |
| Apply a `.env` change | `./remote-release.sh --rollback "$(cat RELEASED)"` |
| Status | `./status.sh` |
| Logs | `sudo journalctl -u platform-backend -f` (also `caddy`, `seaweedfs`) |
| Backup now | `./backup.sh manual` |
| Test a backup | `./restore.sh backups/STAMP --scratch` (touches nothing live) — do this monthly |
| Restore for real | `./restore.sh backups/STAMP` (replaces live data, asks first) |
| Regulator login | `./add-user.sh regulator NAME --first-name F --last-name L` |

Backups run nightly at 02:30 and before each release: 7 kept on the server, 14 daily and 8 weekly off-site
(encrypted). The watcher checks every 5 minutes and texts `ALERT_PHONES` on a problem, and sends "still watching"
every Monday 08:00. **No Monday text means the server is down.**

Staff, agents and customers are added in the console, not on the server. Staff passwords are reset by an
administrator; agents and customers use "Forgot your password?".

**Lost server:** new server, steps 1–5 with the three saved secrets put back in `.env`, release the same version,
`./fetch-backup.sh daily/STAMP`, `./restore.sh backups/STAMP`. (Not yet rehearsed.)

## 6. Troubleshooting

| Message or symptom | Fix |
|---|---|
| `Uncommitted changes` / `Tag ... already exists` | Commit your changes / use the next version number |
| `release.env is missing` / `TURNSTILE_SITE_KEY is empty` | Do step 5 |
| `Set FIRST_ADMIN_PASSWORD and FIRST_ADMIN_PHONE` | Fill them in `.env`, release again |
| "command not found" in an odd place | A `.env` value with a space has no quotes |
| `did not become ready in three minutes` | Read the log printed under it; usually a missing `.env` value |
| `does not serve the console` | DNS not pointing at the server yet, or Caddy down |
| `does not report issuer` | Release again; the domain and the sign-in disagree |
| `dev test users exist` | Disable them: `sudo -u postgres psql -d lifeplatform -c "UPDATE login.account SET active=false WHERE username='NAME'"` |
| `no rate limiting` | `./install-caddy.sh`, then release again |
| `watcher's timer ... not active` | `sudo systemctl enable --now platform-watch.timer` |
| No sign-in code arrives | Check the person's phone in the console, the allowlist (before go-live), and **Communications › Messages sent** |
| A user is refused with the right password | 10 wrong tries in 15 min pause the account; it clears by itself |
| Nobody can sign in after a restore | `LOGIN_KEY_ENCRYPTION_KEY` differs from the original: put the saved one back, apply `.env` |

More detail: `deploy/README.md` (script reference) and `deploy/GO-LIVE-READINESS.md` (what is proven and what is not).
Mobile money is simulated: record premiums and payouts as cash or bank only.
