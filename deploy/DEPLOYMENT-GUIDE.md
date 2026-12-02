# Deployment guide

How to put the life platform on a server for a customer, from nothing to people signing in, and how to keep it
running afterwards. Written for the person doing it, with no prior knowledge of this platform assumed. Every step
says **what** to do, **why** it matters, and **how to know it worked**.

`deploy/README.md` is the short reference for the same scripts; come back to it once you know your way around.

---

## Part 1 — What you are building

One Debian 13 server runs the whole platform as five ordinary system services (systemd), with no Docker:

```
                 Internet
                    │  (only ports 80 and 443 are open)
                    ▼
   ┌──────────────────────────────────────┐
   │ caddy   web server + HTTPS            │  app.yourdomain → the console, its API and the sign-in pages
   └──────────────────┬───────────────────┘
                      ▼
   ┌──────────────────────────────────────┐
   │ platform-backend                      │  the system, including the sign-in: passwords, texted codes,
   │                                       │  password resets, the tokens the console uses
   └─┬────────────┬──────────────┬────────┘
     ▼            ▼              ▼
┌──────────┐ ┌───────────┐ ┌─────────────────────────────┐
│ postgres │ │ seaweedfs │ │ platform-mock-mobile-money  │
│ all data │ │ documents │ │ stands in for M-Pesa        │
└──────────┘ └───────────┘ └─────────────────────────────┘
```

- **One web address.** `APP_DOMAIN` (for example `app.insurer.co.tz`) is where everyone works: staff, agents and
  customers all sign in there, on the platform's own sign-in pages. It is a setting, so you can rename it later
  without touching code.
- **Only the web server faces the internet.** Every other service listens on the server itself only.
- **Exactly one backend.** The platform runs about 30 scheduled jobs (reminders, lapses, month-end). A second copy
  would run each one twice, so never start two.
- **Releases are pushed from your computer.** The backend and the console are built on your machine and uploaded;
  one command updates the server. Nobody edits files on the server by hand except the settings file.
- **The sign-in is part of the backend.** Logins, passwords and sign-in codes live in the same database as everything
  else, so they are backed up and restored together with the records they belong to. There is no separate sign-in
  system to install, update or administer.

### Money is still simulated — read this before going live

The mobile-money connection is a **mock**: it answers "accepted" to everything, and no money moves. Until a real
mobile-money integration is built:

- **Record premiums as cash, bank or field receipts**, not mobile money. A mobile-money collection would wait for
  finance's approval as if money had arrived.
- **Pay out by bank transfer or cash**, not mobile money. A mobile-money payout would be recorded as paid although
  nobody was paid.

Everything else (clients, policies, claims, accounts, reports, SMS, documents) is real and stored for good.

---

## Part 2 — What you need before you start

Gather all of this first. Most delays come from waiting on one of these halfway through.

### Accounts and things to buy

| What | Why | Example |
|---|---|---|
| **A server** with **Debian 13** ("trixie"), at least 4 vCPU, 8 GB RAM and 80 GB SSD | Runs everything. Debian 13 because the setup scripts were written and rehearsed on it | Hetzner, DigitalOcean, Contabo, a local data centre |
| **A domain** you control, with access to its DNS settings | The web address lives under it | `insurer.co.tz` |
| **An SMS account with NextSMS** (messaging-service.co.tz), with an approved sender name | Every password, sign-in code and customer notice goes by SMS. Email is not used | Sender name such as `AMC` |
| **A free Cloudflare account**, with a **Turnstile** widget for `APP_DOMAIN` | "Forgot your password?" (the `/reset` page) checks each visitor is a person, not a script trying numbers. The backend will not start without it | Cloudflare dashboard › Turnstile › Add widget: hostname `app.insurer.co.tz`, mode **Managed**. Keep its **site key** and **secret key** |
| **Off-server backup storage** (any S3-compatible service) | If the server is lost, backups on it are lost too | Backblaze B2 is cheap and simple |
| **A password manager** or a company safe | Several passwords must exist somewhere other than the server | Bitwarden, 1Password |
| **The first administrator's mobile number** | Every sign-in asks for a code texted to the person's phone, from the very first one | `+255712345678` |
| **A support phone number** | Customers are told "if this wasn't you, call …" when a password changes | The insurer's call centre |

### Your own computer

The backend and the console are built on your machine. You need:

- **Git**, and on Windows **Git Bash** (comes with Git for Windows). Run every command in this guide in Git Bash,
  not PowerShell.
- **Java 21** (`java -version`) and **Node.js 22** (`node --version`): the backend and the console are built with
  them.
- **An SSH key** (`ls ~/.ssh/id_ed25519.pub`). If you have none: `ssh-keygen -t ed25519`, press Enter at each
  question.
- **The repository**, checked out on `main`, with no uncommitted changes. A release refuses to run otherwise, so
  every release names an exact version of the code.

---

## Part 3 — First deployment, step by step

### Step 1 — Get the server and let your key in

Create the server at your provider, choosing **Debian 13**. When asked for an SSH key, paste the content of
`~/.ssh/id_ed25519.pub`.

**Why:** the server will refuse password logins entirely, so your key is the way in.

**Check:** `ssh root@SERVER_IP` logs you in without asking for a password, and `cat /etc/debian_version` starts
with `13`.

### Step 2 — Prepare the server (once)

From the repository folder on your computer:

```bash
scp deploy/bootstrap-server.sh deploy/server/.env.example root@SERVER_IP:
ssh root@SERVER_IP bash bootstrap-server.sh
```

This takes about 5 minutes. It:

- installs the system's own pieces: PostgreSQL 16, Java and the Caddy web server, plus automatic security updates;
- creates a user for each service, and a `deploy` user who logs in with your key only and may run admin commands
  (`sudo`); password logins are switched off;
- closes the firewall to everything except SSH (22) and the web (80, 443), and adds some swap;
- creates `/home/deploy/platform/.env`, the settings file, with **every password and secret already generated**;
- schedules the nightly backup.

**Check:** `ssh deploy@SERVER_IP` works. From now on you never need `root` again.

### Step 3 — Fill in the settings file

```bash
ssh deploy@SERVER_IP
nano platform/.env
```

The generated secrets are already there; leave them alone. Fill in the rest:

| Setting | What to put | Why it matters |
|---|---|---|
| `APP_DOMAIN` | `app.insurer.co.tz` | The address everyone uses, sign-in included |
| `ACME_EMAIL` | An address you read | Let's Encrypt writes there if a certificate is about to expire |
| `SMS_GATEWAY_AUTHORIZATION` | From NextSMS, **in quotes**: `"Basic abc123..."` | Lets the platform send texts. Without quotes, the space breaks the release |
| `SMS_GATEWAY_SENDER_NAME` | Your approved sender name | What the customer's phone shows as the sender |
| `SMS_GATEWAY_ALLOWED_RECIPIENTS` | Your team's numbers, `255...` without `+`, comma-separated | **Safety net while testing:** only these numbers receive texts. See Part 5 |
| `SUPPORT_PHONE` | The call-centre number | Required; the backend will not start without it |
| `ALERT_PHONES` | One or two on-call mobiles, `+255...`, in quotes, space-separated | Required; the server texts them when something breaks (Step 8) |
| `TURNSTILE_SECRET` | The Turnstile widget's **secret key** | Required; `/reset` checks visitors with it |
| `FIRST_ADMIN_PASSWORD` | A password you choose, 8 to 64 characters, **in quotes** if it has a space | The first administrator, `platform.admin`, signs in with it. It is not one-time: it stays their password until they change it |
| `FIRST_ADMIN_PHONE` | The first administrator's mobile, `+255...` | Their sign-in code is texted here |
| `FIRST_ADMIN_HOME_BRANCH` | Their branch code, e.g. `DSM` | Staff need a branch to post accounting entries |
| `BACKUP_S3_ENDPOINT`, `BACKUP_S3_ACCESS_KEY`, `BACKUP_S3_SECRET_KEY`, `BACKUP_S3_BUCKET` | From your backup storage | Sends an encrypted copy of every backup off the server |
| `RATE_LIMIT_EXEMPT` | Optional: the insurer's office addresses, in quotes, space-separated | Staff sharing one office address are not slowed by the sign-in limit. See Step 8 |

**Leave as they are:** `MAIL_ENABLED=false` (email is not used; everything goes by SMS), `STAFF_SIGN_IN_CODE=true`,
`SMS_GATEWAY_LIVE=true`, `PUBLIC_QUOTE_ENABLED=false` (the public quote link stays off until the insurer wants it),
`CADDY_GLOBAL_OPTIONS` empty.

