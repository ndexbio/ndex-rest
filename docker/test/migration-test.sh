#!/usr/bin/env bash
# NDEx upgrade test — current released image → current local build.
#
# Usage: ./migration-test.sh [--skip-build] [--base <version>]
#
# The upgrade span under test is chosen by --base (default 3.0.4). A released version is seeded,
# then this build is brought up on its volume. Assertions about a specific migration only hold when
# the span crosses the release that introduced it, so those are gated on the base version rather
# than assumed — see spans_release().
#
# Runs as GROUP 2 of the integration suite, after the functional group has finished
# and its container and volume are gone. The two groups never share state: this one
# uses its own named volume, which is the only volume in the suite that deliberately
# survives a container swap.
#
#   phase A   the released image   seed a shared folder and its contents
#             stop + remove container, KEEP the volume
#   phase B   locally built image on the SAME volume, assert the upgrade
#
# The point is the upgrade path a real deployment takes: an instance running the
# released version, carrying data written by it, must come up on this build with its
# data intact, its schema advanced, and folder permissions resolving correctly.
# Seeding through the released image produces real stored state rather than fixtures
# shaped to suit the migration.
#
# Deps: docker, curl. Exits 0 on success, 1 on the first failed assertion.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FIXTURES_DIR="${SCRIPT_DIR}/fixtures"
REPO_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"

BASE_VERSION="${BASE_VERSION:-3.0.4}"
BASE_IMAGE="ndexbio/ndex-rest:${BASE_VERSION}"
CURRENT_IMAGE="ndexbio/ndex-rest"
CONTAINER="ndex-migration-test"
VOLUME="ndex-it-migration-data"
PORT=8080
BASE_URL="http://localhost:${PORT}"

OWNER="mig-owner"; OWNER_PW="MigOwner1!"
GRANTEE="mig-grantee"; GRANTEE_PW="MigGrantee1!"

