# 05: Lockout at 10 wrong passwords, and the sign-in record

Status: ready-for-agent

**What to build:** `login.sign_in_event` (sign-in, failure, lockout, reset, password change; username as typed, time, IP). Lockout: **10** failures within 15 minutes since the last successful sign-in lock the login; it ends by itself. A locked login never checks the password; the page reads exactly as a wrong username or password (one sign-in page, one message). A made-up username locks the same way. No staff screen yet.

Spec: "Behaviour" (lockout).

**Blocked by:** 02

- [ ] 10 wrong passwords, then the right one: refused, same message
- [ ] 15 minutes later (controlled clock in tests): the right password works
- [ ] A made-up username behaves identically, with no timing difference worth measuring
- [ ] Every attempt is recorded

## Comments
