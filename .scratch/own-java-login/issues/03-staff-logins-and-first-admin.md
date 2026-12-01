# 03: Staff logins managed in-process, and the first administrator

Status: ready-for-agent

**What to build:** an in-process `StaffLogins` adapter replacing `AuthentikStaffLogins`: create, open/close (closing ends sessions and refresh tokens at once), temporary password by SMS (must change at next sign-in). The "set a new password" page from the approved draft, with the rules: 8+ characters, not the username, not the temporary password.

**First administrator:** `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE` create `platform.admin` on a start with no staff login (no forced change); ignored once any staff login exists. `ProductionSettingsGuard` refuses a start with no staff login and either setting missing.

Spec: "Login accounts", "Behaviour", "First administrator".

**Blocked by:** 02

- [ ] Users screen: create a staff login, issue a temporary password, the person must set a new one at sign-in
- [ ] Closing a staff login signs them out within one token refresh
- [ ] A fresh database with the two settings gets `platform.admin`; a second start with other values changes nothing
- [ ] The production guard refuses the missing-settings start

## Comments
