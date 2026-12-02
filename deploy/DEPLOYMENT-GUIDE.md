# Deployment guide

How to put the life platform on a server, from an empty machine to real people signing in, and how to keep it running.
It is written for the person doing the work: someone who can type commands into a terminal, but has never seen this
platform before.

Every step has the same three parts:

- **Do**: what to type or click.
- **Check**: how to know it worked. Do not move on until it does.
- **If it fails**: where to look.

Other documents:

| Document | Use it for |
|---|---|
| `deploy/GO-LIVE-READINESS.md` | What is proven, what must happen before real clients, what is knowingly left |
| `deploy/README.md` | The short reference for the scripts, once you know your way around |

---

## The whole job on one page

Tick these off as you go. Each line links to its step below.

**Before you start** (gather these; most delays come from waiting on one of them)

- [ ] A Debian 13 server, an SSH key, a domain, a NextSMS account, a Cloudflare Turnstile widget, off-server backup
      storage, a password manager ([Part 2](#part-2--what-you-need-before-you-start))

**First deployment** (about half a day, much of it waiting for DNS)

- [ ] 1. Create the server with your SSH key
- [ ] 2. Prepare it: `bootstrap-server.sh`
- [ ] 3. Fill in the settings file, `.env`, and copy three secrets to the password manager
- [ ] 4. Point the domain at the server
- [ ] 5. Fill in `deploy/release.env` on your computer
- [ ] 6. Release: `deploy/release.sh v1.0.0`
- [ ] 7. First sign-in as `platform.admin`, then a second administrator, then clean `.env`
- [ ] 8. Set up the organisation, the messages and the staff

**Before real clients** (the go-live gate; [Part 4](#part-4--before-real-clients-the-go-live-gate))

- [ ] Every workspace signs in; a password reset works; a backup restores; the off-server copy reads back; a rollback
      works; the watcher's test text arrives

**Going live** ([Part 5](#part-5--going-live))

- [ ] Open SMS to everyone; tell staff to record premiums and payouts by cash or bank, never mobile money

---

## Part 1 — What you are building

One Debian 13 server runs the whole platform as ordinary system services (systemd). There is no Docker.

```
                 Internet
                    │   only ports 80 and 443 are open
                    ▼
   ┌──────────────────────────────────────┐
   │ caddy        the web server, HTTPS    │   https://app.yourdomain: the console, its API and the sign-in pages
   └──────────────────┬───────────────────┘
                      ▼
   ┌──────────────────────────────────────┐
   │ platform-backend                      │   the system itself, including the sign-in: passwords,
   │                                       │   texted codes, password resets, sessions
   └─┬────────────┬──────────────┬────────┘
     ▼            ▼              ▼
┌──────────┐ ┌───────────┐ ┌─────────────────────────────┐
│ postgres │ │ seaweedfs │ │ platform-mock-mobile-money  │
│ all data │ │ documents │ │ stands in for M-Pesa         │
└──────────┘ └───────────┘ └─────────────────────────────┘

   platform-watch   checks everything every 5 minutes and texts the on-call phones when something breaks
```

Five things to know:

1. **One web address.** Everyone works at `APP_DOMAIN` (for example `app.insurer.co.tz`): staff, agents and customers,
   each in their own workspace.
2. **Only the web server faces the internet.** Every other service listens on the server only.
3. **Exactly one backend, ever.** It runs about 30 scheduled jobs (reminders, lapses, month-end). A second copy would
   run each one twice.
4. **Releases are pushed from your computer.** The code is built on your machine and uploaded by one command. Nobody
   edits files on the server except the settings file, `.env`.
5. **Sign-in is part of the backend.** Logins live in the same database as everything else, so one backup holds and
   restores both. There is no separate sign-in system to install or look after.

### Money is simulated: read this before going live

The mobile-money connection is a **mock**. It answers "accepted" to everything, and no money moves. Until a real
mobile-money integration is built:

- **Record premiums as cash, bank or field receipts.** Never mobile money.
- **Pay out by bank transfer or cash.** Never mobile money: the payout would show as paid although nobody was paid.

Everything else is real and kept: clients, policies, claims, accounts, reports, SMS and documents.

---

## Part 2 — What you need before you start

### To buy or set up

| What | Why | Example |
|---|---|---|
| **A server**: Debian 13 ("trixie"), at least 4 vCPU, 8 GB RAM, 80 GB SSD | Runs everything. The scripts were written for Debian 13 | Hetzner, DigitalOcean, Contabo, a local data centre |
| **A domain**, with access to its DNS settings | The web address lives under it | `insurer.co.tz` |
| **A NextSMS account** (messaging-service.co.tz) with an approved sender name | Every password, sign-in code and notice goes by SMS. Email is not used | sender `AMC` |
| **A Cloudflare Turnstile widget** (free account) | The "Forgot your password?" page checks each visitor is a person. The backend will not start without it | Cloudflare › Turnstile › Add widget. Hostname: your `APP_DOMAIN`. Mode: **Managed**. Keep the **site key** and the **secret key** |
| **Off-server backup storage** (any S3-compatible service) | If the server is lost, the backups on it are lost too | Backblaze B2 |
| **A password manager** | Three secrets must exist somewhere other than the server | Bitwarden, 1Password |
| **The first administrator's mobile number** | Every sign-in, from the first, asks for a texted code | `+255712345678` |
| **One or two on-call mobile numbers** | The server texts them when something breaks | `+255713000000` |
| **The insurer's support phone number** | Told to customers: "if this wasn't you, call …" | the call centre |
| **The insurer's Lipa Namba** | Replaces the placeholder `000000` in the offer messages | |

### On your own computer

| What | Check it with |
|---|---|
| **Git**, and on Windows **Git Bash**. Run every command in this guide in Git Bash, not PowerShell | `git --version` |
| **Java 21** | `java -version` |
| **Node.js 22** | `node --version` |
| **An SSH key**. None? `ssh-keygen -t ed25519`, press Enter at every question | `ls ~/.ssh/id_ed25519.pub` |
| **The repository** on `main`, with nothing uncommitted. A release refuses otherwise | `git status` says "nothing to commit" |

---

## Part 3 — First deployment

### Step 1 — Create the server

**Do:** at your provider, create the server with **Debian 13**. When asked for an SSH key, paste the content of
`~/.ssh/id_ed25519.pub`. Note the server's IP address; this guide calls it `SERVER_IP`.

**Check:** `ssh root@SERVER_IP` logs you in without a password, and `cat /etc/debian_version` starts with `13`.

**If it fails:** the key was not added. Add it in the provider's dashboard, or rebuild the server with it.

### Step 2 — Prepare the server (once, about 5 minutes)

**Do:** from the repository folder on your computer:

```bash
scp deploy/bootstrap-server.sh deploy/server/.env.example root@SERVER_IP:
ssh root@SERVER_IP bash bootstrap-server.sh
```

It installs PostgreSQL 16, Java 21, the Caddy web server and automatic security updates. It creates a `deploy` user
that signs in with your key only, turns off password logins, opens the firewall for SSH and the web only, adds swap,
schedules the nightly backup, and creates the settings file `/home/deploy/platform/.env` with **every secret already
generated**.

**Check:** `ssh deploy@SERVER_IP` works. From now on you never need `root`.

**If it fails:** run it again. It is safe to repeat, and it leaves an existing `.env` alone.

### Step 3 — Fill in the settings file

**Do:**

```bash
ssh deploy@SERVER_IP
nano platform/.env
```

The generated secrets are already filled in. **Leave them alone.** Fill in these:

| Setting | What to put | Notes |
|---|---|---|
| `APP_DOMAIN` | `app.insurer.co.tz` | The one address everyone uses |
| `ACME_EMAIL` | an email address you read | Let's Encrypt warns there before a certificate expires |
| `SMS_GATEWAY_AUTHORIZATION` | from NextSMS, **in quotes**: `"Basic abc123..."` | Without quotes, the space breaks the release |
| `SMS_GATEWAY_SENDER_NAME` | your approved sender name | What phones show as the sender |
| `SMS_GATEWAY_ALLOWED_RECIPIENTS` | your team's numbers: `255...`, no `+`, comma-separated | While testing, **only these numbers get texts**. Emptied at go-live (Part 5) |
| `SUPPORT_PHONE` | the call-centre number | Required |
| `ALERT_PHONES` | one or two on-call mobiles, `+255...`, **in quotes**, space-separated | Required |
| `TURNSTILE_SECRET` | the Turnstile **secret key** | Required |
| `FIRST_ADMIN_PASSWORD` | a password you choose, 8 to 64 characters, in quotes if it has a space | The first administrator's password. It is not one-time |
| `FIRST_ADMIN_PHONE` | the first administrator's mobile, `+255...` | Their sign-in code goes here |
| `FIRST_ADMIN_HOME_BRANCH` | their branch code, e.g. `DSM` | Staff need a branch to post accounting entries |
| `BACKUP_S3_ENDPOINT`, `BACKUP_S3_ACCESS_KEY`, `BACKUP_S3_SECRET_KEY`, `BACKUP_S3_BUCKET` | from your backup storage | Sends an encrypted copy of every backup off the server |
| `RATE_LIMIT_EXEMPT` | optional: the office's fixed internet addresses, in quotes, space-separated | See "Office addresses" in Part 6 |

Leave every other setting as it is. Part 10 lists them all, with what each one does.

**Then copy these three to the password manager**, now, before anything else. They are what you need if the server
is ever lost:

| Secret | Without it |
|---|---|
| `BACKUP_CRYPT_PASSWORD` | No off-server backup can ever be read |
| `LOGIN_KEY_ENCRYPTION_KEY` | A restored server cannot sign anyone in until fixed (Part 7) |
| `POSTGRES_PASSWORD` | You cannot reach the database as its owner |

**Never commit, email or paste `.env` anywhere.** It holds every key to the platform.

**Check:**

```bash
grep -cE '^(APP_DOMAIN|SUPPORT_PHONE|ALERT_PHONES|TURNSTILE_SECRET|FIRST_ADMIN_PASSWORD|FIRST_ADMIN_PHONE)=.' platform/.env
```

prints `6`.

### Step 4 — Point the domain at the server

**Do:** at your DNS provider, add an `A` record:

```
app.insurer.co.tz    A    SERVER_IP
```

The web server gets its HTTPS certificate automatically, but only once the name leads to the server.

**Check:** `nslookup app.insurer.co.tz` answers with `SERVER_IP`. This can take minutes or hours; do Step 5 meanwhile.

### Step 5 — Tell your computer where to release to

**Do:** on your computer, in the repository:

```bash
cp deploy/release.env.example deploy/release.env
```

Edit `deploy/release.env`:

```
DEPLOY_HOST=deploy@SERVER_IP
TURNSTILE_SITE_KEY=0x4AAAA...      # the Turnstile SITE key: the public half
```

The site key is built into the console. `release.env` holds no secrets and is never committed.

### Step 6 — Release

**Do:**

```bash
deploy/release.sh v1.0.0
```

The first release takes 10 to 20 minutes; later ones take a few. It prints a heading for each stage:

| Stage | What happens |
|---|---|
| `== building` | Builds the backend and the console on your computer |
| `== staging`, `== copying` | Uploads them, the database changes and the server scripts |
| `== backup before` | Backs up the current data (skipped the first time: there is none) |
| `== installing` | Puts the release in place and gives each service its settings. The first time, it also builds the web server with its rate limits |
| `== database` | Creates the database the first time, then creates or updates every table |
| `== data services` | Starts the document store |
| `== application` | Starts the backend and the web server. On its very first start the backend creates the login `platform.admin` |
| smoke check | Automatic checks that the basics work, then the watcher's six checks |

It stops at the first error. The backend only restarts after the database update has succeeded, so a failed release
leaves the previous version running.

**Check:** the last line reads `Released v1.0.0.` Then record the version:

```bash
git push origin v1.0.0
```

**If it fails:** Part 9, "The release stopped" and "The smoke check failed".

### Step 7 — First sign-in

**Do:**

1. Open `https://app.insurer.co.tz/`.
2. Username `platform.admin`, password `FIRST_ADMIN_PASSWORD`.
3. Type the six-digit code texted to `FIRST_ADMIN_PHONE`.

**Check:** the staff console's Dashboard opens.

**Then, straight away:**

1. **Create a second administrator**: Administration › Users › New user, with their own phone. Staff cannot reset
   their own password, so with one administrator, a locked-out administrator means nobody can get in.
2. **Clean `.env`**: delete the lines `FIRST_ADMIN_PASSWORD=` and `FIRST_ADMIN_PHONE=`. They are never read again,
   and a password should not sit in a file. Change your own password from the menu, **Change password**, whenever you
   like.

**If no code arrives:** check `FIRST_ADMIN_PHONE`, and that the number is in `SMS_GATEWAY_ALLOWED_RECIPIENTS` (as
`255...`).

### Step 8 — Set up the organisation, the messages and the staff

**Do**, in the console:

| Where | What |
|---|---|
| Administration › Organisation | Company name, letterhead, signatories, branches. They print on receipts and letters |
| Communications › Message templates | Read every message once, in Swahili and English. **Replace Lipa Namba `000000`** in the offer messages with the insurer's real one |
| Administration › Users › New user | Each staff member, **always with a phone**: their sign-in code goes there, and so does their first password (without a phone it is shown to you once, and they still cannot sign in) |

**Check:** Administration › Users shows no staff member without a phone. Someone without one cannot sign in.

---

## Part 4 — Before real clients: the go-live gate

Work through all of this on the live server. Each item has caught a real problem before. Do not invite real clients
until every box is ticked.

- [ ] **Every workspace signs in.** A staff member, an agent and a customer each sign in, with their texted code, and
      open a document. If anything fails to load, press F12: the browser console names whatever the security policy
      blocked.
- [ ] **"Forgot your password?" works.** Try it as an agent or customer: a six-digit code arrives by SMS and the new
      password signs in.
- [ ] **A backup restores.**
      ```bash
      ssh deploy@SERVER_IP 'cd platform && ./backup.sh manual'
      ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP --scratch'
      ```
      `STAMP` is the folder name the backup printed. `--scratch` restores into a throwaway copy and touches nothing live.
- [ ] **The off-server copy reads back.** The morning after the first nightly backup:
      ```bash
      ssh deploy@SERVER_IP 'cd platform && ./fetch-backup.sh'                # lists what is off the server
      ssh deploy@SERVER_IP 'cd platform && ./fetch-backup.sh daily/STAMP'    # brings one back
      ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP --scratch'
      ```
- [ ] **A rollback works.** After your second release: `deploy/release.sh --rollback v1.0.0`, check the site, then
      release the newer version again.
- [ ] **The watcher texts you.**
      ```bash
      ssh deploy@SERVER_IP 'cd platform && ./watch.sh --test-text'    # every ALERT_PHONES number gets a test text
      ssh deploy@SERVER_IP 'cd platform && ./watch.sh --check'        # prints six "ok" lines
      ```

When the list is done, update the "Before real clients" section of `deploy/GO-LIVE-READINESS.md`.

---

## Part 5 — Going live

When the insurer starts onboarding real clients:

1. **Open SMS to everyone.** While `SMS_GATEWAY_ALLOWED_RECIPIENTS` lists numbers, only those numbers get texts:
   everyone else's sign-in codes, passwords and notices are held back, and Messages sent shows "not on the SMS testing
   allowlist". Every sign-in needs a code, so a real client cannot sign in until this is done.

   ```bash
   ssh deploy@SERVER_IP 'cd platform && sed -i "s/^SMS_GATEWAY_ALLOWED_RECIPIENTS=.*/SMS_GATEWAY_ALLOWED_RECIPIENTS=/" .env \
     && ./remote-release.sh --rollback "$(cat RELEASED)"'
   ```

   That re-applies the settings to the version already running, without a new build.

   **Check:** Communications › Messages sent shows "SMS: live — reaching customers".

2. **Tell staff, in writing:** premiums are recorded as cash, bank or field receipts, and payouts made by bank or cash.
   Never mobile money (Part 1).

3. **Keep the public quote link off** (`PUBLIC_QUOTE_ENABLED=false`) until the insurer asks for it and their
   compliance team has approved its consent wording.

---

## Part 6 — Everyday running

### Release an update

```bash
git checkout main && git pull
deploy/release.sh v1.1.0           # always a new, higher number
git push origin v1.1.0             # once you have checked the release is good
```

The site may be unavailable for a minute or two while the backend restarts, so release outside office hours. Nobody is
signed out by a release.

### Roll back

```bash
deploy/release.sh --rollback v1.0.0
```

The server keeps the last five releases, so this takes minutes. **Database changes are never undone**: they only move
forward. If a release changed the database in a way the old version cannot read, restore the backup the release took
just before itself (named `pre-v1.1.0`).

### Backups

Taken automatically **every night at 02:30** and **before every release**. Each one holds the whole database (logins
included) and every document, together.

| Where | Kept |
|---|---|
| On the server | the last 7 |
| Off the server, encrypted | 14 daily and 8 weekly |

```bash
ssh deploy@SERVER_IP 'cd platform && ./backup.sh manual'                    # take one now
ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP --scratch'  # test one, touching nothing
ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP'            # REPLACE the live data (asks first)
```

**Test-restore one backup every month.** A backup that has never been restored is not yet a backup.

### Add people

| Who | How | Their username |
|---|---|---|
| **Staff** | Administration › Users › New user, always with a phone | the login name you give them, e.g. `asha.juma` |
| **Agents** | Onboard the agent, then **Give a login** on the agent's page | their phone number |
| **Customers** | On the client's page, **Invite to portal** | their phone number |
| **Regulators** | No screen; on the server: `./add-user.sh regulator tira.inspector --first-name Salum --last-name Tira` | the name you give |

Passwords are texted. Phone-number usernames can be typed any way: `0712345678`, `+255712345678` and `255712345678`
all work.

**A forgotten password:**

- **Agents and customers:** "Forgot your password?" on the sign-in page texts them a code.
- **Staff:** an administrator sends a new one from Administration › Users. Staff cannot reset their own.

### Check on it

```bash
ssh deploy@SERVER_IP 'cd platform && ./status.sh'
```

It shows the version, whether each service runs, free disk, the age of the last backup, and whether the scheduled jobs
run. More detail:

```bash
ssh deploy@SERVER_IP
sudo journalctl -u platform-backend -f       # the backend's log, live; also caddy, seaweedfs
./platform/watch.sh --check                  # the watcher's six checks, once, without texting
sudo journalctl -u platform-watch -n 50      # what the watcher did and texted
```

### What the watcher texts

Every 5 minutes the server checks itself and texts `ALERT_PHONES` when a service stops, the backend is unhealthy, the
site does not answer, the disk passes 85%, a backup is missing or a certificate is near expiry. It repeats every 6
hours while the problem lasts, and texts once more when it clears.

Every **Monday at 08:00** it texts that it is still watching. **If that text does not come, the watcher or the whole
server is down**: the one thing it cannot text about.

### Office addresses and the rate limits

The web server limits each visitor's internet address: 60 sign-in steps a minute (about 20 people signing in), 30
public-page calls and 600 console calls. An office where many staff share one address can hit that. To exempt it, ask
the office's internet provider for its fixed address, put it in `RATE_LIMIT_EXEMPT` in `.env` (in quotes,
space-separated, e.g. `"196.41.0.10 41.59.12.0/28"`), then apply it:

```bash
ssh deploy@SERVER_IP 'cd platform && ./remote-release.sh --rollback "$(cat RELEASED)"'
```

The public pages stay limited for everyone.

### Change the web address

1. Change `APP_DOMAIN` in `.env`.
2. Change the Turnstile widget's hostname in Cloudflare.
3. Add the DNS `A` record for the new name.
4. Release a new version.

Everyone signs in once more. Nothing else changes.

---

## Part 7 — The sign-in

The sign-in is part of the backend. Logins are managed in the console (Part 6, "Add people"); these are the few things
done on the server.

### How it behaves

- **One page: username and password together.** Every refusal reads the same ("The username or password isn't
  right"), so the page never tells anyone whether a username exists.
- **Then a six-digit code, texted to everyone:** staff at the phone on their staff record, agents and customers at the
  phone on their client record. Three wrong codes end that attempt.
- **Ten wrong passwords in 15 minutes pause that username.** Even the right password is refused meanwhile, with the
  same message. It lifts on its own; a successful "Forgot your password?" lifts it at once.
- **Passwords:** 8 to 64 characters, not the username, not one of the last three.
- **Sessions** last at most 10 hours. The console signs out after 30 idle minutes.

### Read the sign-in history

Every sign-in, failure, pause, password change and reset is recorded. There is no screen for it yet; on the server:

```bash
ssh deploy@SERVER_IP
sudo -u postgres psql -d lifeplatform -c "SELECT at, username, kind, ip FROM login.sign_in_event
  WHERE lower(username) = lower('asha.juma') ORDER BY at DESC LIMIT 30"
```

`FAILED` is a wrong username or password; `REFUSED_LOCKED` a try while paused. Many `FAILED` from one `ip` across
different usernames means someone is guessing.

### Rotate the signing key

Sign-in tokens are signed with one key, stored in the database and encrypted with `LOGIN_KEY_ENCRYPTION_KEY`.

**Routine change** (nobody is signed out):

```bash
ssh deploy@SERVER_IP
sudo -u postgres psql -d lifeplatform -c "UPDATE login.signing_key SET retired_at = now() WHERE retired_at IS NULL"
sudo systemctl restart platform-backend
```

**If the key may have leaked** (for example a lost backup together with `LOGIN_KEY_ENCRYPTION_KEY`, or a departed
administrator): delete it instead. Its tokens stop working, and anyone signed in signs in again:

```bash
sudo -u postgres psql -d lifeplatform -c "DELETE FROM login.signing_key"
sudo systemctl restart platform-backend
```

### Lost the key-encryption key

If `LOGIN_KEY_ENCRYPTION_KEY` is lost or changed, nobody can sign in, and the backend's log says "is
app.login.key-encryption-key the value it was stored with?".

- **You have the old value:** put it back in `.env`, then `./remote-release.sh --rollback "$(cat RELEASED)"`.
- **It is gone for good:** keep the new value, delete the stored keys as above, and restart. Everyone signs in again;
  no data is lost.

---

## Part 8 — If the server is lost

This path has not been rehearsed yet. The pieces it uses (release, fetch, restore) are each checked in Part 4; try the
whole of it once on a spare server before you need it.

1. Create a new server and do Part 3, Steps 1 to 5. In Step 3, put back `BACKUP_CRYPT_PASSWORD`,
   `LOGIN_KEY_ENCRYPTION_KEY` and `POSTGRES_PASSWORD` from the password manager instead of the generated ones.
2. Release the same version that was running.
3. Bring the latest backup back and restore it over the empty platform:

   ```bash
   ssh deploy@SERVER_IP 'cd platform && ./fetch-backup.sh'               # pick the newest
   ssh deploy@SERVER_IP 'cd platform && ./fetch-backup.sh daily/STAMP'
   ssh deploy@SERVER_IP 'cd platform && ./restore.sh backups/STAMP'
   ```

4. Do Part 4's checks again.

Anything entered after that backup was taken is gone, which is why the backups are nightly and the off-server copy
matters.

---

## Part 9 — When something goes wrong

### The release stopped

The last `==` heading names the stage; the lines under it say why.

| Message | Meaning | What to do |
|---|---|---|
| `Uncommitted changes` | Your copy of the code has unsaved edits | Commit or stash them, release again |
| `Tag v1.x.0 already exists` | That version number was used | Use the next number |
| `deploy/release.env is missing`, or `TURNSTILE_SITE_KEY is empty` | Step 5 not done | Do Step 5 |
| `Set FIRST_ADMIN_PASSWORD and FIRST_ADMIN_PHONE in .env` | The first release needs the first administrator | Fill them (Step 3), release again with a new number |
| `Set LOGIN_KEY_ENCRYPTION_KEY in .env` | The `.env` is older than the platform's own sign-in | Add `LOGIN_KEY_ENCRYPTION_KEY=` with `openssl rand -base64 48`, copy it to the password manager, release again |
| A setting "not found" or "command not found" somewhere odd | A value with a space has no quotes in `.env` | Put quotes around it |
| `Caddy cannot load ...` | The web server's configuration does not load | The lines above give Caddy's reason |
| `... did not become ready in three minutes` | A service would not start | The log printed under it gives the reason, usually a missing or test value in `.env` |

### The smoke check failed

| Message | Meaning |
|---|---|
| `does not serve the console` | The web server is not answering: DNS not pointing here yet, or caddy not running |
| `/api without a token answered …, expected 401` | The web server cannot reach the backend |
| `the backend does not report itself UP` | The backend started, but something it needs is unhealthy. Read its log |
| `the sign-in does not report issuer …` | The sign-in names an address other than `APP_DOMAIN`, so every sign-in would fail. Release again; if it persists, the web server is not passing the address on |
| `the sign-in page answered …` | The web server is not forwarding the sign-in pages to the backend |
| `… /login/dev-token answered 200` | A developers-only way to get tokens is on. It must never be |
| `… /api/internal/ answered …` | An internal path is reachable from the internet. It must not be |
| `dev test users exist` | Developer test logins, with a password everyone knows, are on this server. Close each: `sudo -u postgres psql -d lifeplatform -c "UPDATE login.account SET active = false WHERE username = 'NAME'"` |
| `the installed Caddy has no rate limiting` | The web server was built without its limits. Run `./install-caddy.sh` on the server, then release again |
| `the watcher's timer … is not active` | The watcher is not running. `sudo systemctl enable --now platform-watch.timer` |
| `ALERT_PHONES is empty in .env` | The watcher has nobody to text. Fill it (Step 3), release again |

### People cannot sign in

| Symptom | Look at |
|---|---|
| **Everyone** is refused | The address in the browser must be exactly `APP_DOMAIN`. Then the backend's log |
| **One person** is refused with the right password | Ten wrong tries in 15 minutes pause the username. Read their sign-in history (Part 7). Paused again and again without having tried means someone else is guessing |
| **No code arrives** | Staff: their phone in Administration › Users. Agents and customers: the phone on their client record. While testing, the number must be in `SMS_GATEWAY_ALLOWED_RECIPIENTS`. Communications › Messages sent gives the reason |
| **Pressing Sign in just shows the empty page again** | The page was open across a release or restart. Type the username and password again |

---

## Part 10 — Every setting in `.env`

**Generated** means `bootstrap-server.sh` filled it. Do not change it, except to restore it after losing the server.

| Setting | Who fills it | What it does |
|---|---|---|
| `APP_DOMAIN` | you | The one address everyone uses |
| `ACME_EMAIL` | you | Certificate warnings from Let's Encrypt |
| `CADDY_GLOBAL_OPTIONS` | leave empty | For test servers only |
| `RATE_LIMIT_EXEMPT` | you, optional | Office addresses that skip the sign-in and console limits |
| `PLATFORM_TENANT_ID` | generated | The insurer's identity inside the platform |
| `POSTGRES_PASSWORD`, `APP_DB_PASSWORD` | generated | Database passwords. **Keep a copy of `POSTGRES_PASSWORD`** |
| `LOGIN_KEY_ENCRYPTION_KEY` | generated | Protects the sign-in's signing keys. **Keep a copy** |
| `OBJECT_STORE_ACCESS_KEY`, `OBJECT_STORE_SECRET_KEY` | preset, generated | The document store's keys |
| `MOBILE_MONEY_CALLBACK_HMAC_SECRET` | generated | For the (simulated) mobile-money connection |
| `TURNSTILE_SECRET` | you | Turnstile's secret key. Required |
| `PUBLIC_VISIT_SECRET` | generated | Signs public-page visits |
| `PUBLIC_QUOTE_ENABLED` | leave `false` | The public quote link, off until wanted |
| `SUPPORT_PHONE` | you | Given to customers in security texts. Required |
| `ALERT_PHONES` | you | Who the watcher texts. Required |
| `STAFF_SIGN_IN_CODE` | leave `true` | The texted code at every sign-in. The backend refuses to start with it off |
| `SMS_GATEWAY_BASE_URL` | leave | NextSMS's address |
| `SMS_GATEWAY_AUTHORIZATION` | you | NextSMS's key, in quotes |
| `SMS_GATEWAY_SENDER_NAME` | you | The approved sender name |
| `SMS_GATEWAY_LIVE` | leave `true` | Sends real texts |
| `SMS_GATEWAY_ALLOWED_RECIPIENTS` | you | Test numbers while setting up; **empty at go-live** (Part 5) |
| `MAIL_ENABLED` and the other `MAIL_` settings | leave `false` and empty | Email is not used |
| `BACKUP_S3_ENDPOINT`, `_ACCESS_KEY`, `_SECRET_KEY`, `_BUCKET` | you | Off-server backup storage. Empty keeps backups on the server only, and `backup.sh` warns every night |
| `BACKUP_CRYPT_PASSWORD` | generated | Encrypts the off-server copies. **Keep a copy** |
| `FIRST_ADMIN_PASSWORD`, `FIRST_ADMIN_PHONE` | you, for the first release only | The first administrator. **Delete after the first sign-in** |
| `FIRST_ADMIN_HOME_BRANCH` | you | The first administrator's branch |

After any change to `.env`, apply it with a release, or with
`./remote-release.sh --rollback "$(cat RELEASED)"` on the server.

---

## Known limits today

- **Mobile money is simulated** (Part 1).
- **One backend, one server, no staging copy.** Test a release at a quiet hour, knowing rollback is one command.
- **Every sign-in depends on SMS.** If the gateway is down, nobody signs in, and the watcher's texts go through the
  same gateway.
- **A dead server cannot text.** Missing the Monday 08:00 text is the sign.
- **Sign-in history has no screen yet** (Part 7).

---

## Words used in this guide

| Word | Meaning |
|---|---|
| **Service** | One program the server keeps running, such as the database or the backend |
| **Release** | One version of the whole platform, named like `v1.2.0` |
| **Rollback** | Putting the previous release back |
| **Smoke check** | Quick automatic checks at the end of a release |
| **`.env`** | The settings file on the server: addresses, passwords, keys |
| **Allowlist** | The numbers allowed to get texts while testing |
| **Signing key** | The key every sign-in token is signed with |
| **Caddy** | The web server; it also gets the HTTPS certificates |
| **Watcher** | The server's own check, every 5 minutes, that texts the on-call phones |
