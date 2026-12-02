#!/usr/bin/env bash
# Runs ON the server (2026-10-13, deployment pilot §8; native under systemd since 2026-11-20, ticket 10 of
# .scratch/authentik-cutover; the sign-in inside the backend since 2026-12-01, .scratch/own-java-login).
# deploy/release.sh copies the files here and calls this.
#
# Stops at the first failure, and the order is the point: nothing restarts the backend until the database has
# migrated, so a failed release leaves the previous version serving.
#
# Usage: ./remote-release.sh <version>             release
#        ./remote-release.sh --rollback <version>  put an earlier release back in service (no migrations)
set -euo pipefail
cd "$(dirname "$0")"
. ./platform-lib.sh

# The watcher stays quiet while a release restarts things (watch-rules.sh). Removed when the release or rollback
# succeeds; a crashed one's pause lapses after two hours.
mkdir -p "$PLATFORM_HOME/watch"
date +%s > "$PLATFORM_HOME/watch/paused"

# --- settings: each service gets only its own, in a file only root and that service can read ---------------------
write_env() {   # write_env <file> <owner group>   (content on stdin)
  sudo install -m 0640 -o root -g "$2" /dev/stdin "$ETC/$1"
}

render_settings() {
  # The sign-in lives in the backend (2026-12-01): its issuer is the console's own address, and the first
  # administrator is made by the backend itself on its first start with no staff login (FIRST_ADMIN_*; read never
  # again once one exists).
  write_env backend.env platform <<ENV
SPRING_PROFILES_ACTIVE=prod
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/lifeplatform
SPRING_DATASOURCE_USERNAME=app_role
SPRING_DATASOURCE_PASSWORD=$APP_DB_PASSWORD
MINIO_ENDPOINT=http://127.0.0.1:$SEAWEED_S3_PORT
MINIO_ACCESS_KEY=$OBJECT_STORE_ACCESS_KEY
MINIO_SECRET_KEY=$OBJECT_STORE_SECRET_KEY
LOGIN_ISSUER=https://$APP_DOMAIN
LOGIN_REDIRECT_URIS=https://$APP_DOMAIN/
LOGIN_KEY_ENCRYPTION_KEY=$LOGIN_KEY_ENCRYPTION_KEY
FIRST_ADMIN_PASSWORD=${FIRST_ADMIN_PASSWORD:-}
FIRST_ADMIN_PHONE=${FIRST_ADMIN_PHONE:-}
FIRST_ADMIN_HOME_BRANCH=${FIRST_ADMIN_HOME_BRANCH:-DSM}
PLATFORM_TENANT_ID=$PLATFORM_TENANT_ID
PUBLIC_QUOTE_ENABLED=${PUBLIC_QUOTE_ENABLED:-false}
PUBLIC_QUOTE_TENANT_ID=$PLATFORM_TENANT_ID
TURNSTILE_SECRET=$TURNSTILE_SECRET
PUBLIC_VISIT_SECRET=$PUBLIC_VISIT_SECRET
STAFF_CONSOLE_URL=https://$APP_DOMAIN/staff
AGENT_CONSOLE_URL=https://$APP_DOMAIN/agents
PORTAL_URL=https://$APP_DOMAIN/customers
MOBILE_MONEY_GATEWAY_BASE_URL=http://127.0.0.1:$MOCK_MONEY_PORT
MOBILE_MONEY_CALLBACK_HMAC_SECRET=$MOBILE_MONEY_CALLBACK_HMAC_SECRET
SUPPORT_PHONE=$SUPPORT_PHONE
STAFF_SIGN_IN_CODE=$STAFF_SIGN_IN_CODE
SMS_GATEWAY_BASE_URL=$SMS_GATEWAY_BASE_URL
SMS_GATEWAY_AUTHORIZATION=$SMS_GATEWAY_AUTHORIZATION
SMS_GATEWAY_SENDER_NAME=$SMS_GATEWAY_SENDER_NAME
SMS_GATEWAY_LIVE=$SMS_GATEWAY_LIVE
SMS_GATEWAY_ALLOWED_RECIPIENTS=$SMS_GATEWAY_ALLOWED_RECIPIENTS
MAIL_ENABLED=$MAIL_ENABLED
MAIL_HOST=$MAIL_HOST
MAIL_PORT=$MAIL_PORT
MAIL_USERNAME=$MAIL_USERNAME
MAIL_PASSWORD=$MAIL_PASSWORD
NOTIFICATION_FROM_ADDRESS=$MAIL_FROM
APP_DOMAIN=$APP_DOMAIN
ENV

  write_env caddy.env caddy <<ENV
APP_DOMAIN=$APP_DOMAIN
ACME_EMAIL=$ACME_EMAIL
CADDY_GLOBAL_OPTIONS=$CADDY_GLOBAL_OPTIONS
RATE_LIMIT_EXEMPT=${RATE_LIMIT_EXEMPT:-192.0.2.255/32}
ENV

  sudo install -m 0640 -o root -g seaweedfs /dev/stdin "$ETC/seaweedfs-s3.json" <<JSON
{
  "identities": [
    {
      "name": "platform",
      "credentials": [
        { "accessKey": "$OBJECT_STORE_ACCESS_KEY", "secretKey": "$OBJECT_STORE_SECRET_KEY" }
      ],
      "actions": ["Read", "Write", "List", "Tagging", "Admin"]
    }
  ]
}
JSON

  # Authentik's era sent the backend's key fetch to Caddy on this machine through /etc/hosts. The sign-in is in the
  # backend now and checks tokens with its own keys, so the line goes.
  sudo sed -i "/# platform: the two site addresses/d" /etc/hosts
}