SKIP_BUILD=false
usage() { echo "Usage: $0 [--skip-build] [--base <version>]" >&2; exit 2; }
while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build) SKIP_BUILD=true; shift ;;
    --base)       [[ $# -ge 2 && -n "$2" ]] || usage
                  BASE_VERSION="$2"; BASE_IMAGE="ndexbio/ndex-rest:${BASE_VERSION}"; shift 2 ;;
    *)            usage ;;
  esac
done

RED='\033[0;31m'; GREEN='\033[0;32m'; CYAN='\033[0;36m'; BOLD='\033[1m'; NC='\033[0m'
PASSED=0

step() { echo ""; echo -e "${BOLD}=== $1 ===${NC}"; }
ok()   { PASSED=$((PASSED+1)); echo -e "  ${GREEN}✓ PASS${NC}: $1"; }
die()  { echo ""; echo -e "  ${RED}✗ FAIL${NC}: $1"; echo -e "${RED}${BOLD}MIGRATION TEST FAILED${NC} (after ${PASSED} passing assertions)"; exit 1; }
expect() { [[ "$2" == "$3" ]] || die "$1 — got '$2', expected '$3'"; ok "$1 = $3"; }
skipped() { echo -e "  ${CYAN}—${NC} skipped: $1"; }
warn()    { echo -e "  ${CYAN}—${NC} note: $1"; }

# True when this upgrade span crosses the given release, i.e. the base predates it. A migration's
# effects can only be asserted on a span that actually runs that migration; from a later base the
# work is already done and the assertion would be testing nothing.
spans_release() { # <release>
  [[ "${BASE_VERSION}" != "$1" \
     && "$(printf '%s\n%s\n' "${BASE_VERSION}" "$1" | sort -V | head -1)" == "${BASE_VERSION}" ]]
}

cleanup() {
  echo ""
  echo -e "${CYAN}=== Cleanup (group 2) ===${NC}"
  docker rm -fv "${CONTAINER}" 2>/dev/null || true
  # A named volume is NOT removed by `docker rm -v`; it needs an explicit call. That
  # is exactly the property phase A relies on, so it must be undone deliberately here.
  docker volume rm "${VOLUME}" 2>/dev/null || true
  if docker volume inspect "${VOLUME}" &>/dev/null; then
    echo -e "  ${RED}WARNING: volume '${VOLUME}' still present — run: docker volume rm ${VOLUME}${NC}"
  else
    echo -e "  ${GREEN}✓ migration container and volume removed${NC}"
  fi
}
trap cleanup EXIT

# Purge up front too: a killed run leaves a volume behind, and a stale one would turn
# the next "fresh install" into an accidental upgrade.
docker rm -fv "${CONTAINER}" 2>/dev/null || true
docker volume rm "${VOLUME}" 2>/dev/null || true

psql_mig() {
  docker exec "${CONTAINER}" bash -c "
    DB_USER=\$(grep '^NdexDBUsername=' /apps/ndex/config/ndex.properties | cut -d= -f2-)
    DB_PASS=\$(grep '^NdexDBDBPassword=' /apps/ndex/config/ndex.properties | cut -d= -f2-)
    PGPASSWORD=\"\$DB_PASS\" psql -tA -h 127.0.0.1 -p 5432 -U \"\$DB_USER\" -d ndex -c \"$1\"
  " 2>/dev/null | tr -d '[:space:]'
}

start_container() { # image
  docker run -d --name "${CONTAINER}" -p "${PORT}:8080" -v "${VOLUME}:/apps" "$1" \
    --ndex --postgres --keycloak --solr --mailhog > /dev/null
  local waited=0
  until docker logs "${CONTAINER}" 2>&1 | grep -q "NDEx Deploy Container Ready"; do
    if [[ ${waited} -ge 180 ]]; then
      docker logs "${CONTAINER}" 2>&1 | tail -30
      die "container from $1 did not become ready within 180s"
    fi
    sleep 3; waited=$((waited+3))
  done
  until curl -s -o /dev/null "${BASE_URL}/v2/admin/status"; do sleep 2; done
}

uuid_of() { grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1; }
code()    { curl -s -o /dev/null -w '%{http_code}' "$@"; }
listed()  { if curl -s -u "$1" "${BASE_URL}/v3/files/folders/$2/list" | grep -q "$3"; then echo yes; else echo no; fi; }
# Searching by UUID isolates one document (uuid is a query field), so this is a permission
# answer rather than a relevance artifact.
found()   { if curl -s -u "$1" -X POST -H 'Content-Type: application/json' -d "{\"searchString\":\"$2\"}" \
                 "${BASE_URL}/v3/search/files?visibility=PRIVATE&start=0&size=50" | grep -q "$2"; then echo yes; else echo no; fi; }

# ══════════════════════════════════════════════════════════════════════════════
step "Phase A — seed on the released image (${BASE_IMAGE})"
# A released tag is immutable, so a local copy is as good as a fresh pull. Falling back to it
# keeps a registry hiccup from failing an upgrade span that has everything it needs.
if ! docker pull "${BASE_IMAGE}" > /dev/null 2>&1; then
  docker image inspect "${BASE_IMAGE}" > /dev/null 2>&1 \
    || die "could not pull ${BASE_IMAGE}, and no local copy to fall back on"
  warn "could not reach the registry — using the local copy of ${BASE_IMAGE}"
fi
start_container "${BASE_IMAGE}"
ok "released image ready on a fresh volume"

for U in "${OWNER}:${OWNER_PW}" "${GRANTEE}:${GRANTEE_PW}"; do
  UN="${U%%:*}"; UP="${U##*:}"
  curl -s -o /dev/null -X POST -H 'Content-Type: application/json' \
    -d "{\"userName\":\"${UN}\",\"password\":\"${UP}\",\"emailAddress\":\"${UN}@ndex-migration.local\",\"firstName\":\"Mig\",\"lastName\":\"Test\"}" \
    "${BASE_URL}/v2/user"
done
G_UID=$(curl -s -u "${OWNER}:${OWNER_PW}" "${BASE_URL}/v2/user?username=${GRANTEE}" | grep -oE '"externalId":"[0-9a-f-]{36}"' | cut -d'"' -f4)
[[ -n "${G_UID}" ]] || die "could not resolve grantee id on the released image"

# The ticket's failing order: grant on an empty folder, then add content.
M_FOLDER=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d '{"name":"mig-shared"}' "${BASE_URL}/v3/files/folders/" | uuid_of)
[[ -n "${M_FOLDER}" ]] || die "could not create folder on the released image"
curl -s -o /dev/null -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${M_FOLDER}\":\"FOLDER\"},\"members\":{\"${G_UID}\":\"WRITE\"}}" \
  "${BASE_URL}/v3/files/sharing/members"

