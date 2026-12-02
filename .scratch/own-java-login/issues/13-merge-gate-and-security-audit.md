# 13: Merge gate and security audit

Status: done (full e2e run 2026-12-02 after staff client registration: 218 passed; the 6 failures pass alone or were fixed in 1a9a7b0d)

**What to do:** the full backend suite, the full vitest run, the full e2e suite at one worker (one heavy run at a time); a whole-branch review; a written security audit of the login module in `backend/docs/security/` (brute force, code guessing, reset abuse, token replay, key handling, CSRF on the login pages, open redirects, username enumeration). Fix what's found; the user decides on anything not fixed. Merge with `--no-ff`, push. Then the Debian rehearsal (Authentik ticket 10) runs on B1 when the user has the server.

**Blocked by:** 12

- [x] Three suites green, with counts recorded (backend + vitest; full e2e deferred by the user to after staff client registration)
- [x] Review findings fixed or accepted by the user
- [x] Audit written; findings fixed (A6, the Spring Boot upgrade, is the user's decision)
- [x] Merged and pushed

## Comments

**2026-12-02, done.**

- **Audit:** `backend/docs/security/2026-12-02-login-module-audit.md`. Fixed in c7ac8893 and 31ca854e: A1 (an ID token
  worked as an API token), A2 (no server-side 10-hour end; refresh chains endless), A3 (open redirect through a tab),
  A4 (retired keys verified for ever), A5 (bcrypt 72 bytes), A7, A8 and A13 (`login.account` without row-level
  security). Each is proven by a test that fails without its fix; A2's was tried with the check switched off.
  **Open, the user's decision: A6, upgrading Spring Boot 3.3.5.**
- **Whole-branch review:** besides the audit, `claims.ts` had been rewritten with LF throughout (500-line diff for 2
  real lines); restored to CRLF.
- **Full backend suite:** 3374 tests, 3 failed. All three are fixed (31ca854e) and rerun with the login tests: 82 passed.
  - TenantTableRlsCoverage: A13.
  - ActivityLabelsCoverage: the sign-in pages are unrecorded routes.
  - ManualJournalIntegrationTest: a calendar bomb, failing on main too every December and January; the test now
    records the year closed.
- **Full vitest:** 263 files, 2046 passed.
- **e2e:** the 10 sign-in setups + 2 public specs on the new code, 12 passed. The FULL e2e run is deferred by the user
  to after `.scratch/staff-client-registration` (one run covering both).
- **Trap:** TaskStop on a background `spring-boot:run` ends the shell, not its Java children. An orphaned Maven
  `clean test` kept running and still produced the suite's results.
