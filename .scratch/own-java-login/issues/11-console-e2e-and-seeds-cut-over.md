# 11: Console, e2e and seed scripts cut over

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** the console points only at our issuer; `changePassword.ts`, `signOut.ts`, comments and settings lose Authentik. `frontend/e2e/signIn.ts` fills our pages; API tokens for e2e and seeds come from a dev-only path (never in production). `seed-lib.sh` creates logins through the backend; dev users keep their usernames, passwords and `party_id`s.

**Blocked by:** 10

- [ ] A full dev re-seed from an empty database signs every dev user in -- NOT run yet: the dev logins were made on the existing dev database and every sign-in setup passed; the from-empty re-seed is owed at ticket 13's gate
- [x] The affected e2e specs pass at one worker
- [ ] No console file mentions Authentik -- the Authentik fallbacks (revoke seed, change-password and sign-out) and history comments remain; they go with ticket 12

## Comments

**2026-12-01, done.**
- **Our own sign-in is now the default everywhere:** the backend's `app.security.issuer` defaults to `app.login.issuer` (AUTHENTIK_ISSUER only overrides, until ticket 12), and the console's `ISSUER` defaults to its own origin -- no setting at all in dev or on the server. The console's sign-in error no longer says "Check that Authentik is running".
- **Dev token endpoint** (`DevTokens`, `/login/dev-token`): a dev user's password through the same lock-guarded check, a token with the same claims, issuer and audience as the console's (an hour). Only with `app.login.dev-tokens=true` (the local profile); ProductionSettingsGuard refuses it (new test).
- **Dev logins** (`backend/scripts/dev-logins.sql`, via seed-lib's `ensure_dev_logins`): the blueprint's 16 dev users, password devpassword; a staff login takes its staff record's existing id (checked: every dev staff login matched, so no duplicate staff records); safe to re-run. `token_for` uses the dev token endpoint; `set_party_id` updates the login row. hazina-demo.mjs too. On dev the four party ids were set (agent.senior, agent.junior, customer.owner, customer.other).
- **FirstAdministrator** now asks nothing of the database outside production unless FIRST_ADMIN_PASSWORD is set: with our own sign-in the default, test contexts without login tables started it. Checked: PortalAccessIntegrationTest, AccessAdministrationIntegrationTest, AccessIntegrationTest, DistributionContractTest, ActuatorExposureTest, FirstAdministratorTest, ProductionSettingsGuardTest (104 + 14) pass under the new default.
- **e2e:** `signIn.ts` fills the one sign-in page on the console's own address; `apiToken` and `globalSetup` use the dev token endpoint; the public specs follow our code page and our new-password page. **Ran:** every sign-in setup (10) + both public specs (staff SMS code; forgot password end to end: a new agent, the /reset code from the mock gateway, our "Choose a new password", "Password saved", signed in with it) -- 12 passed; staff-policies + staff-underwriting (two sessions, reloads) 17 passed; the agents project 11 passed. Vite ran with NO issuer setting. vitest src/auth + public 60, tsc clean.
- **Trap:** a bulk sed over `e2e/*.ts` rewrote ~90 files' line endings only; restored with git checkout (only files whose diff ignoring CR was empty). Commit explicit paths.
- **Left for ticket 12:** the Authentik branches still in the console (revoke seed, change-password and sign-out fallbacks), the `/oauth/revoke/` proxy, AUTHENTIK_* names, the Authentik adapters and webhooks.
