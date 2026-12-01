# 12: Remove Authentik; Dependabot alerts on

Status: ready-for-agent

**What to build:** delete the Authentik compose services, blueprints, `deploy/authentik/`, `deploy/server/install-authentik.sh`, `AuthentikClient` and every remaining `Authentik*` class, `AUTHENTIK_*` and webhook-secret settings, and the Authentik sections of `deploy/DEPLOYMENT-GUIDE.md` (rewritten for the login module: first-admin settings, key-encryption setting). Add `.github/dependabot.yml` (Maven + npm, alerts, no automatic PRs) and tell the user the repo-settings switch to turn on.

**Blocked by:** 11

- [ ] `git grep -i authentik` finds only history notes (specs, memory)
- [ ] The dev stack starts with no Authentik and everyone signs in
- [ ] Dependabot file committed; user told the one switch

## Comments
