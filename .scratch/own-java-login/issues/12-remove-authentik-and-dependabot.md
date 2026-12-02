# 12: Remove Authentik; Dependabot alerts on

Status: done

**What to build:** delete the Authentik compose services, blueprints, `deploy/authentik/`, `deploy/server/install-authentik.sh`, `AuthentikClient` and every remaining `Authentik*` class, `AUTHENTIK_*` and webhook-secret settings, and the Authentik sections of `deploy/DEPLOYMENT-GUIDE.md` (rewritten for the login module: first-admin settings, key-encryption setting). Add `.github/dependabot.yml` (Maven + npm, alerts, no automatic PRs) and tell the user the repo-settings switch to turn on.

**Blocked by:** 11

- [x] `git grep -i authentik` finds only history notes (specs, memory)
- [x] The dev stack starts with no Authentik and everyone signs in
- [x] Dependabot file committed; user told the one switch

## Comments

**2026-12-02, done.**

- **Backend:** every `Authentik*` class, `AuthentikClient`, `OwnSignIn`, the two webhook controllers and their tests
  deleted. SecurityConfig decodes with our own keys only. `app.authentik`, `app.security` and the webhook secrets
  are gone from application.yml. ProductionSettingsGuard requires `app.login.issuer` to be a bare https origin.
  `AccessService` records imported roles as granted by `sign-in`, not `authentik`; no code read that value.
- **Console:** the revoke seed, `/oauth/revoke/` and the Authentik fallbacks are removed.
- **Dev:** the compose `authentik-server`/`authentik-worker` services and `CREATE DATABASE authentik` removed;
  `docker compose config` is valid (7 services).
- **Server:**
  - `deploy/authentik/`, `install-authentik.sh` and both systemd units deleted.
  - `remote-release.sh` writes `LOGIN_ISSUER=https://$APP_DOMAIN`, `LOGIN_KEY_ENCRYPTION_KEY`, `FIRST_ADMIN_*` and
    `PLATFORM_TENANT_ID`, and refuses a release without `LOGIN_KEY_ENCRYPTION_KEY` (or, the first time, without
    `FIRST_ADMIN_PASSWORD`/`FIRST_ADMIN_PHONE`).
  - The Caddyfile has one site. It forwards `/oauth2/* /.well-known/* /connect/* /userinfo /login /login/*` with the
    Host kept. It limits `POST /login` and `/login/*` to 60 a minute per address, office addresses exempt. CSP is
    'self' only.
  - `smoke.sh` checks: the issuer is the console's origin; `/login` answers 200; `/login/dev-token` is not 200;
    `/api/internal` answers 404; no dev users exist in `login.account`.
  - `add-user.sh` writes `login.account` with psql variables and a bcrypt from `caddy hash-password`. Its SQL was
    tried on dev in a rolled-back transaction: a quote in a name works, and a case-different duplicate is refused.
  - Backup, restore, status, watch, bootstrap and release now handle one database and one address.
  - `restore.sh` refuses a dump with no `login` schema.
- **Docs:** DEPLOYMENT-GUIDE rewritten (Part 7: how the sign-in behaves, reading sign-in events, rotating the
  signing key, a lost key-encryption key). Also updated: deploy/README, README, PRODUCT, frontend ARCHITECTURE and
  backend docs 07/09/10. The 2026-11-06 audit is left as history.
- **Dependabot:** `.github/dependabot.yml` for Maven (/backend) and npm (/frontend), with
  `open-pull-requests-limit: 0`. The switch is GitHub › Settings › Code security › Dependabot alerts (with the
  dependency graph); leave "Dependabot security updates" off.
- **Checked:**
  - affected backend classes: 161, then another 49, ModularityTests included;
  - vitest src/auth + public: 58 passed; tsc clean;
  - dev backend `clean` rebuilt and restarted: all 10 e2e sign-in setups and both public specs pass;
  - `deploy/test/rate-limit-rehearsal.sh` PASSED against the real Caddyfile. Its first run caught a duplicate
    `@signin` matcher, now fixed;
  - `watch-test.sh` passed; shellcheck clean on the server scripts.
- **For the security audit (ticket 13):**
  - A RETIRED signing key keeps verifying tokens indefinitely: no pruning. The guide says to delete, not retire,
    after a suspected leak.
  - Discovery advertises the device-authorization endpoint, though no client uses that grant.
  - The second-tab-during-code-step state loss (from ticket 11).
