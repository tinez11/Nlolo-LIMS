#!/usr/bin/env bash
# The release's last gate (2026-10-13; the sign-in inside the backend since 2026-12-01, .scratch/own-java-login). Each
# check is a way a release has gone wrong, or could:
#
#   the console is served, the API refuses an anonymous caller, the backend is healthy by its own account, the sign-in
#   reports the issuer the console expects, the sign-in page is up through Caddy, the dev-only token door is shut, the
#   backend's internal paths are shut to the internet, no dev test user exists, the front door's Caddy has its rate
#   limits, and the watcher's timer runs.
set -euo pipefail
cd "$(dirname "$0")"
. ./platform-lib.sh
# The rehearsal signs with Caddy's own CA, which this machine has no reason to trust.
K=""; [ -n "${CADDY_GLOBAL_OPTIONS:-}" ] && K="-k"
# Resolve the name to this host: on the server DNS may still be propagating, and the answer must not depend on it.
R="--resolve $APP_DOMAIN:443:127.0.0.1"

fail() { echo "SMOKE FAILED: $1" >&2; exit 1; }
status() { curl -sS $K $R -o /dev/null -w '%{http_code}' "$@"; }

curl -sS $K $R "https://$APP_DOMAIN/" | grep -q '<div id="root"' \
  || fail "https://$APP_DOMAIN/ does not serve the console"

code=$(status "https://$APP_DOMAIN/api/policies")
[ "$code" = "401" ] || fail "/api without a token answered $code, expected 401 (is the proxy reaching the backend?)"

curl -sf "http://127.0.0.1:$BACKEND_MANAGEMENT_PORT/actuator/health" | grep -q '"status":"UP"' \
  || fail "the backend does not report itself UP"

# The issuer is the console's own address: the console asks this origin for its discovery document, and every token
# carries it. A different one (LOGIN_ISSUER, or Caddy not keeping the Host) means nobody can sign in.
ISSUER="https://$APP_DOMAIN"
curl -sS $K $R "$ISSUER/.well-known/openid-configuration" | grep -q "\"issuer\": *\"$ISSUER\"" \
  || fail "the sign-in does not report issuer $ISSUER -- every sign-in would fail (LOGIN_ISSUER, and the Caddyfile's forwarding)"

code=$(status "https://$APP_DOMAIN/login")
[ "$code" = "200" ] || fail "the sign-in page answered $code, expected 200"

# The dev-only token door (app.login.dev-tokens) hands out tokens for a username alone. ProductionSettingsGuard refuses
# to start with it on; this proves it from outside.
code=$(status -X POST "https://$APP_DOMAIN/login/dev-token")
[ "$code" != "200" ] || fail "https://$APP_DOMAIN/login/dev-token answered 200 -- dev tokens are on"

code=$(status "https://$APP_DOMAIN/api/internal/anything")
[ "$code" = "404" ] || fail "https://$APP_DOMAIN/api/internal/ answered $code from the internet, expected 404"

# No dev test user exists. The dev logins are only ever seeded into a dev database, but a login copied from one, or
# made by hand with a dev name, would hold the dev password everybody knows.
dev=$(psql_ -d lifeplatform -tAc "SELECT string_agg(username, ',' ORDER BY username) FROM login.account
  WHERE lower(username) IN ('staff.underwriter', 'staff.senior', 'staff.assessor', 'staff.manager', 'staff.management',
    'staff.finance', 'staff.finance-approver', 'staff.service', 'staff.admin', 'agent.senior', 'agent.junior',
    'customer.owner', 'customer.other', 'regulator.tira', 'agent.customer', 'e2e.sign-in-code')") \
  || fail "could not ask the database about its logins"
[ -z "$dev" ] || fail "dev test users exist: $dev -- delete them; they hold a password everyone knows"

# The front door's rate limits (2026-11-23): the Caddy in service has the module. Only the module, not the exact build:
# after a rollback the build is the older release's, and this folder's versions.env names the newer one. Tripping a
# limit here would spend real visitors' allowance, so the limits themselves are proven by
# deploy/test/rate-limit-rehearsal.sh.
caddy list-modules 2>/dev/null | grep -qx 'http.handlers.rate_limit' \
  || fail "the installed Caddy has no rate limiting (run ./install-caddy.sh)"

# The watcher (2026-11-23): without it, a broken server stays broken until someone looks.
systemctl is-active --quiet platform-watch.timer || fail "the watcher's timer (platform-watch.timer) is not active"
[ -n "${ALERT_PHONES:-}" ] || fail "ALERT_PHONES is empty in .env: the watcher has nobody to text"

echo "Smoke check passed."
