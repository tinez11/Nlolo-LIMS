# Shared by the seed scripts (seed-dev-data.sh, seed-money-cases.sh, books-match.sh and the demo scripts): sourced,
# never run. Each script sets API before calling these. Moved out of seed-dev-data.sh (money movement step 7); from
# Keycloak to Authentik in ticket 09 of .scratch/authentik-cutover; to our own sign-in in ticket 11 of
# .scratch/own-java-login (2026-12-01).

# Our own sign-in lives in the backend: the dev-only token endpoint (DevTokens, local profile) answers there.
LOGIN="${LOGIN_URL:-http://localhost:8080}"
# The dev database, for the dev logins and their party ids (backend/infra/docker-compose.yml).
DEV_DB_CONTAINER="${DEV_DB_CONTAINER:-infra-postgres-1}"

dev_psql() {   # dev_psql <args...>  -- psql in the dev database, as postgres
  MSYS_NO_PATHCONV=1 docker exec -i "$DEV_DB_CONTAINER" psql -v ON_ERROR_STOP=1 -q -U postgres -d lifeplatform "$@"
}

ensure_dev_logins() {   # the dev test users' logins (scripts/dev-logins.sql), once per run; existing ones untouched
  [ -n "${DEV_LOGINS_ENSURED:-}" ] && return 0
  dev_psql < "$(dirname "${BASH_SOURCE[0]}")/dev-logins.sql" \
    || { echo "Could not create the dev logins: is the dev stack up ($DEV_DB_CONTAINER)?" >&2; return 1; }
  DEV_LOGINS_ENSURED=1
}

uuid() {
  # macOS/Linux both have python3 or /proc/sys/kernel/random/uuid; Git-Bash on Windows has
  # neither reliably, so fall back to a portable pure-bash UUIDv4 if both are unavailable.
  if [ -r /proc/sys/kernel/random/uuid ]; then
    cat /proc/sys/kernel/random/uuid
  elif command -v uuidgen >/dev/null 2>&1; then
    uuidgen | tr 'A-Z' 'a-z'
  else
    od -An -N16 -tx1 /dev/urandom | tr -d ' \n' | sed -E 's/(.{8})(.{4})(.{4})(.{4})(.{12})/\1-\2-\3-\4-\5/'
  fi
}

token_for() {   # token_for <username>  -- a real access token for a dev test user
  # Our own sign-in's dev-only token endpoint (DevTokens): the user's password (devpassword), through the same check as
  # the sign-in page, and a token with the same claims as the console's. Fails loudly: an empty token would turn every
  # later call into a 401 that looks like the API's fault.
  ensure_dev_logins || return 1
  local body
  body=$(curl -sf -X POST "$LOGIN/login/dev-token" -d username="$1" -d password="${DEV_PASSWORD:-devpassword}") \
    || { echo "No dev token for $1. Is the backend running with the local profile (app.login.dev-tokens), and does" \
              "$1 have a login (scripts/dev-logins.sql)?" >&2; return 1; }
  sed 's/.*"access_token": *"\([^"]*\)".*/\1/' <<<"$body"
}

grant_permission() {   # grant_permission <admin-token> <username> <permission>  -- adds one single permission, keeping the rest
  # Through the Users screen's own call (PUT /access/users/{id}/access), which replaces the whole set: so the user's
  # roles and other single permissions are read first and sent back with the new one. The staff row exists once the
  # person has made any request (the first one imports it). Fails loudly if the change waits for a second administrator.
  node -e '
    const [api, token, username, permission] = process.argv.slice(1);
    const call = async (method, path, body) => {
      const r = await fetch(api + path, { method, headers: { authorization: "Bearer " + token,
        "content-type": "application/json", "idempotency-key": crypto.randomUUID() },
        body: body && JSON.stringify(body) });
      if (!r.ok) { console.error(method + " " + path + " -> " + r.status + " " + (await r.text())); process.exit(1); }
      return r.status === 204 ? null : r.json();
    };
    (async () => {
      const users = await call("GET", "/access/users");
      const list = Array.isArray(users) ? users : (users.content ?? users.items ?? []);
      const user = list.find((u) => u.username === username);
      if (!user) { console.error("No staff user " + username + " yet: it is imported at its first request"); process.exit(1); }
      if (user.extraPermissions.includes(permission)) { console.log(username + " already holds " + permission); return; }
      const outcome = await call("PUT", "/access/users/" + user.userId + "/access", {
        roleCodes: user.roles.map((r) => r.code), permissions: [...user.extraPermissions, permission] });
      if (!outcome.applied) { console.error(permission + " for " + username + " waits for a second administrator"); process.exit(1); }
      console.log("granted " + permission + " to " + username);
    })();
  ' "$API" "$1" "$2" "$3"
}

