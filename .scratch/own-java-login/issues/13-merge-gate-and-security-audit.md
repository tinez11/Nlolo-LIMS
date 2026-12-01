# 13: Merge gate and security audit

Status: ready-for-agent

**What to do:** the full backend suite, the full vitest run, the full e2e suite at one worker (one heavy run at a time); a whole-branch review; a written security audit of the login module in `backend/docs/security/` (brute force, code guessing, reset abuse, token replay, key handling, CSRF on the login pages, open redirects, username enumeration). Fix what's found; the user decides on anything not fixed. Merge with `--no-ff`, push. Then the Debian rehearsal (Authentik ticket 10) runs on B1 when the user has the server.

**Blocked by:** 12

- [ ] Three suites green, with counts recorded
- [ ] Review findings fixed or accepted by the user
- [ ] Audit written; findings fixed or accepted by the user
- [ ] Merged and pushed

## Comments
