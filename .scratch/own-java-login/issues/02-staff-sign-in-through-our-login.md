# 02: Staff sign in through our own login

Status: ready-for-agent

**What to build:** the `login` module (Spring Authorization Server inside the backend, schema `login`), and a staff member signing in to the console through it with the one sign-in page (username and password together) from the approved drafts.

- `login.account` table and Flyway migration; bcrypt via `DelegatingPasswordEncoder`
- Signing keys in the database, encrypted with a key from settings; published at the JWKS endpoint; a restart signs nobody out
- One registered client, the console: public, PKCE required, redirect URIs from settings
- Tokens carry `sub`, `roles`, `tenant_id`, `party_id`, `home_branch`, `job_roles`, `preferred_username`, `auth_time`, `aud`; access 5 min, refresh 30 min idle, session 10 h
- The resource-server chain trusts the new issuer; `SecurityConfigDecoderTest` keeps the issuer and audience checks
- Dev: the console's `VITE_AUTH_ISSUER` can point at either Authentik or ours, so Authentik keeps working until ticket 11

Spec: "Shape", "Tokens", "Login accounts".

**Blocked by:** 01

- [ ] A dev staff login signs in through the sign-in page and reaches the Dashboard
- [ ] The backend restarts and the console stays signed in
- [ ] A token from any other issuer, or with another audience, is refused
- [ ] `ModularityTests` passes with the new module

## Comments
