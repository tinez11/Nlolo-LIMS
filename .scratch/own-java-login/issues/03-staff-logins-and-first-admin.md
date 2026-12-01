# 03: Staff logins managed in-process, and the first administrator

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** an in-process `StaffLogins` adapter replacing `AuthentikStaffLogins`: create, open/close (closing ends sessions and refresh tokens at once), temporary password by SMS (must change at next sign-in). The "set a new password" page from the approved draft, with the rules: 8+ characters, not the username, not the temporary password.

**First administrator:** `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE` create `platform.admin` on a start with no staff login (no forced change); ignored once any staff login exists. `ProductionSettingsGuard` refuses a start with no staff login and either setting missing.

Spec: "Login accounts", "Behaviour", "First administrator".

**Blocked by:** 02

- [x] Users screen: create a staff login, issue a temporary password, the person must set a new one at sign-in
- [x] Closing a staff login signs them out within one token refresh
- [x] A fresh database with the two settings gets `platform.admin`; a second start with other values changes nothing
- [x] The production guard refuses the missing-settings start

## Comments

**2026-12-01, done.** Checked live (dev stack, our own sign-in on), through the real Users API as `staff.admin`:
- `POST /access/users` (no phone) made `staff.ticket3.45282` and returned the temporary password once.
- Signing in with it went to `/login/new-password`, NOT the console; opening `/oauth2/authorize` meanwhile went back to `/login` (the temporary password alone never signs anyone in).
- "short" + a different confirmation: the length rule and "The two passwords don't match." in red; the temporary password itself: "You've used this password recently". A good password reached the staff Dashboard with a refresh token.
- `PUT /access/users/{id}/active {false}`: 204; that person's refresh token then answered `invalid_grant`, and signing in again showed the one refusal (`/login?error`). That dev login is left closed.
- Tests: FirstAdministratorTest 5 (made once with the given password and phone, no forced change, every built-in role; never again once a staff login exists; production refuses a first start without the settings; dev skips; a short password refused), ModularityTests, AccessAdministrationIntegrationTest 13, AccessIntegrationTest 8, AuthentikStaffLoginsTest 7.

Built:
- `login.api.LoginAdministration` (create, temporary password, open/close, lookups), the login module's one public interface; `iam.infrastructure.OwnStaffLogins` uses it.
- **One switch for every login adapter:** `OwnSignIn.InUse` / `OwnSignIn.AuthentikInUse` (`app.security.issuer` equals `app.login.issuer` or not). Both go with Authentik (ticket 12).
- **Closing a login** deletes its authorizations (refresh tokens), expires its sign-in sessions (session concurrency on in both sign-in chains), and the token claims refuse a closed login.
- **Must choose a new password:** the success handler replaces the signed-in context with a pending change; `NewPasswordPage` signs the person in only after the new password is saved (fresh session id, session registered).
- **Password rules** in `Passwords`: 8+, not the username, not any of the last 3 (new `login.password_history`, V2; every password given counts, temporary ones too). Done here rather than in ticket 07 because this page needs it.
- **First administrator** (`iam.infrastructure.FirstAdministrator`): FIRST_ADMIN_PASSWORD, FIRST_ADMIN_PHONE, FIRST_ADMIN_HOME_BRANCH (DSM), PLATFORM_TENANT_ID. The release script's `add-user.sh platform.admin` step and the deployment guide change with ticket 12.
- Shared page parts in `templates/login/parts.html`; `SUPPORT_PHONE` reaches every page's foot.
- Dev: `login/V2` applied by psql.