install_units() {
  local src="$1"
  sudo install -m 0644 "$src"/systemd/*.service /etc/systemd/system/
  # A release from before the watcher (2026-11-23) has no timer; a rollback to it must not stop on that.
  for timer in "$src"/systemd/*.timer; do
    if [ -e "$timer" ]; then sudo install -m 0644 "$timer" /etc/systemd/system/; fi
  done
  sudo install -d /etc/systemd/system/caddy.service.d
  sudo install -m 0644 "$src/systemd/caddy-platform.conf" /etc/systemd/system/caddy.service.d/platform.conf
  sudo install -m 0644 "$src/systemd/postgresql-platform.conf" "/etc/postgresql/$POSTGRES_MAJOR/main/conf.d/platform.conf"
  sudo install -m 0644 "$src/Caddyfile" /etc/caddy/Caddyfile
  sudo systemctl daemon-reload
}

# --- Caddy: the pinned build with rate limiting, and a Caddyfile it can load -----------------------------------------
# Validated BEFORE install_units copies it into place, with the settings Caddy itself will read (systemd-run reads
# caddy.env the way the unit does), so a Caddyfile this Caddy cannot load stops the release while the previous one
# keeps serving. The pins reach install-caddy.sh through the environment: platform-lib.sh exports versions.env, and a
# rollback has sourced that release's own.
caddy_ready() {   # caddy_ready <caddyfile>
  ./install-caddy.sh
  if ! out=$(sudo systemd-run --quiet --wait --pipe --collect -p EnvironmentFile="$ETC/caddy.env" \
               /usr/bin/caddy validate --config "$1" --adapter caddyfile 2>&1); then
    printf '%s\n' "$out" | tail -20 >&2
    echo "Caddy cannot load $1 -- the release stops here" >&2
    exit 1
  fi
}

# --- the database, from nothing on the first release ---------------------------------------------------------------
database_up() {
  sudo systemctl enable --now "$PG_SERVICE"
  # The settings above need a restart the first time (shared_preload_libraries); after that it changes nothing.
  if [ "$(psql_ -tAc "SHOW max_connections")" != "200" ]; then sudo systemctl restart "$PG_SERVICE"; fi
  wait_for "Postgres" sudo -u postgres pg_isready -q
  if [ "$(psql_ -tAc "SELECT 1 FROM pg_roles WHERE rolname = 'app_role'")" != "1" ]; then
    echo "== database: first time"
    # The same bootstrap the dev stack's Postgres image runs (backend/infra/postgres/init): the application's
    # non-superuser role, the database, pg_partman and pg_cron.
    psql_ -q -c "ALTER ROLE postgres PASSWORD '$POSTGRES_PASSWORD'"
    psql_ -q -c "CREATE DATABASE lifeplatform"
    psql_ -q -v app_role_password="$APP_DB_PASSWORD" -f "$RELEASE_DIR/postgres-init/01-create-app-role.sql.template"
  fi
}

# The four buckets the platform writes to. weed shell is idempotent enough: an existing bucket reports so.
create_buckets() {
  for bucket in policy-documents kyc-evidence underwriting-evidence claim-evidence; do
    echo "s3.bucket.create -name $bucket" | weed shell -master="127.0.0.1:$SEAWEED_MASTER_PORT" 2>&1 \
      | grep -iE "error|exist" | grep -vi "already" || true
  done
}

backend_up() {
  sudo systemctl enable platform-backend
  sudo systemctl restart platform-backend
  wait_for "the backend" backend_ready || { unit_log platform-backend; exit 1; }
}

# --- rollback --------------------------------------------------------------------------------------------------------
if [ "${1:-}" = "--rollback" ]; then
  VERSION="${2:?Usage: ./remote-release.sh --rollback <version>}"
  RELEASE_DIR="$PLATFORM_OPT/releases/$VERSION"
  [ -d "$RELEASE_DIR" ] || { echo "$VERSION is not on this server (ls $PLATFORM_OPT/releases)" >&2; exit 1; }
  # That release's own pins.
  set -a; . "$RELEASE_DIR/versions.env"; set +a
  sudo ln -sfn "$RELEASE_DIR" "$PLATFORM_OPT/current"
  # The settings are rendered again, so a rollback to the version already running is also how an edit to .env reaches
  # the services (DEPLOYMENT-GUIDE.md, Part 5).
  render_settings
  caddy_ready "$RELEASE_DIR/server/Caddyfile"
  install_units "$RELEASE_DIR/server"
  sudo systemctl restart platform-mock-mobile-money caddy
  backend_up
  sudo systemctl enable --now platform-watch.timer
  ./smoke.sh
  echo "$VERSION" > RELEASED
  rm -f "$PLATFORM_HOME/watch/paused"
  echo "Rolled back to $VERSION."
  echo "Migrations were NOT undone -- if this version cannot read the schema, restore the pre-release backup."
  exit 0
fi

# --- release ---------------------------------------------------------------------------------------------------------
VERSION="${1:?Usage: ./remote-release.sh <version>}"
INCOMING="$PLATFORM_HOME/incoming/$VERSION"
RELEASE_DIR="$PLATFORM_OPT/releases/$VERSION"
[ -d "$INCOMING" ] || { echo "$INCOMING is missing -- run deploy/release.sh, which puts it there" >&2; exit 1; }
[ -n "${ALERT_PHONES:-}" ] || { echo "Set ALERT_PHONES in .env: the watcher texts those numbers when something breaks" >&2; exit 1; }
[ -n "${LOGIN_KEY_ENCRYPTION_KEY:-}" ] \
  || { echo "Set LOGIN_KEY_ENCRYPTION_KEY in .env: it encrypts the sign-in's token keys (keep it with the backups)" >&2; exit 1; }

FIRST_RELEASE=0
if systemctl is-active --quiet "$PG_SERVICE" && [ "$(psql_ -tAc "SELECT 1 FROM pg_database WHERE datname = 'lifeplatform'")" = "1" ]; then
  echo "== backup before $VERSION"
  ./backup.sh "pre-$VERSION"
else
  FIRST_RELEASE=1
  # The backend makes platform.admin on its first start from these two, and refuses to start without them.
  [ -n "${FIRST_ADMIN_PASSWORD:-}" ] && [ -n "${FIRST_ADMIN_PHONE:-}" ] \
    || { echo "Set FIRST_ADMIN_PASSWORD and FIRST_ADMIN_PHONE in .env: the first administrator, and the phone their sign-in code goes to" >&2; exit 1; }
fi

echo "== installing $VERSION"
sudo rm -rf "$RELEASE_DIR"
sudo mv "$INCOMING" "$RELEASE_DIR"
sudo cp versions.env "$RELEASE_DIR/versions.env"
sudo chown -R root:root "$RELEASE_DIR"
sudo chmod -R go+rX "$RELEASE_DIR"
./install-tools.sh
render_settings
caddy_ready "$RELEASE_DIR/server/Caddyfile"
install_units "$RELEASE_DIR/server"

echo "== database"
database_up
(cd "$RELEASE_DIR" && sudo env POSTGRES_PASSWORD="$POSTGRES_PASSWORD" FLYWAY_CLI="$TOOLS/flyway-$FLYWAY_VERSION/flyway" \
   scripts/migrate.sh native)
(cd "$RELEASE_DIR" && sudo scripts/configure-db.sh native)

echo "== data services"
# The mock reads its answers from the release in service, so it starts after current points here (below) as well.
sudo systemctl enable --now seaweedfs
wait_for "the object store" curl -s -o /dev/null "http://127.0.0.1:$SEAWEED_S3_PORT" || { unit_log seaweedfs; exit 1; }
create_buckets

echo "== application"
sudo ln -sfn "$RELEASE_DIR" "$PLATFORM_OPT/current"
sudo systemctl enable platform-mock-mobile-money
sudo systemctl restart platform-mock-mobile-money
backend_up
sudo systemctl enable caddy
sudo systemctl restart caddy
sudo systemctl enable --now platform-watch.timer
if [ "$FIRST_RELEASE" = "1" ]; then
  echo "== first administrator: sign in as platform.admin with FIRST_ADMIN_PASSWORD and the code texted to FIRST_ADMIN_PHONE."
  echo "   Those two settings are never read again; remove them from .env when you have signed in."
fi

./smoke.sh
echo "$VERSION" > RELEASED
rm -f "$PLATFORM_HOME/watch/paused"
# Five releases are kept for rollbacks; the one in service is never removed.
ls -1d "$PLATFORM_OPT"/releases/*/ | sort -V | head -n -5 | grep -v "/$VERSION/" | xargs -r sudo rm -rf
echo "Released $VERSION."
# The very first release has no backup at all (the one before a release needs a database to exist), and the nightly
# one is hours away: take one now, so the server holds a backup from its first minute and the watcher's backup check
# does not text about a server that is simply new.
if ! ls backups/*/.complete > /dev/null 2>&1; then
  echo "== first backup"
  ./backup.sh "first-$VERSION"
fi
echo "== the watcher's checks now (./watch.sh --check; ./watch.sh --test-text sends a test text)"
./watch.sh --check || true
