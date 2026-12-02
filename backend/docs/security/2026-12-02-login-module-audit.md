# Security audit — the platform's own sign-in (2026-12-02)

What this covers: the `login` module, the Spring Authorization Server inside the backend that replaced Authentik on
branch `own-java-login` (`.scratch/own-java-login`, tickets 01-12). It also covers the seams the sign-in touches: the
API's token check (`iam.infrastructure.SecurityConfig`), the console's auth code (`frontend/src/auth`), and the front
door (`deploy/web/Caddyfile`).

How: every class in `login/` and the pages' templates were read line by line, and the token check and the console's
auth were read in the branch diff. Each finding below was proven by a test that fails without its fix. It was checked
against the brief's list: brute force, code guessing, reset abuse, token replay, key handling, CSRF on the sign-in
pages, open redirects and username enumeration. No outside penetration test was done (the user's decision): the user
tests every journey before go-live.

## Summary

| # | Finding | Severity | State |
|---|---|---|---|
| A1 | An ID token was accepted as an API token | **High** | **Fixed** |
| A2 | Nothing on the server ended a sign-in after 10 hours; a refresh-token chain never ended | **Medium** | **Fixed** |
| A3 | Open redirect on Change password through a tab, newline or backslash in `return_to` | **Medium** | **Fixed** |
| A4 | A retired signing key verified tokens for ever | Medium | **Fixed** |
| A5 | Passwords over 72 bytes: bcrypt ignores the rest (CVE-2025-22228 in the Spring Security in use) | Low | **Fixed** (8-64 characters, 72 bytes) |
| A6 | Spring Boot 3.3.5 (Spring Security 6.3.4, Tomcat 10.1.31) is past its free support, with published advisories | Medium | **Open — the user's decision** |
| A7 | A wrong current password on Change password while locked counted as a new failure, prolonging the lock | Low | **Fixed** |
| A8 | The code page put the phone's last two characters into markup unescaped | Low | **Fixed** (digits only) |
| A9 | The wrong-code count is per code, not per sign-in | Low | Accepted (bounded by the send caps) |
| A10 | Discovery advertises the device-authorization endpoint, which no client may use | Info | Accepted |
| A11 | A second tab during the code step loses the first tab's place | Info | Accepted (UX, not security) |
| A12 | The lockout's count is not atomic: parallel tries can land a few past 10 | Info | Accepted |
| A13 | `login.account` carried a `tenant_id` with no row-level security (found by the full suite's catalog sweep) | Medium | **Fixed** (login V5) |

## High

### A1 — An ID token was accepted as an API token (fixed)

The API checked a bearer token's signature, issuer and audience. An ID token passes all three: the same key signs it,
for the same audience (the console). Our token customizer also gave ID tokens the platform's claims (workspaces,
tenant, party), so the API treated an ID token as a full API token. ID tokens live 30 minutes, where access tokens live
5. They also travel in an address: the console's sign-out sends `id_token_hint` in the query string, which can land in
browser history and proxy logs. So someone who picked up an ID token from a URL could call the API as that person
for up to half an hour.

**Fix:** the API accepts only tokens that carry `scope`, which every access token does and no ID token ever does
(`SecurityConfig.validator`).

**Proof:** `CodeFlowIntegrationTest.theApiTakesTheAccessTokenAndNeverTheIdToken` drives the real code flow. The real
access token works at the API; the real ID token gets 401. `SecurityConfigDecoderTest.anIdTokenIsNotAnApiToken` covers
the same at unit level. `ChangePasswordIntegrationTest.anApiCallLeavesTheSignInSessionAlone` now also asserts its
token is accepted, which closes a way that test could pass without proving anything.

## Medium

### A2 — No server-side end to a sign-in (fixed)

Authentik ended a session 10 hours after sign-in. Ours had only an idle timeout: a sign-in session used once every
10 hours lived for ever. A refresh token renewed at least every 30 minutes also never ran out. Rotation means each
token works once, but nothing ended the chain. Only the console's `sessionCap.ts` stopped at 10 hours, and someone
holding a stolen refresh token does not run the console.

**Fix:** `SignInLimit` holds the 10-hour limit in two places:
- the sign-in session records when the sign-in completed, and is ended once that is older than 10 hours;
- a refresh is refused once the sign-in the authorization came from (`auth_time` in its ID token) is older than
  10 hours.

`auth_time` is the sign-in session's last activity when the code was issued, so a chain started late in a session can
run up to 10 hours past it. That is still bounded, where before it was not.

**Proof:** `SignInLimitTest`; `CodeFlowIntegrationTest.noRefreshOnceTheSignInIsTenHoursOld` drives the real flow, ages
the stored sign-in and gets `invalid_grant`. With the check switched off, that test fails (tried).

### A3 — Open redirect on Change password (fixed)

`return_to` must be a page path on this address. The check refused `//host`, `/\host`, CR and LF, but not a tab.
Browsers drop tabs and newlines from an address, so `/<tab>/evil.example` became `//evil.example` and sent the person
off-site straight after they had typed their password. The same value fed the page's Cancel link.

**Fix:** no control character and no backslash anywhere, and at most 2,000 characters (`ChangePasswordPage.safe`).
**Proof:** `ChangePasswordIntegrationTest.itNeverSendsAnyoneOffThisAddress`.

The other places that send a browser somewhere were checked:
- After sign-in, the next address is the request the authorization server saved, on this origin.
- Sign-out goes only to addresses registered on the client.
- The recovery link is built from the configured issuer, never from the request.

Caddy replaces any `X-Forwarded-*` a visitor sends, so the Host the backend sees is the site's own.

### A4 — Retired signing keys verified for ever (fixed)

Rotating the key meant retiring it, but a retired key still verified tokens indefinitely. Retiring a key that had
leaked therefore did nothing.

**Fix:** a retired key verifies for one hour more, then never again. Every token it signed has expired by then.
**Proof:** `ChangePasswordIntegrationTest.aRetiredKeyStopsCheckingTokensAfterAnHour`.
`deploy/DEPLOYMENT-GUIDE.md` Part 7 still says to delete the key outright after a suspected leak, which takes effect
within the five-minute key cache.

### A6 — The framework is past its free support (open: the user's decision)

The backend is on Spring Boot 3.3.5 (October 2024). Its free support ended in mid-2025, and the libraries it brings
have since published advisories:
- Spring Security 6.3.4: CVE-2025-22228, the bcrypt one; A5 closes it in our code.
- Tomcat 10.1.31: several advisories, mostly denial-of-service and features we don't switch on.
- Spring Framework 6.1.

Dependabot (on from ticket 12) will list them exactly, once its alerts are switched on in the repository settings.

**Recommendation:** move to the current Spring Boot 3.5 patch release as its own piece of work, with the full backend
suite and e2e. It is a framework upgrade across the whole backend, not a login change, so it is not done here.

### A13 — Logins had no row-level security (fixed)

`TenantTableRlsCoverageIntegrationTest` sweeps the catalog for every table with a `tenant_id`. It found
`login.account` without row-level security, so within the API, one tenant's request could read every tenant's logins.

The usual fail-closed policy can't apply: a login is found by its username BEFORE anyone is signed in, with no tenant
set. **Fix** (`db-migrations/login/V5__account_rls.sql`):
- no tenant set (the sign-in pages and the token endpoint; `TenantAwareDataSource` resets the setting on every
  connection): every login is visible;
- a tenant set (any API request): only that tenant's logins are visible or writable.

Usernames stay unique across tenants through the index. **Proof:** `LoginAccountRlsIntegrationTest`, run as
`app_role` (the superuser skips row-level security).

## Low

### A5 — Passwords beyond 72 bytes (fixed)

bcrypt reads only the first 72 bytes. Two long passwords sharing those bytes would both work, and Spring Security 6.3.4
does not refuse them (CVE-2025-22228). **Fix:** a chosen password is 8 to 64 characters and at most 72 bytes in UTF-8.
A phone keyboard's accented or emoji characters take several bytes each. The page's rule now reads "8 to 64
characters" / "Herufi 8 hadi 64". `FIRST_ADMIN_PASSWORD` is held to the same rule. **Proof:**
`ChangePasswordIntegrationTest.aPasswordTooLongForTheHashIsRefused` (65 characters; 20 emoji = 80 bytes) and
`FirstAdministratorTest.aPasswordTooLongForTheHashIsRefused`.

### A7 — Change password prolonged a lock (fixed)

On the sign-in page, a try while locked is recorded as `REFUSED_LOCKED` and never counted. Change password recorded it
as `FAILED`, so someone at an unattended signed-in browser could keep a lock going indefinitely. **Fix:** the same
`REFUSED_LOCKED`. **Proof:** `ChangePasswordIntegrationTest.aTryWhileLockedDoesNotKeepTheLockGoing`.

### A8 — Phone ending in markup (fixed)

The code page shows "sent to the number ending 23" with the two characters inside `<strong>`, through `th:utext`. They
came from the staff record's phone as typed, so an administrator-entered phone ending in markup characters would have
been written into the page raw. **Fix:** digits only (`OwnSignInCodeTexts`).

### A9 — Wrong codes are counted per code (accepted)

Three wrong tries spend a code. "Send a new code" starts a new count, but sends are capped at 5 an hour and 1 a minute
per person, so at most about 15 guesses an hour fall on a space of a million codes. A code also lasts 5 minutes, and
the steps after the password close after 10.

## Information

- **A10** — Spring Authorization Server's discovery document lists a device-authorization endpoint. The console's client
  has no device grant, so any request there is refused. Hiding it is not supported in this version.
- **A11** — Opening the sign-in in a second tab during the code step replaces the first tab's place in the steps. The
  first tab is sent back to the sign-in. Nothing is bypassed.
- **A12** — The lock counts failures, then decides. Two tries at the same instant can both be counted before either
  locks, so a burst can land a few past 10. Caddy limits sign-in posts to 60 a minute per address.

## The brief's list, item by item

| Area | How it stands |
|---|---|
| **Brute force** | 10 wrong passwords per username in 15 minutes pause it. A made-up username pauses the same way, so the lock tells nobody which usernames exist. A pause ends by itself, or at once with a successful reset. Tries while paused are not counted, on both pages (A7). At the edge, 60 sign-in posts a minute per address. Everyone -- staff, agents and customers -- also needs the code texted to their phone. |
| **Code guessing** | Six digits, 5 minutes, 3 wrong tries spend a code, 5 sends an hour (A9). Only a SHA-256 of the code is kept, in the session, and compared in constant time. |
| **Reset abuse** | `/reset` behind Turnstile and 30 calls a minute per address. Code caps per number. An unknown number answers exactly as a real one. Staff are never reachable. The link holds 32 random bytes, works once for 15 minutes, only its hash is stored, and a newer one retires the older. The page it opens lasts 10 minutes. A reset ends every session and refresh token. |
| **Token replay** | Access tokens 5 minutes. Refresh tokens rotate and have a 30-minute idle life, the chain now ending at 10 hours (A2). Only access tokens open the API (A1). Closing a login deletes its authorizations and ends its sessions, and no token is minted for a closed login. |
| **Key handling** | RSA-2048 signing keys in the database, private half AES-256-GCM-encrypted under `LOGIN_KEY_ENCRYPTION_KEY` (generated, 64 characters). One key signs at a time. Retired keys stop verifying after an hour (A4). The guide covers rotation and a lost encryption key. |
| **CSRF on the sign-in pages** | Spring Security's CSRF tokens on every form. The only exemptions are the OAuth endpoints, which PKCE and the code protect, and the dev-token endpoint, which production refuses to have. The sign-in cookie is HttpOnly, SameSite Lax, and Secure in production. Framing is refused, by Caddy and by Spring. |
| **Open redirects** | A3 fixed; the other places a browser is sent are listed under A3. |
| **Username enumeration** | One message for every refusal. Equal work for every refusal: an unknown username is hashed against a dummy, a locked login's password is still hashed, and a closed login is judged only after its password. The lock and `/reset` answer the same for real and made-up names. |

## Already sound (checked, nothing to change)

- **PKCE:** required on the console's client, and the console is a public client with no secret to leak.
- **Passwords:** checked in exactly one place, `LockingAuthenticationProvider`, with no second `AuthenticationProvider`
  or `UserDetailsService` that could bypass the lock.
- **Session fixation:** the session id changes at sign-in. The API's chain never touches the sign-in session.
- **First administrator:** made only when no staff login exists. Its two settings are never read again.
- **Dev token door:** off unless `app.login.dev-tokens`; ProductionSettingsGuard refuses it, and `smoke.sh` checks
  from outside.
- **Tokens in the console:** held in memory only. Only the PKCE verifier touches `sessionStorage`.

## Addendum — review of the same day's later changes (2026-12-02, evening)

Reviewed: the changes merged after the audit, up to f04a142d.
- Phone usernames typed any way (`login.api.PhoneUsernames`).
- The texted code for agents and customers.
- The expired-form redirect.
- Emailed set-password links removed.
- `LOGIN_PROVIDER` refusals are 409.
- Staff client registration.

| # | Finding | Severity | State |
|---|---|---|---|
| B1 | `deploy/server/add-user.sh` stored a phone username as typed (`0712…`), but the sign-in looks numbers up as `+255…`: such a login could never sign in | Low | **Fixed** (the script stores the same form) |
| B2 | Staff can now register a client and later name any agent of record at issue, which is what commission follows | Info | Accepted: the API already allowed both; issue needs a case decided by another person; the choice is recorded on the policy and in the activity log; commission payouts need two people |
| B3 | Every sign-in -- staff, agents, customers -- now depends on the SMS gateway: while it is down nobody can sign in, and the watcher texts its alerts through the same gateway | Info | Accepted (the user's decision); deploy/GO-LIVE-READINESS.md lists it under "Known and accepted" |

**Checked and sound:**
- **Phone usernames:** the stored form is chosen when a login is created, so `0712…` and `+255712…` can never be two logins.
- **Lockout:** failures are counted under the stored form; a test proves 5 guesses as `0…` plus 5 as `+255…` still pause the number.
- **Sign-in code:** sent only after the right password, to the phone on the person's own record (the login's party, never one from the request), under the same caps.
- **Expired-form redirect:** it goes to the request's own path, which only ever matches the sign-in's paths; Spring's firewall refuses `//` and `..`.
- **409:** the response says only what the person can act on.
- **Staff registration:** the screen is behind `clients.edit`, and so was the endpoint behind it, already.

A6, the Spring Boot upgrade, is still open.