M_NET=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" \
  "${BASE_URL}/v3/networks?folderId=${M_FOLDER}" | uuid_of)
[[ -n "${M_NET}" ]] || die "could not upload network into the folder on the released image"
M_SUB=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d "{\"name\":\"mig-sub\",\"parent\":\"${M_FOLDER}\"}" "${BASE_URL}/v3/files/folders/" | uuid_of)

# Never-downgrade fixture: a direct WRITE on a network whose folder grants only READ.
M_NET2=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks" | uuid_of)
M_RFOLDER=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d '{"name":"mig-readonly"}' "${BASE_URL}/v3/files/folders/" | uuid_of)
curl -s -o /dev/null -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${M_RFOLDER}\":\"FOLDER\"},\"members\":{\"${G_UID}\":\"READ\"}}" \
  "${BASE_URL}/v3/files/sharing/members"
curl -s -o /dev/null -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d "{\"targetFolder\":\"${M_RFOLDER}\",\"networks\":[\"${M_NET2}\"]}" "${BASE_URL}/v3/batch/networks/move"
curl -s -o /dev/null -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${M_NET2}\":\"NETWORK\"},\"members\":{\"${G_UID}\":\"WRITE\"}}" \
  "${BASE_URL}/v3/files/sharing/members"
ok "seeded: shared folder, its contents, and a direct-WRITE-under-READ fixture"

# Trash fixtures for schema_update_3.0.5_to_3.0.10. Two networks that end up in the same state on
# the released image — soft-deleted, not a trash root, still parented in a folder — for opposite
# reasons, which the migration has to tell apart:
#   M_V2NET    deleted through the v2 API. Its folder stays live. Not in the bin, files gone: the
#              migration must detach it, or restoring that folder later would resurrect it.
#   M_MEMBER   swept into the trash when its folder was force-deleted. A genuine member: it must
#              keep its parent, or the folder could no longer be restored with its contents.
M_V2FOLDER=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d '{"name":"mig-v2-delete"}' "${BASE_URL}/v3/files/folders/" | uuid_of)
M_V2NET=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" \
  "${BASE_URL}/v3/networks?folderId=${M_V2FOLDER}" | uuid_of)
M_TRASHFOLDER=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  -d '{"name":"mig-trashed"}' "${BASE_URL}/v3/files/folders/" | uuid_of)
M_MEMBER=$(curl -s -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" \
  "${BASE_URL}/v3/networks?folderId=${M_TRASHFOLDER}" | uuid_of)
[[ -n "${M_V2FOLDER}" && -n "${M_V2NET}" && -n "${M_TRASHFOLDER}" && -n "${M_MEMBER}" ]] \
  || die "could not seed the trash fixtures on the released image"

# Let indexing finish on the OLD image before the container goes away. NdexServerQueue persists
# its tasks in the database, so a task still queued here would replay under the new build and
# write parentUuid onto the document before the backfill ran — making the pre-reindex assertion
# below pass or fail depending on timing rather than on behaviour.
for N in "${M_NET}" "${M_NET2}" "${M_V2NET}" "${M_MEMBER}"; do
  WAITED=0
  until curl -s -u "${OWNER}:${OWNER_PW}" "${BASE_URL}/v3/networks/${N}/summary" | grep -q '"completed":true'; do
    WAITED=$((WAITED+2))
    [[ ${WAITED} -ge 180 ]] && die "network ${N} did not finish loading on the released image"
    sleep 2
  done
done
# The deletes need loaded networks (a loading network is locked), so they come after the wait above
# and before the drain below, which then also covers the index tasks they queue.
[[ "$(code -X DELETE -u "${OWNER}:${OWNER_PW}" "${BASE_URL}/v2/network/${M_V2NET}")" =~ ^2 ]] \
  || die "v2 delete of the trash fixture failed on the released image"
[[ "$(code -X DELETE -u "${OWNER}:${OWNER_PW}" "${BASE_URL}/v3/files/folders/${M_TRASHFOLDER}?force=true")" =~ ^2 ]] \
  || die "forced delete of the trash fixture folder failed on the released image"
expect "released image: the v2-deleted network is still parented in its folder (what the migration fixes)" \
  "$(psql_mig "SELECT parent FROM core.network WHERE \\\"UUID\\\"='${M_V2NET}'")" "${M_V2FOLDER}"

