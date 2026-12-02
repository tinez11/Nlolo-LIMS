#!/usr/bin/env bash
# Creates a staff, agent, customer or regulator login in the platform's own sign-in (2026-10-13, deployment pilot §3;
# Authentik from 2026-11-20; the backend's login module since 2026-12-01, .scratch/own-java-login): tenant_id always,
# home_branch and a phone for staff, party_id for agents and customers, and job roles, which the platform reads once,
# at the login's first sign-in, into Users and roles. Prints a one-time password; the sign-in makes them choose their
# own before anything else.
#
# The workspace is what lets the login open a console at all (staff, agent, customer, regulator). A staff login never
# holds another workspace (decision U10), so `--roles ALL` means every JOB role.
#
# WHY A SCRIPT. Getting these values wrong by hand is where mistakes live: a token missing tenant_id is refused by
# TenantContextFilter with a 403 that says nothing about the cause, and a staff member with no home_branch cannot post
# a journal.
#
# Most logins are NOT made here. Staff are added from Users and roles, agents from their page, and customers by a
# portal invite: those write party_id from the record on screen, so nobody transcribes an id. The first administrator
# is made by the backend itself (FIRST_ADMIN_PASSWORD, FIRST_ADMIN_PHONE). This script is for regulators, who have no
# screen, and for a login needed while nobody can sign in.
#
# Run on the server, in the platform directory (either form):
#   ./add-user.sh staff asha.juma --roles ADMIN --home-branch DSM --phone +255712345678 --first-name Asha --last-name Juma
#   ./add-user.sh asha.juma --workspace staff --roles ADMIN --home-branch DSM --phone +255712345678
#   ./add-user.sh agent john.mwita --party-id 7ddd05c3-... --first-name John --last-name Mwita
#   ./add-user.sh regulator tira.inspector --first-name Salum --last-name Tira
#
# STAFF NEED --phone (2026-11-14): every staff sign-in asks for a code texted to their phone. A login made here has no
# staff record until its first sign-in, so the phone goes on the login itself.
set -euo pipefail
cd "$(dirname "$0")"
. ./platform-lib.sh

# Every built-in job role, for --roles ALL. The script runs before the backend's first request seeds a new tenant's
# roles, so it carries its own list; AddUserScriptRolesTest keeps it equal to the backend's BuiltInRoles.
ALL_JOB_ROLES="ADMIN,MANAGEMENT,SENIOR_UNDERWRITER,UNDERWRITER,CLAIMS_MANAGER,CLAIMS_ASSESSOR,FINANCE_APPROVER,FINANCE_OFFICER,ACTUARY,CUSTOMER_SERVICE_REP"

USAGE="Usage: ./add-user.sh [<staff|agent|customer|regulator>] <username> [--workspace <...>] [options]"
POSITIONAL=(); WORKSPACE=""
ROLES=""; HOME_BRANCH=""; PARTY_ID=""; FIRST=""; LAST=""; PHONE=""
while [ $# -gt 0 ]; do
  case "$1" in
    --workspace)   WORKSPACE="$2"; shift 2 ;;
    --roles)       ROLES="$2"; shift 2 ;;
    --phone)       PHONE="$2"; shift 2 ;;
    --home-branch) HOME_BRANCH="$2"; shift 2 ;;
    --party-id)    PARTY_ID="$2"; shift 2 ;;
    --first-name)  FIRST="$2"; shift 2 ;;
    --last-name)   LAST="$2"; shift 2 ;;
    --*) echo "Unknown option $1" >&2; exit 1 ;;
    *) POSITIONAL+=("$1"); shift ;;
  esac
done
case "${#POSITIONAL[@]}" in
  1) USERNAME="${POSITIONAL[0]}" ;;
  2) [ -z "$WORKSPACE" ] || [ "$WORKSPACE" = "${POSITIONAL[0]}" ] \
       || { echo "Two workspaces given: ${POSITIONAL[0]} and --workspace $WORKSPACE" >&2; exit 1; }
     WORKSPACE="${POSITIONAL[0]}"; USERNAME="${POSITIONAL[1]}" ;;
  *) echo "$USAGE" >&2; exit 1 ;;
esac

case "$WORKSPACE" in
  staff|agent|customer|regulator) ;;
  "") echo "Name the workspace: staff, agent, customer or regulator. $USAGE" >&2; exit 1 ;;
  *) echo "workspace must be staff, agent, customer or regulator, not $WORKSPACE" >&2; exit 1 ;;
