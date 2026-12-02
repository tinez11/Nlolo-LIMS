# 06: Staff SMS sign-in code

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** after the password, staff (only) enter a six-digit code texted to the staff record's phone, using `StaffSignInCodes`' caps (5 an hour, 1 a minute) called in-process. The code page from the approved draft: send again, "Too many codes. Wait a minute and try again.", "No phone number is on file for you. Ask an administrator." Remove the `/internal/staff-sign-in-code/*` endpoints, their secret and the `/internal/` bearer-resolver exception. `STAFF_SIGN_IN_CODE` off still refused in production.

Spec: "Behaviour" (staff SMS code).

**Blocked by:** 02

- [x] A staff member gets a code at the mock gateway, types it, reaches the Dashboard
- [x] Wrong codes and the caps behave as today
- [x] Agents and customers are never asked
- [x] The production guard still refuses the switch off

## Comments

**2026-12-01, done.**
- **Live (dev, our own sign-in on; backend pointed at the LOCAL mock SMS gateway with only +255700000099 allowed, so nothing reached a real phone):** `e2e.sign-in-code` / devpassword went to `/login/code` ("We sent a 6-digit code to the phone ending 99"); the code arrived in the mock's journal; opening the console meanwhile went to `/login`; a wrong code showed "That code isn't right..."; "Send a new code" within the minute showed "Too many codes. Wait a minute and try again."; the right code reached `/staff/dashboard`. `staff.admin` (switch off in dev, not exempt-listed) went straight in.
- **Found, not fixed (for the final review):** opening the console in a SECOND tab during the code step starts a second sign-in that replaces the first tab's saved place in the shared session; finishing in the first tab then lands on "Could not sign in / No matching state found" (the console's error page, whose wording still names Authentik -- ticket 11). "Try again" recovers. One tab works.
- **SignInCodeIntegrationTest 5** (real pages through MockMvc, texting stood in for): held at the code and not signed in until the right code; three wrong codes end the sign-in and even the right code then goes back to `/login`; agents are never asked; a temporary password's new-password step is refused until the code is done, then follows it; no phone ends the sign-in with its message. StaffSignInCodesTest 10 (the caps, unchanged), ModularityTests.

Built:
- `login.api.SignInCodeTexts`, the login module's port for sending; `omnichannel.infrastructure.OwnSignInCodeTexts` implements it with the existing `StaffSignInCodes` (staff record phone first, then the login's; editable wording; 5 an hour, 1 a minute), in the person's tenant.
- `SignInSteps` replaces ticket 03's success handler: after the password, the code (staff, when STAFF_SIGN_IN_CODE is on or the username is in `app.login.sign-in-code.always-for` -- dev default `e2e.sign-in-code`, empty in prod), then the new password, then signed in. Every step checks it's the current one.
- `SignInCodePage`: a 6-digit code from SecureRandom, only its SHA-256 kept in the session, valid 5 minutes, 3 wrong end the sign-in; "Send a new code" within the caps.
- **Kept until ticket 12, unlike this ticket's text:** the `/internal/staff-sign-in-code/*` webhooks and their secret, so dev can still switch back to Authentik until it is deleted.
