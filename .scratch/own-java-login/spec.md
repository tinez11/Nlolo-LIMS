# Our own Java login (B1): replace Authentik with Spring Authorization Server inside the backend

Status: approved design (grilled and confirmed by the user, 2026-12-01). Screens wait for the user's approval of the impeccable drafts.

## Why

All security logic in Java, in our own codebase, read and tested like the rest of the platform. Claude maintains it; there is no human Java developer. Authentik never reaches production: nothing has been deployed to a server yet, so this is a rebuild, not a user migration.

## Shape

- **Spring Authorization Server inside the backend** (Spring Boot 3.3.5 → `spring-boot-starter-oauth2-authorization-server`), as its own Spring Modulith module `login` with its own database schema `login`. No new service on the server.
- The library does the protocol: authorization code + PKCE, signed JWTs, refresh tokens, revocation, OIDC discovery and end-session. Our code holds the business rules.
- **Signing keys** are stored in the database (encrypted at rest with a key from settings), so a restart signs nobody out. Key rotation: a new key can be added; old keys stay published until their tokens have expired.
- **Two filter chains** in the one app: the authorization server's (login pages, session cookie, CSRF on) and the existing resource-server chain (stateless, bearer). The resource-server chain keeps `X-Workspace`, `WorkspaceFilter`, `TenantContextFilter` unchanged.
- **The console barely changes:** `VITE_AUTH_ISSUER` points at the backend's issuer; `react-oidc-context` stays. The `/oauth/revoke/` proxy is no longer needed (same server answers CORS for the console origin). `changePasswordUrl()` points at our page.

## Tokens (claims carried over exactly)

| Claim | Source |
|---|---|
| `sub` | login account UUID (the platform's existing references to the login id keep working: dev data is re-seeded) |
| `roles` | the login's workspaces: `staff`, `agent`, `customer`, `regulator` |
| `tenant_id`, `party_id`, `home_branch`, `job_roles` | login account columns, as Authentik's `lifeplatform` scope gave them |
| `preferred_username`, `auth_time`, `aud` (= console client id) | standard |

Lifetimes carried over: access token 5 minutes, refresh token 30 minutes idle, sign-in session 10 hours (the console's `sessionCap.ts` stays). **Changed (approved): refresh-token rotation on** — each refresh issues a new refresh token and the old one stops working (closes audit M6).

Scopes: `openid profile offline_access lifeplatform`, as today. One registered client: the console (public client, PKCE required, redirect URIs from settings).

## Login accounts

Table `login.account`: id (UUID = `sub`), username (the phone for agents/customers; staff usernames as today), password hash (bcrypt via Spring's `DelegatingPasswordEncoder`), active, must-change-password, workspaces, tenant, party, home branch, job roles, phone, created/changed times. `login.password_history` keeps the last 3 hashes. `login.sign_in_event` records sign-ins, failures, lockouts, resets, password changes (no staff screen yet).

The existing ports keep their meaning and get in-process adapters instead of the Authentik ones: `StaffLogins`, `AgentLogins`, portal `CustomerAccounts`, `ResetLogins`, and the shared workspace-logins logic (one login per person matched by `party_id`; revoking the last workspace closes the login; revoking ends that person's sessions and refresh tokens).

## Behaviour (everything carries over; changes marked)

- **Sign-in is one page, username and password together (user, 2026-12-01; was two pages).** One message for every refusal: "The username or password isn't right." A wrong username, a wrong password and a locked login read exactly the same, and neither field is marked.
- **Lockout — changed:** **10** wrong passwords within 15 minutes since the last successful sign-in lock the login; it ends on its own when those failures are older than 15 minutes. A locked login never has its password checked (the right password is refused too), and nothing reveals the lock: the page reads as for a wrong password, as today. A made-up username locks exactly as a real one. **New: a successful SMS reset clears the lock.** No Unlock button.
- **Staff SMS sign-in code:** after the password, staff only; 5 an hour, 1 a minute per person (the existing `StaffSignInCodes` caps); the code goes to the staff record's phone. `STAFF_SIGN_IN_CODE` off is refused in production, as today. Messages carried over: "No phone number is on file for you. Ask an administrator." and "Too many codes. Wait a minute and try again."
- **Password rules:** at least 8 characters; not the username; not the temporary password given; **new: not one of the last 3.**
- **Must change password** after an administrator's temporary password or a fresh login.
- **Reset:** the public `/reset` page (console, Turnstile) is unchanged; the six-digit SMS code leads to our "set a new password" page instead of Authentik's recovery link. Staff can't reset their own password; administrators reset staff by SMS temporary password, as today.
- **"Password changed" SMS** after every password set by the person themselves (not by an administrator), in the person's language, as `PasswordChangedNotices` does today — now called in-process, no webhook.
- **Change password** (from the console) asks for the current password and a new one twice, then signs the person's other devices out and returns to the page they came from (path only).
- **Sign-out** revokes the tokens and ends the session.
- **Pages in English and Swahili — new.** Thymeleaf templates, the current green branded look with the photo. Language from a choice on the page, defaulting to the browser's.
- **The webhook endpoints go:** `/internal/password-changed`, `/internal/staff-sign-in-code/sms`, `/internal/staff-sign-in-code/check`, their bearer secrets and the `/internal/` bearer-resolver exception.

## First administrator

Before the first start the user sets `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE`. On start, if no staff login exists, the backend creates `platform.admin` with them (no forced change). The first sign-in is that password plus the SMS code. Once any staff login exists the settings are ignored. The production guard refuses a start with no staff login and either setting missing.

## Screens (impeccable drafts first; nothing is built before the user approves)

1. Sign-in: username and password on one page (one message for a wrong username, a wrong password and a locked login)
3. Staff SMS code (send again, too many codes, no phone)
4. Set a new password (after reset or a temporary password)
5. Change password
6. Signed out; session expired
7. Error page
8. `/reset` hand-back to sign-in checked

## Removed

Authentik compose services, blueprints, `deploy/authentik/`, `deploy/server/install-authentik.sh`, `AuthentikClient` and every `Authentik*` adapter, the `/oauth/revoke/` proxy (Vite and Caddy), `AUTHENTIK_*` settings, Authentik sections of DEPLOYMENT-GUIDE.md. The e2e `signIn.ts` fills our pages; seed scripts create logins through the backend.

## Patching and checks

Dependabot alerts on (`.github/dependabot.yml`, Maven + npm, no automatic PRs). Before merge: full backend, vitest and e2e suites, a whole-branch review, and a written security audit of the login module (`backend/docs/security/`). The user tests everything themselves before go-live.

## Order

1. This spec and the tickets
2. Impeccable drafts → user's approval
3. Build on branch `own-java-login` (Authentik keeps running in dev)
4. Cut over console and e2e
5. Delete Authentik
6. Full suites, whole-branch review, security audit
7. Merge; then the Debian rehearsal on B1