esac
if [ "$WORKSPACE" = staff ] && [ -z "$HOME_BRANCH" ]; then
  echo "staff need --home-branch (it goes in the token; without it they cannot post a journal)" >&2; exit 1
fi
if [ "$WORKSPACE" = staff ] && [ -z "$PHONE" ]; then
  echo "staff need --phone (their sign-in code is texted to it; without one they cannot sign in)" >&2; exit 1
fi
if [ -n "$PHONE" ] && ! printf '%s' "$PHONE" | grep -Eq '^\+?[0-9 ]{9,16}$'; then
  echo "--phone takes digits, spaces and a leading +, e.g. +255712345678" >&2; exit 1
fi
if { [ "$WORKSPACE" = agent ] || [ "$WORKSPACE" = customer ]; } && [ -z "$PARTY_ID" ]; then
  echo "${WORKSPACE}s need --party-id -- their party id, copied from their record in the console" >&2; exit 1
fi
if [ -n "$PARTY_ID" ] && ! printf '%s' "$PARTY_ID" | grep -Eqi '^[0-9a-f]{8}-([0-9a-f]{4}-){3}[0-9a-f]{12}$'; then
  echo "--party-id is the record's id, like 7ddd05c3-1a2b-4c5d-8e9f-0123456789ab" >&2; exit 1
fi
if [ "$WORKSPACE" != staff ] && [ -n "$ROLES" ]; then
  echo "only staff hold job roles; leave out --roles for a $WORKSPACE login" >&2; exit 1
fi
[ "$ROLES" = "ALL" ] && ROLES="$ALL_JOB_ROLES"

# A phone number as a username is stored one way, +255XXXXXXXXX, as the backend stores it (login.api.PhoneUsernames):
# the sign-in looks a typed number up in that form, so a login saved as 0712... could never sign in. Anything else is a
# username as it stands.
canonical_username() {
  local u="${1//[[:space:]().-]/}" n
  case "$u" in
    +255*) n="${u#+255}" ;; 00255*) n="${u#00255}" ;; 255*) n="${u#255}" ;; 0*) n="${u#0}" ;; *) n="$u" ;;
  esac
  if [[ "$n" =~ ^[1-9][0-9]{8}$ ]]; then echo "+255$n"; else echo "$1"; fi
}
USERNAME="$(canonical_username "$USERNAME")"
[ -n "${PLATFORM_TENANT_ID:-}" ] || { echo "PLATFORM_TENANT_ID is empty in .env" >&2; exit 1; }

# Ends in Aa1 so it satisfies the password rules whatever the random part came out as. bcrypt by Caddy, which every
# server has; the {bcrypt} prefix is how the backend's password encoder knows the scheme.
PASSWORD="$(LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 14)Aa1"
HASH="{bcrypt}$(caddy hash-password --algorithm bcrypt --plaintext "$PASSWORD")"
NAME="$(echo "$FIRST $LAST" | xargs)"

# The values travel as psql variables (:'name' quotes them), never inside the SQL text, so no name or phone can change
# the statement. must_change_password: the sign-in makes them choose their own password before anything else.
INSERTED=$(psql_ -d lifeplatform -tA \
  -v username="$USERNAME" -v workspace="$WORKSPACE" -v tenant="$PLATFORM_TENANT_ID" -v hash="$HASH" \
  -v roles="$ROLES" -v home_branch="$HOME_BRANCH" -v party_id="$PARTY_ID" -v phone="$PHONE" \
  -v display_name="${NAME:-$USERNAME}" <<'SQL'
INSERT INTO login.account (username, password_hash, active, must_change_password, workspaces, tenant_id, party_id,
                           home_branch, job_roles, display_name, phone)
VALUES (:'username', :'hash', true, true, ARRAY[:'workspace'], :'tenant'::uuid, NULLIF(:'party_id', '')::uuid,
        NULLIF(:'home_branch', ''), COALESCE(string_to_array(NULLIF(:'roles', ''), ','), '{}'), :'display_name',
        NULLIF(:'phone', ''))
ON CONFLICT ((lower(username))) DO NOTHING
RETURNING 1;
SQL
) || { echo "The database refused the login (is Postgres running? ./status.sh)" >&2; exit 1; }

[ "$(printf '%s' "$INSERTED" | head -1)" = "1" ] || { echo "A login named $USERNAME already exists" >&2; exit 1; }
echo "Created $WORKSPACE login $USERNAME with job roles [${ROLES:-none}]."
echo "One-time password (shown once): $PASSWORD"
echo "They must change it at first sign-in."
