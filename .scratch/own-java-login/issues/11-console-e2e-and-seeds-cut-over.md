# 11: Console, e2e and seed scripts cut over

Status: ready-for-agent

**What to build:** the console points only at our issuer; `changePassword.ts`, `signOut.ts`, comments and settings lose Authentik. `frontend/e2e/signIn.ts` fills our pages; API tokens for e2e and seeds come from a dev-only path (never in production). `seed-lib.sh` creates logins through the backend; dev users keep their usernames, passwords and `party_id`s.

**Blocked by:** 10

- [ ] A full dev re-seed from an empty database signs every dev user in
- [ ] The affected e2e specs pass at one worker
- [ ] No console file mentions Authentik

## Comments
