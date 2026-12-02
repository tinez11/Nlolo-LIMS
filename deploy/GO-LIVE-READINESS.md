# Go-live readiness

Where the platform stands for its first real insurer, as of 2026-12-02 (`main` at the commit that adds this file). It
is written for whoever decides on go-live and whoever runs the server. The steps themselves are in
`DEPLOYMENT-GUIDE.md`; this says what is proven, what must happen before real clients, and what is knowingly left.

The target, as agreed on 2026-11-16: a real insurer running its book here, **with mobile money still simulated**.
Real money comes later.

## Verdict

**Ready to deploy for a pilot with real clients, once the server rehearsal (step 1 below) passes.** The code and its
tests are in order. What has never been done is putting it on a real server and proving the release, sign-in,
backup, restore and rollback there. That is the one thing between today and go-live.

## What is proven

| Area | Evidence |
|---|---|
| Backend | Full suite on 2026-12-02: 3,374 tests. The 3 failures were fixed and re-run (row-level security on logins, the sign-in pages' activity labels, a December-only test fault). |
| Console | Full unit suite on 2026-12-02, after the last fixes: 2,059 tests in 265 files, all passing. |
| End to end | Full browser run on 2026-12-02, one worker, 2.1 hours: 218 passed, 6 failed, 5 skipped. Every failure was re-run on its own and now passes. Three were time limits on the long run. The two dashboard tests found real bugs, fixed in 1a9a7b0d: the dashboard lit the wrong range button in December, and its finance view took 8 seconds, now 1.5. The annuity test fails only because a dev test user was given "approve own payouts" by hand; it passes without that grant. |
| Sign-in | The platform's own sign-in replaced Authentik on 2026-12-02. Tested live with real SMS by the user: staff, agents and customers all get a texted code; customers sign in with their phone number as they write it (0712…). |
| Security | Written audit `backend/docs/security/2026-12-02-login-module-audit.md`. 8 findings fixed, and 1 more low one in the evening addendum. One open: the framework upgrade (below). The console's packages: `npm audit` finds nothing since react-router 7.18.7. |
| Front door | Caddy rate limits rehearsed against the real configuration (`deploy/test/rate-limit-rehearsal.sh`). |
| Watching | The server texts on-call phones when a service stops, the site fails, the disk fills, a backup is missing or a certificate is near expiry (`watch-test.sh` passes). |
| Backups | Nightly and before every release, encrypted off the server. Logins are in the same database now, so one backup restores everything together. |

## Before real clients (must do)

1. **Rehearse on the real server, end to end.** Follow `DEPLOYMENT-GUIDE.md` Parts 2-3 on the Debian 13 server. Prove
   each of these and tick it:
   - `smoke.sh` passes at the end of the release;
   - the first administrator signs in with `FIRST_ADMIN_PASSWORD` and the texted code;
   - a staff member, an agent and a customer each sign in with their code, under the security policy (F12 shows
     nothing blocked);
   - "Forgot your password?" works for an agent;
   - a backup restores into scratch (`restore.sh backups/STAMP --scratch`), and the off-server copy can be fetched
     back;
   - a rollback to the previous release works;
   - the watcher's test text arrives.

   None of this has been done on a server yet. It is the gate.
2. **Settings:**
   - Keep a copy of `LOGIN_KEY_ENCRYPTION_KEY`, `BACKUP_CRYPT_PASSWORD` and `POSTGRES_PASSWORD` off the server.
   - After the first sign-in, remove `FIRST_ADMIN_PASSWORD` and `FIRST_ADMIN_PHONE` from `.env`.
3. **The SMS allowlist:**
   - While testing on the server, list your team's numbers in `SMS_GATEWAY_ALLOWED_RECIPIENTS`.
   - Empty it when real clients start (the guide, section 4). Every sign-in needs a text now, so a real client whose number is not
     allowed cannot sign in.
4. **Replace the placeholders the system ships with:**
   - **The Lipa Namba:** the offer messages say `000000`; put the insurer's real one in Communications › Message
     templates.
   - **Organisation settings:** the letterhead, branches and signatories; the signature image is still the mock-up
     until the real one is supplied.
5. **Create a second administrator** straight after the first sign-in (the guide, section 3).
6. **Have a native speaker read the Swahili** of the sign-in pages and texts (`backend/src/main/resources/login/messages_sw.properties`).

## Soon after (should do)

- **Upgrade the framework (audit A6).** Spring Boot 3.3.5 is past its free support. Spring Security 6.3.4 and Tomcat
  10.1.31 have published advisories. The one that touched us (bcrypt over 72 bytes) is closed in our own code. Move
  to the current Spring Boot 3.5 patch as a piece of work of its own, with the full backend and e2e suites.
- **Turn on Dependabot alerts** in the GitHub repository settings (Settings › Code security › Dependabot alerts).
  The configuration file is in place; the switch is in the repository.
- **Keep the console's packages patched.** react-router was moved from 7.18.2 to 7.18.7 on 2026-12-02 (22d17035):
  `npm audit` now finds nothing. Run `npm audit --omit=dev` in `frontend/` before each release.

## Known and accepted for the pilot

- **Mobile money is simulated.** Record premiums as cash, bank or field receipts, and pay out by bank or cash. A
  mobile-money payout would read as paid though nobody was paid. The guide says so.
- **One backend, one server, no staging.** The scheduled jobs run in one place, so a second copy would run them
  twice.
- **Every sign-in depends on SMS** (staff, agents and customers). While the gateway is down nobody signs in, and the
  watcher texts through the same gateway.
- **Staff can register a client and name any agent at issue.** That is what commission follows. Issuing still needs
  an underwriting case decided by someone else, the choice is recorded, and commission payouts need two people.
- **Sign-in history has no screen yet**; it is read on the server (`deploy/README.md`, "The sign-in").
- **Branch access is views, not walls:** a manager sees their branch's figures, but data is not hidden by branch.
- **The public quote link (`/quote`) is off** until the insurer wants it, and its consent wording is a draft for
  their compliance team.

## Not in this release

A real mobile-money integration, and load testing.