until [[ "$(psql_mig "SELECT count(*) FROM core.task WHERE status='QUEUED' OR status='PROCESSING'")" == "0" ]]; do
  WAITED=$((WAITED+2))
  [[ ${WAITED} -ge 240 ]] && die "index tasks were still pending on the released image"
  sleep 2
done
ok "indexing drained on the released image, so nothing replays under the new build"

# Record the pre-upgrade facts the post-upgrade assertions are measured against.
PRE_SCHEMA=$(psql_mig "SELECT version FROM core.schema_version ORDER BY applied_at DESC LIMIT 1")
PRE_UNM=$(psql_mig "SELECT count(*) FROM core.user_network_membership")
PRE_NETS=$(psql_mig "SELECT count(*) FROM core.network WHERE is_deleted=false")
echo "  pre-upgrade: schema=${PRE_SCHEMA}, networks=${PRE_NETS}, membership rows=${PRE_UNM}"
[[ -n "${PRE_SCHEMA}" ]] || die "could not read the pre-upgrade schema version"

# ══════════════════════════════════════════════════════════════════════════════
step "Phase B — swap to the current build on the SAME volume"
if [[ "${SKIP_BUILD}" != "true" ]]; then
  ( cd "${REPO_DIR}" && make docker > /dev/null 2>&1 ) || die "make docker failed"
fi
docker rm -f "${CONTAINER}" > /dev/null 2>&1   # named volume survives this by design
start_container "${CURRENT_IMAGE}"
ok "current build started on the pre-existing data volume"

expect "schema advanced to the current version in one boot" \
  "$(psql_mig "SELECT version FROM core.schema_version ORDER BY applied_at DESC LIMIT 1")" "3.0.10"
expect "no data was lost across the upgrade" \
  "$(psql_mig "SELECT count(*) FROM core.network WHERE is_deleted=false")" "${PRE_NETS}"
expect "network_parent_idx exists" \
  "$(psql_mig "SELECT count(*) FROM pg_indexes WHERE schemaname='core' AND indexname='network_parent_idx'")" 1

# schema_update_3.0.5_to_3.0.10: trash indexes, the trash-flag invariants, the v2-delete data fix,
# and trashed_at.
expect "trash indexes exist (trashed children by parent, trash roots by owner)" \
  "$(psql_mig "SELECT count(*) FROM pg_indexes WHERE schemaname='core' AND indexname IN ('folder_trashed_parent_idx','network_trashed_parent_idx','shortcut_trashed_parent_idx','folder_trash_root_idx','network_trash_root_idx','shortcut_trash_root_idx')")" 6
expect "trash-flag constraints exist on folder, network and shortcut" \
  "$(psql_mig "SELECT count(*) FROM pg_constraint WHERE conname IN ('folder_trash_root_is_deleted','network_trash_root_is_deleted','shortcut_trash_root_is_deleted')")" 3
expect "a network deleted through the v2 API was detached from its live folder" \
  "$(psql_mig "SELECT coalesce(parent::text,'home') FROM core.network WHERE \\\"UUID\\\"='${M_V2NET}'")" "home"
expect "a network trashed along with its folder kept its parent" \
  "$(psql_mig "SELECT parent FROM core.network WHERE \\\"UUID\\\"='${M_MEMBER}'")" "${M_TRASHFOLDER}"
# trashed_at. The released image kept the trash time in modification_time, so that is the only place
# the migration can take it from for what is already in the bin. Only the root gets one: a member
# expires with its root, and a network deleted through the v2 API is not in the bin at all.
expect "trashed_at exists on folder, network and shortcut" \
  "$(psql_mig "SELECT count(*) FROM information_schema.columns WHERE table_schema='core' AND column_name='trashed_at' AND table_name IN ('folder','network','shortcut')")" 3
expect "trash-time constraints exist on folder, network and shortcut" \
  "$(psql_mig "SELECT count(*) FROM pg_constraint WHERE conname IN ('folder_trash_root_has_trashed_at','network_trash_root_has_trashed_at','shortcut_trash_root_has_trashed_at')")" 3
