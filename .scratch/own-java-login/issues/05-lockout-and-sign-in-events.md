# 05: Lockout at 10 wrong passwords, and the sign-in record

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** `login.sign_in_event` (sign-in, failure, lockout, reset, password change; username as typed, time, IP). Lockout: **10** failures within 15 minutes since the last successful sign-in lock the login; it ends by itself. A locked login never checks the password; the page reads exactly as a wrong username or password (one sign-in page, one message). A made-up username locks the same way. No staff screen yet.

Spec: "Behaviour" (lockout).

**Blocked by:** 02

- [x] 10 wrong passwords, then the right one: refused, same message
- [x] 15 minutes later (controlled clock in tests): the right password works
- [x] A made-up username behaves identically, with no timing difference worth measuring
- [x] Every attempt is recorded

## Comments

**2026-12-01, done.**
- **Live (dev, our own sign-in on), throwaway login `staff.lockcheck`:** 10 wrong passwords through the real page, then the right one: `/login?error` with the one message ("The username or password isn't right. Check both and try again. After many wrong tries, signing in pauses for 15 minutes."). A wrong attempt took ~1.5 s and the locked one 1.6 s, page load included. Recorded: FAILED 10, REFUSED_LOCKED 1, with the visitor's address.
- **LockoutIntegrationTest 10** (real Postgres, a test-moved clock): 10 wrong lock and the right one is then refused identically; 9 don't lock; the lock ends 15 minutes after the failures, and refusals while locked don't stretch it; a sign-in starts the count again; a made-up username locks exactly like a real one; case doesn't matter; a closed login and an unknown username get the same refusal; every attempt is recorded with its kind; the locking provider is the ONLY AuthenticationProvider bean and no UserDetailsService bean exists. LoginAdministrationIntegrationTest 9 still passes.

Built:
- `login.sign_in_event` (V3): SIGNED_IN, FAILED, REFUSED_LOCKED, TEMPORARY_PASSWORD, PASSWORD_CHANGED, PASSWORD_RESET (ends a lock, for ticket 08), CLOSED, OPENED; username as typed, account when it matched, address.
- `LockingAuthenticationProvider` in front of Spring's password check: a locked username is never password-checked but still hashes, and status (closed) is judged after the password, not before, so no refusal is faster than another. The old UserDetailsService bean is gone: a second password check would be Spring's fallback after a lock refused.
- Password and close/open events recorded from `Passwords` and `LoginAdministrationService`.
- Dev: `login/V3` applied by psql; the throwaway `staff.lockcheck` login is left in dev, locked out until its failures age.
