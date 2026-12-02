# 07: Change password, password history, and the "password changed" text

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** the Change password page from the approved draft (current password, new twice), reached from the console's `changePasswordUrl()`; afterwards other devices are signed out and the person returns to the page path they came from. `login.password_history`: a new password can't be any of the last 3. `PasswordChangedNotices` called in-process after any password the person sets themselves (never an administrator's); remove `/internal/password-changed` and its secret.

Spec: "Behaviour".

**Blocked by:** 03

- [x] Change password from the console, return to the same page, other browser signed out
- [x] Reusing any of the last 3 is refused with the draft's wording
- [x] The person gets one "password changed" SMS in their language; an administrator's temporary password sends none

## Comments

**2026-12-01, done.**
- **Live (dev, our own sign-in on, SMS to the local mock with only a test number allowed):** `agent.senior@example.tz` signed in at `/agents`, opened `/agents/policies`, pressed the console's own **Change password** button: our page at `/login/change-password?return_to=%2Fagents%2Fpolicies`; changed the password and came back to `/agents/policies`; a reload stayed signed in with no password asked. Recorded PASSWORD_CHANGED; the "password changed" text went to the agent's client phone (+255712345680) and was stopped by the test allowlist, as meant. The dev password was set back to devpassword afterwards.
- **ChangePasswordIntegrationTest 5:** not signed in goes to sign-in first; the right current password changes it, texts the person once, deletes every refresh token, and the old password then fails while the new one works; a wrong current password changes nothing and texts nobody; the rules apply (last 3, length); `return_to` never leaves this address (`//evil...`, `https://...`, `/\...` all go to `/`). SignInCodeIntegrationTest 5 and ModularityTests still pass; vitest changePassword 3.

Built:
- `ChangePasswordPage` (`/login/change-password`): current password, new twice, the rules; then the text, every OTHER device signed out (refresh tokens and other sign-in sessions; this browser's sign-in stays, so the console here renews silently), and back to the page path. A wrong current password counts toward the lockout, and a locked login's current password isn't checked.
- `login.api.PasswordChangedTexts`, implemented in omnichannel with the existing `PasswordChangedNotices` (same recipient rules, wording, language, support number). `Passwords.setOwn` sends it; used by Change password and after a temporary password, never for an administrator's temporary password or the first administrator. (Password history itself was done in ticket 03.)
- Console: `changePasswordUrl()` opens our page when the issuer is the console's own origin.
- **Kept until ticket 12:** `/internal/password-changed` and its secret, for the Authentik switch.