expect "a folder trashed on the released image got its trash time from modification_time" \
  "$(psql_mig "SELECT (trashed_at = modification_time)::text FROM core.folder WHERE \\\"UUID\\\"='${M_TRASHFOLDER}'")" "true"
expect "a network trashed along with that folder has no trash time of its own" \
  "$(psql_mig "SELECT coalesce(trashed_at::text,'none') FROM core.network WHERE \\\"UUID\\\"='${M_MEMBER}'")" "none"
expect "a network deleted through the v2 API has no trash time" \
  "$(psql_mig "SELECT coalesce(trashed_at::text,'none') FROM core.network WHERE \\\"UUID\\\"='${M_V2NET}'")" "none"
expect "every trash root has a trash time, and nothing else does" \
  "$(psql_mig "SELECT (SELECT count(*) FROM core.folder WHERE show_in_trash <> (trashed_at IS NOT NULL)) + (SELECT count(*) FROM core.network WHERE show_in_trash <> (trashed_at IS NOT NULL)) + (SELECT count(*) FROM core.shortcut WHERE show_in_trash <> (trashed_at IS NOT NULL))")" 0
# The archive is created by schema_update_3.0.3_to_3.0.5 with CREATE TABLE IF NOT EXISTS ... AS
# SELECT, so it only captures anything on a span that crosses 3.0.5. From a later base the table is
# already there and the statement is a no-op — asserting a row count then would assert nothing.
if spans_release 3.0.5; then
  expect "membership archive captured the pre-upgrade rows" \
    "$(psql_mig "SELECT count(*) FROM core.user_network_membership_archive")" "${PRE_UNM}"
  expect "never-downgrade: direct WRITE under a READ-only folder survived cleanup" \
    "$(psql_mig "SELECT count(*) FROM core.user_network_membership WHERE network_id='${M_NET2}' AND permission_type::text='WRITE'")" 1
else
  skipped "membership archive — base ${BASE_VERSION} already carries it, so this span never runs that migration"
fi

# The headline: data seeded on the broken version now resolves, with NO re-grant.
expect "grantee sees the network added after the grant, with no re-share" "$(listed "${GRANTEE}:${GRANTEE_PW}" "${M_FOLDER}" "${M_NET}")" yes
expect "grantee sees the subfolder added after the grant, with no re-share" "$(listed "${GRANTEE}:${GRANTEE_PW}" "${M_FOLDER}" "${M_SUB}")" yes
expect "grantee can open the network added after the grant" \
  "$(code -u "${GRANTEE}:${GRANTEE_PW}" "${BASE_URL}/v3/networks/${M_NET}")" 200
expect "grantee can open the subfolder added after the grant" \
  "$(code -u "${GRANTEE}:${GRANTEE_PW}" "${BASE_URL}/v3/files/folders/${M_SUB}")" 200
expect "owner still sees their own network" \
  "$(code -u "${OWNER}:${OWNER_PW}" "${BASE_URL}/v3/networks/${M_NET}")" 200

# ── the one operator action this release requires ─────────────────────────────
# Documents written by the released image carry the old copied-on access list and no
# parentUuid, so folder-propagated search cannot work until they are rewritten. Asserting
# the "before" state keeps the upgrade note honest: it is a real requirement, not boilerplate.
expect "before the reindex, the grantee cannot yet FIND the shared network" \
  "$(found "${GRANTEE}:${GRANTEE_PW}" "${M_NET}")" no

# ── the core merge: ndex-nfs must exist and be empty before the rebuild ───────
# /apps is a persistent volume, so .initialized survives the image swap. Configset installation
# therefore runs on every start rather than behind that sentinel — without that, this core would be
# created from Solr's default configset and its schema would silently lack parentUuid and entityType.
# Asserting the empty-then-populated transition is what proves the rebuild did the work.
expect "the ndex-nfs core exists on the upgraded container" \
  "$(docker exec "${CONTAINER}" bash -c "curl -s 'http://localhost:8983/solr/admin/cores?action=STATUS&core=ndex-nfs&indexInfo=false&wt=json' | grep -q ndex-nfs && echo yes || echo no")" yes