**Copy these to your password manager now**, because they are needed if the server is ever lost:
`BACKUP_CRYPT_PASSWORD` (without it, no off-server backup can ever be read), `LOGIN_KEY_ENCRYPTION_KEY` (it
protects the keys the sign-in signs with; a server restored without it cannot sign anyone in until Part 7's fix) and
`POSTGRES_PASSWORD`.

**Never commit or email this file.** It holds every key to the platform. The services never read it directly: each
release gives each service only its own settings.

**Check:** `grep -E '^(APP_DOMAIN|SUPPORT_PHONE|TURNSTILE_SECRET|FIRST_ADMIN_PASSWORD|FIRST_ADMIN_PHONE)=.' platform/.env`
shows five filled lines.

### Step 4 — Point the address at the server

At your domain's DNS provider, add an `A` record pointing at the server's IP address:

```
app.insurer.co.tz    A    SERVER_IP
```

**Why:** the web server obtains a free HTTPS certificate from Let's Encrypt automatically, and it can only do that
once the name leads to the server.

**Check:** `nslookup app.insurer.co.tz` answers with the server's IP. This can take from a few minutes to a few hours;
do the next step meanwhile.

### Step 5 — Tell your computer where to release to

```bash
cp deploy/release.env.example deploy/release.env
```

Edit `deploy/release.env`:

```
DEPLOY_HOST=deploy@SERVER_IP
TURNSTILE_SITE_KEY=0x4AAAA...           # the Turnstile widget's SITE key (the public half)
```

**Why the site key here:** the console is built with it baked in. `release.env` is never committed and holds no
secrets.

### Step 6 — Release

```bash
deploy/release.sh v1.0.0
```

The **first** release takes 10–20 minutes, most of it the server building the web server with its rate limits.
Later releases take a few minutes. It prints a heading for each stage:

| Stage | What happens |
|---|---|
| `== building` | Builds the backend and the console on your computer |
| `== staging`, `== copying` | Sends them, the database changes and the server scripts up |
| `== backup before` | Backs up the current data (skipped on the very first release, when there is none) |
| `== installing` | Puts the release in place, installs the pinned tools, writes each service its settings, builds the web server with its rate limits if this version is new (a few minutes) and checks it can load its configuration |
| `== database` | Creates the database the first time, then creates or updates every table |
| `== data services` | Starts the document store |
| `== application` | Starts the backend and the web server. On the very first start the backend creates `platform.admin` from `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE` |
| smoke check | Automatic checks (Part 8 explains each one); then the watcher's six checks are printed |

It stops at the first error and says which stage failed. The backend is only restarted after the database has been
updated, so a failed release leaves the previous version running.

**Check:** the last lines read `Released v1.0.0.` Then save the version marker:
`git push origin v1.0.0`. The script tags the version locally and leaves the push to you, once you are happy with
it.

### Step 7 — First sign-in

1. Open `https://app.insurer.co.tz/`.
2. Sign in as `platform.admin` with `FIRST_ADMIN_PASSWORD`.
3. Enter the code texted to `FIRST_ADMIN_PHONE`.

**Then, straight away:**

- **Remove `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE` from `.env`.** They are never read again once an
  administrator exists, and a password should not sit in a file. Change the password itself whenever you like, from
  the menu's **Change password**.

- **Create a second administrator** under Administration › Users, with their own phone. If the only administrator is
  locked out, nobody can reset them: staff cannot reset their own password.
- **Administration › Organisation:** the company name, letterhead, signatories and branches. These appear on
  receipts and letters.
- **Communications › Message templates:** read every message once, in Swahili and English. The offer messages
  tell customers to pay to **Lipa Namba 000000**, which is a placeholder: replace it with the insurer's real Lipa
  Namba before any offer goes out.
- **Add staff**, each with a phone number, from Administration › Users.

### Step 8 — Prove it before real clients arrive

Work through this list on the live server. Each item has caught a real problem before.

- [ ] **Sign in on each workspace:** a staff member (with the texted code), an agent and a customer. Open a document
      on each. If something fails to load, press F12; the browser console names anything the security policy
      blocked.
- [ ] **Forgot your password?** Try it once as an agent or customer. A six-digit code should arrive by SMS, and the
      new password should sign in.
- [ ] **A real backup restored:** `ssh deploy@SERVER_IP 'cd platform && ./backup.sh manual'`, then
      `./restore.sh backups/STAMP --scratch` (STAMP is the folder name `backup.sh` printed). It restores into a
      scratch copy and reports what it found, touching nothing live.
- [ ] **The off-server copy can be read back:** the next morning, `./fetch-backup.sh` lists last night's backup;
      `./fetch-backup.sh daily/STAMP`, then `./restore.sh backups/STAMP --scratch`.
- [ ] **A rollback works:** after your second release, `deploy/release.sh --rollback v1.0.0`, then release the newer
      version again.
- [ ] **The server texts you when something breaks:** `ssh deploy@SERVER_IP 'cd platform && ./watch.sh --test-text'`
      — every number in `ALERT_PHONES` should receive "watcher: test message". Then `./watch.sh --check` should print
      six `ok` lines. From now on the server checks itself every 5 minutes and texts when a service stops, the backend
      is unhealthy, the site does not answer, the disk passes 85%, a backup is missing or a certificate is about to
      expire; again every 6 hours while it lasts; and once when it clears. Every Monday at 08:00 it texts that it is
      still watching — **if that text stops coming, the watcher or the whole server is down**, which is the one thing
      it cannot text about.
- [ ] **Office addresses for the rate limits:** the web server limits each visitor address: 60 sign-in steps a
      minute (about 20 people signing in), 30 public-page calls and 600 console calls. An office where many staff
      share one internet address should be listed in `RATE_LIMIT_EXEMPT` in `.env`, in quotes and space-separated
      (e.g. `"196.41.0.10 41.59.12.0/28"`), then applied with a release or
      `ssh deploy@SERVER_IP 'cd platform && ./remote-release.sh --rollback "$(cat RELEASED)"'`. Ask the office's
      internet provider for its fixed address. The public pages stay limited for everyone.

---

## Part 4 — Everyday running

### Releasing an update

```bash
git checkout main && git pull
deploy/release.sh v1.1.0           # always a new, higher version number
git push origin v1.1.0             # once you have checked the release is good
```

Users may see one or two minutes of the site being unavailable while the backend restarts. Release outside office
hours. Nobody is signed out by a release: the sign-in keeps its sessions and keys in the database.

### Rolling back

```bash
deploy/release.sh --rollback v1.0.0
```

This puts the previous version back in minutes: the server keeps the last five releases. **Database changes are not
undone**: they only ever move forward. If a release changed the database in a way
the old version cannot read, restore the backup taken just before that release (the release printed its name,
`pre-v1.1.0`).

### Backups

Taken automatically **every night at 02:30** and **before every release**. Each backup holds the platform database
(logins included) and every document, because they belong together and must be restored together. A backup taken
before the platform had its own sign-in (December 2026) cannot be restored over a live server; `restore.sh` refuses
it.

| Where | How many are kept |
|---|---|
| On the server | The last 7 |
| Off the server, encrypted | 14 daily and 8 weekly |

```bash
ssh deploy@SERVER_IP 'cd platform && ./backup.sh manual'                    # take one now
ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP --scratch'  # test one, touching nothing
ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP'            # REPLACE live data (asks first)
```

**Test-restore one backup every month.** A backup that has never been restored is not yet a backup.

### Adding people

- **Staff:** from the console, Administration › Users. Always add their phone, which their sign-in code goes to.
- **Agents:** onboard the agent in the console, then **Give a login** on the agent's page. Their username is their
  phone number, and their password arrives by SMS.
- **Customers:** from the client's page, **Invite to portal**. The same SMS process applies.
- **Regulators** have no screen for it; on the server:
  `./add-user.sh regulator tira.inspector --first-name Salum --last-name Tira`. It prints a one-time password, which
  they replace with their own at first sign-in.
- **A forgotten staff password:** an administrator resets it from Administration › Users, and the new one is texted to
  the staff member.

### Checking on it

```bash
ssh deploy@SERVER_IP 'cd platform && ./status.sh'
```

It shows the deployed version, whether each service is running, free disk space, the age of the last backup, and
whether the scheduled jobs are running. For a service's log:

```bash
ssh deploy@SERVER_IP
sudo journalctl -u platform-backend -f        # or caddy, seaweedfs
```

`./watch.sh --check` runs the watcher's six checks once and prints each, without texting. What the watcher did and
texted: `sudo journalctl -u platform-watch -n 50`.

---

## Part 5 — Opening SMS to real customers

While `SMS_GATEWAY_ALLOWED_RECIPIENTS` lists your team's numbers, **only those numbers receive texts**. A text to
anyone else is not sent and shows in Messages sent as "not on the SMS testing allowlist". This protects real people
from test messages while you set up.

When the insurer starts onboarding real clients, empty it, which means "send to everyone", and release the current
version again so the backend gets the new setting:

```bash
ssh deploy@SERVER_IP 'cd platform && sed -i "s/^SMS_GATEWAY_ALLOWED_RECIPIENTS=.*/SMS_GATEWAY_ALLOWED_RECIPIENTS=/" .env \
  && ./remote-release.sh --rollback "$(cat RELEASED)"'
```

(`--rollback` to the version already running re-applies the settings without a new build.)

**Check:** in the console, Messages sent shows "SMS: live — reaching customers".

---

## Part 6 — Changing an address later

1. Change `APP_DOMAIN` in the server's `.env`.
2. Change the Turnstile widget's hostname in Cloudflare.
3. Add a DNS `A` record for the new name.
4. Release a new version.

Everyone signs in once more; nothing else changes.

---

## Part 7 — The sign-in

The sign-in is part of the backend: its pages, the texted staff code, password changes and resets, and the tokens the
console uses. It has no admin screen of its own; staff, agent and customer logins are managed from the console, as
before. What follows is the little that is done on the server.

### How it behaves

- **One page, username and password together.** Every refusal reads the same ("The username or password isn't
  right"), so nobody can learn from the page whether a username exists.
- **Ten wrong passwords for a username within 15 minutes pause it.** Even the right password is refused meanwhile,
  with the same message. It lifts on its own; there is nothing to unlock. A successful "Forgot your password?" reset
  ends it at once.
- **Everyone** then types a six-digit code texted to their phone: staff at the phone on their staff record, agents and
  customers at the phone on their client record. Three wrong codes end that sign-in.
- **A new password** is 8 to 64 characters, not the username, and not any of the last three.
- **Sessions:** a sign-in lasts at most 10 hours from when it was made, on the server as well as in the console; the console is signed out after 30 idle minutes.

### Looking at sign-in events

Every sign-in, failure, lock, password change and reset is recorded (a screen for it comes later). On the server:

```bash
ssh deploy@SERVER_IP
sudo -u postgres psql -d lifeplatform -c "SELECT at, username, kind, ip FROM login.sign_in_event
  WHERE lower(username) = lower('asha.juma') ORDER BY at DESC LIMIT 30"
```

`FAILED` is a wrong username or password, `REFUSED_LOCKED` a try while paused. Many `FAILED` from one `ip` across
different usernames is someone guessing.

### Rotating the signing key

Every token the console uses is signed with one key, kept in the database and encrypted with
`LOGIN_KEY_ENCRYPTION_KEY`. To change it, retire the current one and restart the backend, which makes a new one:

```bash
ssh deploy@SERVER_IP
sudo -u postgres psql -d lifeplatform -c "UPDATE login.signing_key SET retired_at = now() WHERE retired_at IS NULL"
sudo systemctl restart platform-backend
```

Nobody is signed out: a retired key still checks the tokens it signed, for one hour, then never again. **If the key may have leaked** (a lost
backup together with `LOGIN_KEY_ENCRYPTION_KEY`, a former administrator), delete it instead, so its tokens stop
working; anyone signed in at that moment signs in again within a few minutes:

```bash
sudo -u postgres psql -d lifeplatform -c "DELETE FROM login.signing_key"
sudo systemctl restart platform-backend
```

### Lost the key-encryption key

If `LOGIN_KEY_ENCRYPTION_KEY` in `.env` is lost or changed, the backend cannot read its signing key and nobody can
sign in: the backend's log says "is app.login.key-encryption-key the value it was stored with?". Put the right value
back and release (or `./remote-release.sh --rollback "$(cat RELEASED)"`). If it is gone for good, keep the new value
and delete the stored keys as above: the backend makes a new one, and no data is lost.

---

## Part 8 — When something goes wrong

### The release stopped

The last `==` heading says which stage failed; the lines under it say why.

| Message | Meaning | What to do |
|---|---|---|
| `Uncommitted changes` | Your copy of the code has unsaved edits | Commit or stash them, then release again |
| `Tag v1.x.0 already exists` | That version number was used | Use the next number |
| `deploy/release.env is missing`, or `TURNSTILE_SITE_KEY is empty` | Step 5 not done | Do Step 5 |
| `Set FIRST_ADMIN_PASSWORD and FIRST_ADMIN_PHONE in .env` | The first release needs the first administrator | Fill them (Step 3), release again with a new number |
| `Set LOGIN_KEY_ENCRYPTION_KEY in .env` | The `.env` predates the platform's own sign-in | Add a line `LOGIN_KEY_ENCRYPTION_KEY=` with a long random value (`openssl rand -base64 48`), keep a copy, release again |
| A setting "not found" / "command not found" in a strange place | A value with a space has no quotes in `.env` | Put quotes around it (Step 3) |
| `Caddy cannot load ...` | The web server's configuration does not load with these settings | The lines above are Caddy's own reason |
| `... did not become ready in three minutes` | A service would not start | The log printed under it names the reason: often a missing setting, as the backend refuses to start with development passwords or missing required values |

### The smoke check failed

The last step asks a list of questions. Its message tells you which one failed:

| Message | What it means |
|---|---|
| `does not serve the console` | The web server is not answering: DNS not pointing here yet, or caddy not running |
| `/api without a token answered …, expected 401` | The web server cannot reach the backend |
| `the backend does not report itself UP` | The backend started but something it needs is unhealthy; check its log |
| `the sign-in does not report issuer …` | The sign-in names a different address than `APP_DOMAIN`: nobody could sign in. Release again so the backend gets `APP_DOMAIN`; if it persists, the web server is not passing the address on |
| `the sign-in page answered …` | The web server is not forwarding the sign-in pages to the backend |
| `… /login/dev-token answered 200` | A developers-only way to get tokens is switched on. It must never be; the backend should have refused to start |
| `… /api/internal/ answered …` | An internal path is reachable from the internet. It must not be |
| `dev test users exist` | Logins from the developers' test setup are on this server, with a password everyone knows. Close each one: `sudo -u postgres psql -d lifeplatform -c "UPDATE login.account SET active = false WHERE username = 'NAME'"` |

### Users cannot sign in

- **"The username or password isn't right"** for everyone: check the address in the browser is exactly
  `APP_DOMAIN`, and look at the backend's log.
- **For one person:** after ten wrong passwords in 15 minutes the sign-in pauses for that username, and the right
  password reads the same refusal until it lifts. Look at their sign-in events (Part 7). If they are paused again and
  again without having tried, someone else is guessing their password.
- **No sign-in code arrives** (staff): check the staff member's phone in Administration › Users; check
  `SMS_GATEWAY_ALLOWED_RECIPIENTS` includes them while testing; check Messages sent for the reason.

---

## Part 9 — Known limits today

- **Mobile money is simulated** (Part 1). Use cash, bank and field receipts, and bank or cash payouts.
- **One backend only.** It cannot be scaled to two servers yet.
- **A dead server cannot text.** The watcher texts from the server itself, so a server that is off or cut off from the
  internet says nothing. The Monday 08:00 "still watching" text is the sign: if it does not come, look.
- **No staging server.** Test a release on a copy (or at a quiet hour), knowing rollback is one command.
- **Every sign-in texts a code**, to staff, agents and customers alike: someone whose phone has no signal, or whose
  number is not on their record, cannot sign in until it is fixed. The SMS allowlist (Part 5) applies to these codes too.
- **Sign-in events have no screen yet**; read them on the server (Part 7).

---

## Words used in this guide

| Word | Meaning |
|---|---|
| **Service** | One program the server keeps running, such as the database or the backend (managed by systemd) |
| **Release** | One version of the whole platform, named like `v1.2.0` |
| **Migration** | An automatic change to the database's tables that comes with a release |
| **Sign-in** | The platform's own sign-in pages, part of the backend: passwords, texted codes, password resets |
| **Signing key** | The key every sign-in token is signed with, stored encrypted in the database |
| **Caddy** | The web server; it also obtains the HTTPS certificates |
| **Smoke check** | Quick automatic checks at the end of a release that the basics work |
| **`.env`** | The settings file on the server, holding addresses, passwords and keys |
| **Allowlist** | The numbers allowed to receive SMS while testing |
