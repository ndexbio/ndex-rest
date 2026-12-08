#!/usr/bin/env bash
# purge-expired-trash.sh — trash retention: asks the NDEx server to permanently delete everything
# that has been in the trash longer than TrashRetentionDays (30 days unless set in ndex.properties).
#
# The server does the work. It knows what belongs to each trashed folder, and it clears Postgres,
# the search index and the network files in the right order. This script only makes the call, so it
# is what a scheduler runs — typically cron, once a night, on the machine NDEx runs on:
#
#   15 3 * * *  /usr/local/bin/purge-expired-trash.sh >> /var/log/ndex/trash-retention.log 2>&1
#
# and for NDEx running in a container named "ndex":
#
#   15 3 * * *  docker exec ndex purge-expired-trash.sh >> /var/log/ndex-trash-retention.log 2>&1
#
# Usage: purge-expired-trash.sh [--dry-run] [--limit N] [--older-than-days N]
#
#   --dry-run            Delete nothing; report what a real run would delete.
#   --limit N            Delete at most N trash entries in this run (server default: 500). A larger
#                        backlog is worked off over successive runs.
#   --older-than-days N  Keep trash longer than the configured window for this run. The server
#                        refuses a value shorter than TrashRetentionDays.
#
# Environment:
#   NDEX_URL         Where the server listens. Default http://127.0.0.1:8080
#   NDEX_PROPERTIES  The server's ndex.properties. Default /apps/ndex/config/ndex.properties
#   NDEX_TIMEOUT     Seconds to wait for the sweep to finish. Default 3600
#
# The call carries the server's admin key (NdexSystemUserPassword from ndex.properties, base64
# encoded) and the server accepts it only when called directly — not through the web proxy — from a
# host listed in ALLOWED_ADMIN_HOSTS. Run it on the server itself, as a user who can read
# ndex.properties.
#
# Exit status: 0 when the sweep ran cleanly (or retention is switched off); non-zero when the server
# could not be reached, refused the call, or failed to delete at least one entry. The server's
# summary is printed either way, so the scheduler's log shows what happened.
set -euo pipefail

NDEX_URL="${NDEX_URL:-http://127.0.0.1:8080}"
NDEX_PROPERTIES="${NDEX_PROPERTIES:-/apps/ndex/config/ndex.properties}"
NDEX_TIMEOUT="${NDEX_TIMEOUT:-3600}"

DRY_RUN=false
QUERY="dryRun=false"

usage() { sed -n '2,35p' "$0" | sed 's/^# \{0,1\}//'; }
die()   { echo "$(date '+%Y-%m-%d %H:%M:%S') purge-expired-trash: ERROR: $*" >&2; exit 1; }

# A whole number, or exit. Keeps anything else out of the query string.
whole_number() {
  [[ "${2:-}" =~ ^[0-9]+$ ]] || die "$1 needs a whole number, got '${2:-}'"
  echo "$2"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run)          DRY_RUN=true; shift ;;
    --limit)            QUERY="${QUERY}&limit=$(whole_number --limit "${2:-}")"; shift 2 ;;
    --older-than-days)  QUERY="${QUERY}&olderThanDays=$(whole_number --older-than-days "${2:-}")"; shift 2 ;;
    -h|--help)          usage; exit 0 ;;
    *)                  usage >&2; die "unknown argument: $1" ;;
  esac
done
if [[ "${DRY_RUN}" == "true" ]]; then
  QUERY="${QUERY/dryRun=false/dryRun=true}"
fi

[[ -r "${NDEX_PROPERTIES}" ]] || die "cannot read ${NDEX_PROPERTIES} (set NDEX_PROPERTIES)"

# The value of one property, without its trailing carriage return if the file has DOS line endings.
property() {
  grep -m1 "^$1=" "${NDEX_PROPERTIES}" | cut -d= -f2- | tr -d '\r' || true
}

SYSTEM_PASSWORD="$(property NdexSystemUserPassword)"
[[ -n "${SYSTEM_PASSWORD}" ]] || die "NdexSystemUserPassword not found in ${NDEX_PROPERTIES}"
ADMIN_KEY="$(printf '%s' "${SYSTEM_PASSWORD}" | base64 | tr -d '\n')"

# The key goes to curl on stdin as a config file, never on its command line, where any user on the
# machine could read it from the process list. NDEX_URL must be the server itself, not the public
# address: the server refuses this call when it arrives through a proxy.
RESPONSE="$(curl --silent --show-error --max-time "${NDEX_TIMEOUT}" \
  --request POST --write-out '\n%{http_code}' --config - \
  "${NDEX_URL}/v3/admin/trash/purge-expired?${QUERY}" <<EOF
header = "NDEx-Admin-Key: ${ADMIN_KEY}"
EOF
)" || die "could not reach NDEx at ${NDEX_URL}"

HTTP_STATUS="$(printf '%s\n' "${RESPONSE}" | tail -n 1)"
BODY="$(printf '%s\n' "${RESPONSE}" | sed '$d')"

echo "$(date '+%Y-%m-%d %H:%M:%S') purge-expired-trash: HTTP ${HTTP_STATUS} ${BODY}"

[[ "${HTTP_STATUS}" == "200" ]] || exit 1
