# 08: Password reset hands off to our page, and clears the lock

Status: ready-for-agent

**What to build:** an in-process `ResetLogins` replacing `AuthentikResetLogins`: the `/reset` page's six-digit code leads to our "set a new password" page through a one-time, 15-minute link (never texted). Staff logins are never reachable. **New:** a successful reset clears the lockout.

Spec: "Behaviour" (reset).

**Blocked by:** 03, 05

- [ ] An agent resets by code, sets a new password, signs in
- [ ] A locked login is open again after a successful reset
- [ ] A staff number gets the same unsent-code behaviour as an unknown number
- [ ] The link works once and expires after 15 minutes

## Comments
