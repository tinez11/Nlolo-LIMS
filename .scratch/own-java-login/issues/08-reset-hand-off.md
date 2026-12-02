# 08: Password reset hands off to our page, and clears the lock

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** an in-process `ResetLogins` replacing `AuthentikResetLogins`: the `/reset` page's six-digit code leads to our "set a new password" page through a one-time, 15-minute link (never texted). Staff logins are never reachable. **New:** a successful reset clears the lockout.

Spec: "Behaviour" (reset).

**Blocked by:** 03, 05

- [x] An agent resets by code, sets a new password, signs in
- [x] A locked login is open again after a successful reset
- [x] A staff number gets the same unsent-code behaviour as an unknown number
- [x] The link works once and expires after 15 minutes

## Comments

**2026-12-01, done.**
- **RecoveryIntegrationTest 6** (real Postgres and pages): the switch wires OwnResetLogins, which finds open agent and customer logins and never a staff login, one with no party, an unknown or a closed one; a locked customer's link (`http://localhost:5173/login/reset/<secret>`) leads off its own address to "Choose a new password", saving shows "Password saved", texts the person once, records PASSWORD_RESET, and the lock is gone (the new password signs in at once); a link works once; it expires after 15 minutes; a newer link retires the older; the page is closed without a link. PasswordResetsTest 9 (the /reset code rules, unchanged) and ModularityTests pass.
- **Not run live end to end:** the public `/reset` page texts the code to the client record's phone, and the dev data has no client whose phone is the allowed test number. The e2e `public-password-reset` spec covers it after ticket 11's re-seed. The dev backend runs this code (`/login/reset/<anything>` answers the expired page).

Built:
- `login.recovery_link` (V4): SHA-256 of a 32-byte secret, 15 minutes, used once (an UPDATE ... RETURNING claims it); a newer link retires older ones.
- `LoginAdministration.findResettable` / `recoveryLink`; `omnichannel.infrastructure.OwnResetLogins` replaces AuthentikResetLogins behind the switch.
- `RecoveryPage`: the link is used on opening and the browser leaves its address at once; 10 minutes to choose; then `Passwords.setOwn` (the text), PASSWORD_RESET (ends the lock), every device signed out, "Password saved". A login closed or turned staff meanwhile can't finish.
- The new-password page serves both cases (`mode` temporary or reset); `login/notice.html` holds the one-message pages (link expired, password saved; ticket 09 adds signed out and session ended).
