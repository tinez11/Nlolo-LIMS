# shellcheck shell=bash
# Shared by the server scripts (2026-11-20, ticket 10 of .scratch/authentik-cutover: the platform runs natively under
# systemd). Sourced, never run. Loads .env and versions.env, and names every place on the server once.
#
# The scripts run as the deploy user, who has sudo (bootstrap-server.sh): starting services and reading the databases
# needs root, as running containers did.

PLATFORM_HOME="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
set -a; . "$PLATFORM_HOME/.env"; . "$PLATFORM_HOME/versions.env"; set +a

# Releases: /opt/platform/releases/<version>, the one in service linked as /opt/platform/current.
PLATFORM_OPT=/opt/platform
TOOLS=$PLATFORM_OPT/tools
# Each service's settings, rendered from .env by remote-release.sh, readable by root and that service only.
ETC=/etc/platform

PG_SERVICE="postgresql@${POSTGRES_MAJOR}-main"
# Ports, all on loopback; only Caddy listens on the network.
BACKEND_PORT=8080
BACKEND_MANAGEMENT_PORT=9090
MOCK_MONEY_PORT=8089
SEAWEED_S3_PORT=8333
SEAWEED_MASTER_PORT=9333

psql_() { sudo -u postgres psql -v ON_ERROR_STOP=1 "$@"; }

wait_for() {   # wait_for <what> <command...>: up to three minutes
  local what="$1" i=0; shift
  until "$@"; do
    i=$((i + 1))
    if [ "$i" -gt 90 ]; then
      echo "$what did not become ready in three minutes" >&2
      return 1
    fi
    sleep 2
  done
}

backend_ready() {
  curl -sf "http://127.0.0.1:$BACKEND_MANAGEMENT_PORT/actuator/health/readiness" | grep -q '"UP"'
}

# One look at a unit's last lines when it fails, so the release log says why.
unit_log() { sudo journalctl -u "$1" -n 60 --no-pager >&2 || true; }
