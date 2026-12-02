# 02: Staff sign in through our own login

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** the `login` module (Spring Authorization Server inside the backend, schema `login`), and a staff member signing in to the console through it with the one sign-in page (username and password together) from the approved drafts.

- `login.account` table and Flyway migration; bcrypt via `DelegatingPasswordEncoder`
- Signing keys in the database, encrypted with a key from settings; published at the JWKS endpoint; a restart signs nobody out
- One registered client, the console: public, PKCE required, redirect URIs from settings
- Tokens carry `sub`, `roles`, `tenant_id`, `party_id`, `home_branch`, `job_roles`, `preferred_username`, `auth_time`, `aud`; access 5 min, refresh 30 min idle, session 10 h
- The resource-server chain trusts the new issuer; `SecurityConfigDecoderTest` keeps the issuer and audience checks
- Dev: the console's `VITE_AUTH_ISSUER` can point at either Authentik or ours, so Authentik keeps working until ticket 11

Spec: "Shape", "Tokens", "Login accounts".

**Blocked by:** 01

- [x] A dev staff login signs in through the sign-in page and reaches the Dashboard
- [x] The backend restarts and the console stays signed in
- [x] A token from any other issuer, or with another audience, is refused
- [x] `ModularityTests` passes with the new module

## Comments

**2026-12-01, done.** Checked live against the dev stack (Authentik not running), console on `VITE_AUTH_ISSUER=http://localhost:5173`, backend on `AUTHENTIK_ISSUER=http://localhost:5173`:
- `/staff` sent the browser to `/login` on the console's own address. A wrong password showed the one message with the username kept; `staff.admin` / `devpassword` reached the staff Dashboard as Asha Admin.
- Tokens: `sub` = the login's id (the existing iam staff record), `roles` [staff], `tenant_id`, `preferred_username`, `name`, `aud` lifeplatform-spa, `iss` http://localhost:5173; the ID token carries `sid` and `auth_time`.
- Refresh: a refresh token is issued to the console; each refresh gives a new one and the old one answers `invalid_grant`.
- Restart: after a backend restart the latest refresh token still worked and the API accepted the new access token (200); no token 401.
- Tests: PublicClientRefreshTest 7, SecurityConfigDecoderTest 7 (3 new: our keys accept, refuse another issuer, refuse another audience), ProductionSettingsGuardTest 13 (2 new), ModularityTests, NoCrossModuleJoinTest, ReportingSqlStaysInSchemaTest, MigrationScriptCoverageTest, the iam package and the security/actuator integration tests (83 in all, 0 failures); vitest src/auth 52; tsc clean.

Built:
- **The `login` module:** `login.account`, `login.signing_key` (private halves AES-GCM under `LOGIN_KEY_ENCRYPTION_KEY`) and `public.oauth2_authorization` (Spring's JDBC service names it without a schema). `migrate.sh` lists the module.
- **One origin:** the issuer is the console's address. Vite forwards `/oauth2`, `/.well-known`, `/connect`, `/userinfo` and `/login` with the browser's Host kept; Caddy must do the same on the server (ticket 12). The console needs no CORS. The backend checks its own tokens in process (`SecurityConfig.ownDecoder`), no network call.
- **Public-client refresh:** Spring Authorization Server 1.3 gives a public client no refresh token; `PublicClientRefresh` adds one for the console's refresh and revoke only, with rotation on.
- **The sign-in page:** Thymeleaf, from the approved draft, English and Swahili (`?lang=`, a cookie, else the browser's language). Assets under `/login/`.
- **Trap found:** claims stored as `List.of`/`toList()` broke every refresh (Spring's Jackson allowlist refuses the JDK's immutable lists): claims are `ArrayList`s.
- **Dev:** the dev database's Flyway history is behind (billing V19 fails), so `login/V1` was applied with psql by hand, as dev migrations are. The one dev login is `staff.admin` (account id = its iam user id, password devpassword); the others come with tickets 3, 4 and 11.
- `server.forward-headers-strategy: framework` in the base profile too (prod already had it) and a `LP_SIGNIN` session cookie, secure in prod.