demo_term_version() {   # demo_term_version <effectiveDate>  -- Demo Term Life's priced version, as a JSON request body
  # Base rates per 1,000 of sum assured a year (2026-11-23): demo figures, not an actuary's. Every age 18-75, both sexes
  # and every smoker status (UNKNOWN priced as a smoker), so any seeded applicant can be quoted. Age and smoker status
  # are keys of the base rates, so the rating table keeps only the sum-assured band. A rate-priced version must state
  # its entry ages (422 otherwise): the same 18-75 the rates span.
  local effective="$1" rates="" band sex smoker rate
  for band in "18 39 2.50" "40 59 5.00" "60 75 12.00"; do
    set -- $band
    for sex in FEMALE MALE; do
      for smoker in NON_SMOKER SMOKER UNKNOWN; do
        rate=$3
        [ "$smoker" = NON_SMOKER ] || rate=$(awk "BEGIN { printf \"%.2f\", $3 * 1.6 }")
        rates+="${rates:+,}{\"ageFrom\":$1,\"ageTo\":$2,\"sex\":\"$sex\",\"smokerStatus\":\"$smoker\",\"ratePerMille\":$rate}"
      done
    done
  done
  cat <<JSON
{"ifrsMeasurementModel":"PAA","effectiveDate":"$effective",
 "payoutTerms":{"freeLookDays":15},
 "eligibility":{"minEntryAge":18,"maxEntryAge":75},
 "tiraFiling":{"reference":"TIRA/DEMO/0001","approvalDate":"2020-01-01"},
 "ratingTable":[{"factorType":"SUM_ASSURED_BAND","band":"LOW","multiplier":1.0}],
 "baseRates":[$rates],
 "benefitSchedule":[{"benefitType":"DEATH","calculationMethod":"SUM_ASSURED"}]}
JSON
}

api() {         # api <token> <method> <path> [json-body]
  local token="$1" method="$2" path="$3" body="${4:-}"
  if [ -n "$body" ]; then
    curl -sf -X "$method" "$API$path" -H "Authorization: Bearer $token" \
      -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuid)" -d "$body"
  else
    curl -sf -X "$method" "$API$path" -H "Authorization: Bearer $token"
  fi
}

jsonval() {     # jsonval <json> <field>  -- crude, dependency-free single-level string/uuid extractor.
  # Deliberately the FIRST match, not sed's greedy-.*-picks-the-last-one behaviour: /policies/
  # {policyNumber}/invoices returns an array (a MONTHLY schedule can generate several invoices
  # upfront) and the brief calls for the first one specifically.
  grep -o "\"$2\" *: *\"[^\"]*\"" <<<"$1" | head -1 | sed -E 's/.*: *"([^"]*)"/\1/'
}

set_party_id() {   # set_party_id <username> <partyId>  -- the login's party_id, which its tokens then carry
  # The login's row in our own sign-in; its next token carries the party.
  ensure_dev_logins || return 1
  local updated
  updated=$(dev_psql -tA -c "UPDATE login.account SET party_id = '$2', updated_at = now() WHERE lower(username) = lower('$1') RETURNING 1") \
    || return 1
  [ "$updated" = "1" ] || { echo "No login named $1 (scripts/dev-logins.sql)" >&2; return 1; }
  echo "wrote party_id=$2 onto $1"
}
