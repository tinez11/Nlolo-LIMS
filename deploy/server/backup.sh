#!/usr/bin/env bash
# The database and every document, then a copy off the server (2026-10-13, deployment pilot §4; native since
# 2026-11-20, ticket 10 of .scratch/authentik-cutover). Nightly from cron and before every release.
#
# Logins live in the platform's own database since 2026-12-01 (the login schema, .scratch/own-java-login), so one dump
# holds both: a restore can no longer bring back policies whose owners cannot sign in. Keycloak's and then Authentik's
# separate database is gone. The sign-in's token keys in that dump are encrypted with LOGIN_KEY_ENCRYPTION_KEY: keep
# that setting with the backups, or a restored server cannot sign anyone in (DEPLOYMENT-GUIDE.md, "Lost the
# key-encryption key").
#
# Usage: ./backup.sh [label]      prints the backup directory on its last line
set -euo pipefail
cd "$(dirname "$0")"
. ./platform-lib.sh
. ./offsite.sh

STAMP="$(date +%Y%m%d-%H%M%S)-${1:-nightly}"
DIR="$PWD/backups/$STAMP"
mkdir -p "$DIR"

# The deploy user writes the dumps into its own folder; only the reading needs postgres.
# shellcheck disable=SC2024
sudo -u postgres pg_dump -Fc lifeplatform > "$DIR/lifeplatform.dump"

# The documents, straight off the object store's own data directory: SeaweedFS keeps them as its volume files, and a
# file-level copy restores without needing the S3 API up.
# shellcheck disable=SC2024
sudo tar czf - -C /var/lib/seaweedfs . > "$DIR/objects.tar.gz"

cat RELEASED > "$DIR/RELEASE" 2>/dev/null || echo unknown > "$DIR/RELEASE"
# The dumps are whole (set -e would have stopped otherwise): the watcher looks for this (watch.sh, check_backup).
touch "$DIR/.complete"

# Seven here; the off-server copies below are the ones that matter for losing the machine.
ls -1d backups/*/ 2>/dev/null | sort | head -n -7 | xargs -r rm -rf

if offsite_configured; then
  # Encrypted on the way out (offsite.sh); fetch-backup.sh brings one back.
  rc copy "$DIR" "safe:daily/$STAMP"
  if [ "$(date +%u)" = "7" ]; then rc copy "$DIR" "safe:weekly/$STAMP"; fi
  # The off-server copy went: the watcher's check_backup reads this file's age.
  touch backups/.offsite-ok
  rc delete --min-age 15d "safe:daily" || true
  rc delete --min-age 57d "safe:weekly" || true
else
  echo "WARNING: BACKUP_S3_ENDPOINT is empty -- this backup exists only on this server, so it survives a bad" >&2
  echo "         release and not a lost machine. Fill the BACKUP_S3_* settings in .env." >&2
fi

echo "$DIR"