expect "its configset was installed despite .initialized already existing" \
  "$(docker exec "${CONTAINER}" bash -c "test -f /apps/solr/data/configsets/ndex-nfs/conf/schema.xml && echo yes || echo no")" yes
expect "ndex-nfs is empty before the rebuild" \
  "$(docker exec "${CONTAINER}" bash -c "curl -s 'http://localhost:8983/solr/ndex-nfs/select?q=*:*&rows=0&wt=json'" 2>/dev/null | grep -oE '"numFound":[0-9]+' | grep -oE '[0-9]+$')" 0

MIG_PW=$(docker exec "${CONTAINER}" bash -c "grep '^MigrationPassword=' /apps/ndex/config/ndex.properties | cut -d= -f2-" | tr -d '[:space:]')
[[ -n "${MIG_PW}" ]] || die "could not read MigrationPassword for the backfill reindex"
REIDX_HTTP=$(code "${BASE_URL}/v3/admin/reindex-v3?password=${MIG_PW}")
expect "the documented backfill reindex succeeds" "${REIDX_HTTP}" 200

expect "after the reindex, the grantee FINDS a network shared before the upgrade" \
  "$(found "${GRANTEE}:${GRANTEE_PW}" "${M_NET}")" yes
expect "the owner finds it too" \
  "$(found "${OWNER}:${OWNER_PW}" "${M_NET}")" yes
expect "the backfill wrote parentUuid onto the network document" \
  "$(docker exec "${CONTAINER}" bash -c "curl -s 'http://localhost:8983/solr/ndex-nfs/select?q=uuid:${M_NET}&fq=parentUuid:${M_FOLDER}&rows=0&wt=json'" 2>/dev/null | grep -oE '"numFound":[0-9]+' | grep -oE '[0-9]+$')" 1
# The stale copied-on access list is now gone at the schema level rather than merely unpopulated:
# ndex-nfs declares no userRead/userEdit at all. Asserting that is stronger than asserting no
# document carries one — and it is the only form that works, since querying fq=userRead:* against a
# schema without the field is an error rather than a zero-hit search.
expect "ndex-nfs declares no stale access-list fields" \
  "$(docker exec "${CONTAINER}" bash -c "curl -s 'http://localhost:8983/solr/ndex-nfs/schema/fields?wt=json'" 2>/dev/null | grep -cE '"name":"(userRead|userEdit)"')" 0

# The old cores are the rollback path for this release, so the rebuild must leave them alone. They
# exist here only because the released image created them; a fresh install never has them.
PRE_MERGE_DOCS=$(docker exec "${CONTAINER}" bash -c "curl -s 'http://localhost:8983/solr/private-nfs/select?q=*:*&rows=0&wt=json'" 2>/dev/null | grep -oE '"numFound":[0-9]+' | grep -oE '[0-9]+$' || echo 0)
[[ "${PRE_MERGE_DOCS}" -gt 0 ]] \
  && ok "private-nfs still holds its ${PRE_MERGE_DOCS} pre-upgrade documents (rollback path intact)" \
  || die "the rebuild emptied private-nfs — the rollback path for this release is gone"

# Restoring a folder that went to the trash under the released build. This comes last on purpose:
# a restore re-indexes what it brings back, and the search assertions above measure an index that
# nothing but the documented rebuild has written to.
expect "a folder trashed before the upgrade restores under the new build" \
  "$(code -X POST -u "${OWNER}:${OWNER_PW}" -H 'Content-Type: application/json' \
       -d "{\"folders\":[\"${M_TRASHFOLDER}\"]}" "${BASE_URL}/v3/files/trash/restore")" 204
expect "and brings back the network that was trashed with it" \
  "$(psql_mig "SELECT is_deleted FROM core.network WHERE \\\"UUID\\\"='${M_MEMBER}'")" "f"
expect "while the v2-deleted network stays deleted" \
  "$(psql_mig "SELECT is_deleted FROM core.network WHERE \\\"UUID\\\"='${M_V2NET}'")" "t"

echo ""
echo -e "${GREEN}${BOLD}================================================${NC}"
echo -e "${GREEN}${BOLD}  ✓ MIGRATION TEST PASSED — span ${BASE_VERSION} → current (${PASSED} assertions)${NC}"
echo -e "${GREEN}${BOLD}================================================${NC}"
exit 0
