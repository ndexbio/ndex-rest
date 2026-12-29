#!/usr/bin/env bash
# Trash bin: who may restore and purge, what goes with a trashed folder, and what a purge leaves alone.
#
# Sourced by integration-test.sh, never executed on its own: the whole suite shares one shell, so
# this group sees the harness helpers and the users earlier groups created.
#
# Vocabulary used throughout. A trash ROOT is an item its owner deleted directly — it is what
# GET /v3/files/trash lists. Forcing the delete of a folder also sends everything live beneath it to
# the trash; those rows are the folder's MEMBERS, and they come and go with it. In the database a
# root is is_deleted AND show_in_trash, a member is is_deleted AND NOT show_in_trash.
#
# Every scenario asserts on the rows themselves as well as on the HTTP status, because the defects
# this group pins down all returned 2xx: a restore that moved someone else's live network, a purge
# that deleted another user's data, a restored folder whose contents never came back to search.
# That needs psql and the container's file system, so the group is skipped against a remote server.

if [[ -z "${REMOTE_NDEX_URL}" ]]; then

TR_A="${TEST_USER}:${TEST_PASS}"      # the owner in every scenario
TR_B="${TEST_USER2}:${TEST_PASS2}"    # a second user: an outsider, or a collaborator with WRITE

# ── helpers ───────────────────────────────────────────────────────────────────

# Reads a creation response on stdin and prints the uuid it carries.
trash_uuid_of() {
  grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true
}

# trash_mkfolder <auth> <name> [parentId] → uuid
trash_mkfolder() {
  local auth="$1" name="$2" parent="${3:-}" body
  if [[ -n "${parent}" ]]; then
    body="{\"name\":\"${name}\",\"parent\":\"${parent}\"}"
  else
    body="{\"name\":\"${name}\"}"
  fi
  curl -s -X POST -u "${auth}" -H "Content-Type: application/json" -d "${body}" \
    "${BASE_URL}/v3/files/folders/" | trash_uuid_of
}

# trash_upload <auth> [folderId] → uuid of a loaded network. Waits for the load to finish: a network
# that is still loading is locked, and a delete of a locked network is refused.
trash_upload() {
  local auth="$1" folder="${2:-}" url="${BASE_URL}/v3/networks" id elapsed=0
  if [[ -n "${folder}" ]]; then url="${url}?folderId=${folder}"; fi
  id=$(curl -s -X POST -u "${auth}" -H "Content-Type: application/json" \
    --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${url}" | trash_uuid_of)
  if [[ -n "${id}" ]]; then
    until curl -s -u "${auth}" "${BASE_URL}/v3/networks/${id}/summary" | grep -q '"completed":true'; do
      if [[ ${elapsed} -ge ${LOAD_TIMEOUT} ]]; then id=""; break; fi
      sleep 2; elapsed=$((elapsed + 2))
    done
  fi
  echo "${id}"
}

# trash_mkshortcut <auth> <name> <parentId> <targetNetworkId> → uuid
trash_mkshortcut() {
  curl -s -X POST -u "$1" -H "Content-Type: application/json" \
    -d "{\"name\":\"$2\",\"parent\":\"$3\",\"target\":\"$4\",\"targetType\":\"NETWORK\"}" \
    "${BASE_URL}/v3/files/shortcuts/" | trash_uuid_of
}

# trash_http <METHOD> <auth> <url> [json] → HTTP status. Counts as one API call.
trash_http() {
  local method="$1" auth="$2" url="$3" data="${4:-}"
  if [[ -n "${data}" ]]; then
    curl -s -o /dev/null -w "%{http_code}" -X "${method}" -u "${auth}" \
      -H "Content-Type: application/json" -d "${data}" "${url}"
  else
    curl -s -o /dev/null -w "%{http_code}" -X "${method}" -u "${auth}" "${url}"
  fi
}

# trash_ok <METHOD> <auth> <url> [json] — a setup call that must succeed. Fails the suite on anything
# but 2xx, so a setup step that did not take effect is reported where it happened rather than as a
# confusing failure in the assertion that depended on it.
trash_ok() {
  local http
  http=$(trash_http "$@")
  [[ "${http}" =~ ^2 ]] || api_fail "trash setup: $1 $3 → HTTP ${http}"
}

# trash_state <table> <uuid> → live | root | member | gone
trash_state() {
  local flags
  flags=$(psql_ndex "SELECT is_deleted::text || ',' || show_in_trash::text FROM $1 WHERE \\\"UUID\\\"='$2'")
  case "${flags}" in
    "false,false") echo "live" ;;
    "true,true")   echo "root" ;;
    "true,false")  echo "member" ;;
    "")            echo "gone" ;;
    *)             echo "invalid(${flags})" ;;
  esac
}

# trash_parent <table> <uuid> → the parent folder uuid, or "home"
trash_parent() {
  psql_ndex "SELECT coalesce(parent::text, 'home') FROM $1 WHERE \\\"UUID\\\"='$2'"
}

# trash_expect_state <table> <uuid> <expected> <what>
trash_expect_state() {
  local actual
  actual=$(trash_state "$1" "$2")
  [[ "${actual}" == "$3" ]] || api_fail "$4: expected $1 $2 to be '$3', found '${actual}'"
}

# trash_mtime <table> <uuid> → the row's modification_time: when its content last changed
trash_mtime() {
  psql_ndex "SELECT modification_time FROM $1 WHERE \\\"UUID\\\"='$2'"
}

# trash_trashed_at <table> <uuid> → when the row was trashed, or "none". Only a trash root has one.
trash_trashed_at() {
  psql_ndex "SELECT coalesce(trashed_at::text, 'none') FROM $1 WHERE \\\"UUID\\\"='$2'"
}

# trash_api_mtime <auth> <networkId> → modificationTime as GET /v3/networks/{id}/summary reports it
trash_api_mtime() {
  curl -s -u "$1" "${BASE_URL}/v3/networks/$2/summary" \
    | docker exec -i "${CONTAINER_NAME}" jq -r '.modificationTime // empty'
}

# trash_listed_field <auth> <uuid> <field> → that field of the uuid's entry in GET /v3/files/trash,
# or nothing when the entry or the field is absent
trash_listed_field() {
  curl -s -u "$1" "${BASE_URL}/v3/files/trash" \
    | docker exec -i "${CONTAINER_NAME}" jq -r --arg id "$2" --arg f "$3" '.[] | select(.uuid == $id) | .[$f] // empty'
}

# trash_has_files <networkId> → exits 0 when the network's data directory exists in the container
trash_has_files() {
  docker exec "${CONTAINER_NAME}" bash -c "
    root=\$(grep '^NdexRoot=' /apps/ndex/config/ndex.properties | cut -d= -f2-)
    test -d \"\${root}/data/$1\"" 2>/dev/null
}

# trash_listed <auth> <uuid> → exits 0 when GET /v3/files/trash lists the uuid for that user
trash_listed() {
  curl -s -u "$1" "${BASE_URL}/v3/files/trash" | grep -q "$2"
}

TR_TAG="trash${RANDOM}${RANDOM}"
TR_UID_B=$(curl -s -u "${TR_A}" "${BASE_URL}/v2/user?username=${TEST_USER2}" \
  | grep -oE '"externalId":"[0-9a-f-]{36}"' | cut -d'"' -f4 || true)
[[ -n "${TR_UID_B}" ]] || api_fail "trash: could not resolve the id of ${TEST_USER2}"

# ══════════════════════════════════════════════════════════════════════════════
# 1. Restore and purge act only on the caller's own trash roots
#
# Both endpoints used to check nothing but that the caller was signed in. Anyone who knew an id
# could restore or permanently delete another user's trashed item. Restore did not even check that
# the item was in the trash: naming a LIVE item moved it to its owner's home folder, which strips
# every permission it inherited from the folder it was in.
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: restore and purge act only on the caller's own trash roots"

TR1_FOLDER=$(trash_mkfolder "${TR_A}" "${TR_TAG}-own")
TR1_LIVE=$(trash_upload "${TR_A}" "${TR1_FOLDER}")
TR1_TRASHED=$(trash_upload "${TR_A}")
[[ -n "${TR1_FOLDER}" && -n "${TR1_LIVE}" && -n "${TR1_TRASHED}" ]] || api_fail "trash 1: fixture setup failed"

# Moving a network to the trash and back is not a modification. The trash used to keep its time in
# modification_time, so a trashed network — and later the restored one — claimed to have been
# modified at the moment it was deleted, and the real time was lost. The pause makes sure a stamp
# written now could not equal the time recorded here.
TR1_MTIME=$(trash_mtime network "${TR1_TRASHED}")
TR1_API_MTIME=$(trash_api_mtime "${TR_A}" "${TR1_TRASHED}")
[[ -n "${TR1_MTIME}" && -n "${TR1_API_MTIME}" ]] || api_fail "trash 1: could not read the network's modification time"
sleep 1

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/networks/${TR1_TRASHED} (owner) — to the trash"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/networks/${TR1_TRASHED}")
[[ "${TR_HTTP}" =~ ^2 ]] || api_fail "trash 1: soft delete → HTTP ${TR_HTTP}"
trash_expect_state network "${TR1_TRASHED}" root "trash 1: after a soft delete"
[[ "$(trash_mtime network "${TR1_TRASHED}")" == "${TR1_MTIME}" ]] \
  || api_fail "REGRESSION: moving a network to the trash changed its modification time"
[[ "$(trash_trashed_at network "${TR1_TRASHED}")" != "none" ]] \
  || api_fail "trash 1: a trashed network has no trashed_at"
# The bin reports both times: modificationTime is still when the content last changed, and trashedAt
# is when the entry was trashed, which is what retention counts from. The listing used to carry the
# trash time in modificationTime, because it had no other.
TR1_BIN_MTIME=$(trash_listed_field "${TR_A}" "${TR1_TRASHED}" modificationTime)
TR1_BIN_TRASHED=$(trash_listed_field "${TR_A}" "${TR1_TRASHED}" trashedAt)
[[ "${TR1_BIN_MTIME}" == "${TR1_API_MTIME}" ]] \
  || api_fail "REGRESSION: GET /v3/files/trash reports modificationTime '${TR1_BIN_MTIME}' for a network last modified at '${TR1_API_MTIME}'"
[[ -n "${TR1_BIN_TRASHED}" && "${TR1_BIN_TRASHED}" != "${TR1_API_MTIME}" ]] \
  || api_fail "trash 1: GET /v3/files/trash must report when the entry was trashed in trashedAt (got '${TR1_BIN_TRASHED}', last modified '${TR1_API_MTIME}')"
api_pass "a soft delete records when the network was trashed and leaves its modification time alone; the trash listing reports both"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore as another user — expect 404"
TR_HTTP=$(trash_http POST "${TR_B}" "${BASE_URL}/v3/files/trash/restore" "{\"networks\":[\"${TR1_TRASHED}\"]}")
[[ "${TR_HTTP}" == "404" ]] || api_fail "REGRESSION: another user restored an item from someone else's trash → HTTP ${TR_HTTP} (expected 404)"
trash_expect_state network "${TR1_TRASHED}" root "trash 1: after another user's restore attempt"
api_pass "restore of an item in another user's trash → 404, item untouched"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/trash/${TR1_TRASHED} as another user — expect 404"
TR_HTTP=$(trash_http DELETE "${TR_B}" "${BASE_URL}/v3/files/trash/${TR1_TRASHED}")
[[ "${TR_HTTP}" == "404" ]] || api_fail "REGRESSION: another user purged an item from someone else's trash → HTTP ${TR_HTTP} (expected 404)"
trash_expect_state network "${TR1_TRASHED}" root "trash 1: after another user's purge attempt"
trash_has_files "${TR1_TRASHED}" || api_fail "REGRESSION: another user's purge attempt removed the network's files"
api_pass "purge of an item in another user's trash → 404, row and files untouched"

# A live item, named by an outsider and then by its own owner. Neither may move it.
for TR_WHO in "${TR_B}" "${TR_A}"; do
  CALL_NUM=$((CALL_NUM+1))
  echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore naming a LIVE network (as ${TR_WHO%%:*}) — expect 404"
  TR_HTTP=$(trash_http POST "${TR_WHO}" "${BASE_URL}/v3/files/trash/restore" "{\"networks\":[\"${TR1_LIVE}\"]}")
  [[ "${TR_HTTP}" == "404" ]] || api_fail "restore of a live network as ${TR_WHO%%:*} → HTTP ${TR_HTTP} (expected 404)"
  [[ "$(trash_parent network "${TR1_LIVE}")" == "${TR1_FOLDER}" ]] \
    || api_fail "REGRESSION: restore of a live network moved it out of its folder (parent is now '$(trash_parent network "${TR1_LIVE}")')"
done
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore naming a LIVE folder — expect 404"
TR_HTTP=$(trash_http POST "${TR_B}" "${BASE_URL}/v3/files/trash/restore" "{\"folders\":[\"${TR1_FOLDER}\"]}")
[[ "${TR_HTTP}" == "404" ]] || api_fail "restore of a live folder → HTTP ${TR_HTTP} (expected 404)"
trash_expect_state folder "${TR1_FOLDER}" live "trash 1: after a restore naming a live folder"
api_pass "restore naming a live item → 404, the item stays in its folder"

# One bad id fails the whole request: the valid one must not be restored either.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore with one valid and one invalid id — expect 404"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" \
  "{\"networks\":[\"${TR1_TRASHED}\",\"${TR1_LIVE}\"]}")
[[ "${TR_HTTP}" == "404" ]] || api_fail "restore with one invalid id → HTTP ${TR_HTTP} (expected 404)"
trash_expect_state network "${TR1_TRASHED}" root "trash 1: a rejected restore must restore nothing"
api_pass "a restore naming one invalid id restores nothing"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore by the owner — expect 204"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" "{\"networks\":[\"${TR1_TRASHED}\"]}")
[[ "${TR_HTTP}" == "204" ]] || api_fail "owner's restore → HTTP ${TR_HTTP} (expected 204)"
trash_expect_state network "${TR1_TRASHED}" live "trash 1: after the owner's restore"
api_pass "the owner restores their own trashed network"
[[ "$(trash_mtime network "${TR1_TRASHED}")" == "${TR1_MTIME}" && "$(trash_api_mtime "${TR_A}" "${TR1_TRASHED}")" == "${TR1_API_MTIME}" ]] \
  || api_fail "REGRESSION: a restored network no longer reports the modification time it had before it was trashed (was '${TR1_API_MTIME}', now '$(trash_api_mtime "${TR_A}" "${TR1_TRASHED}")')"
[[ "$(trash_trashed_at network "${TR1_TRASHED}")" == "none" ]] \
  || api_fail "trash 1: a restored network still carries a trashed_at"
api_pass "a restored network keeps the modification time it had before it was trashed"

# ══════════════════════════════════════════════════════════════════════════════
# 2. A trashed folder takes its members with it — and only its members
#
# Layout:   F ── N_member            trashed along with F
#           ├─── N_own               trashed ON ITS OWN, before F
#           ├─── S_member (shortcut)
#           └─── SUB ── N_deep
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: a folder is restored with its members, and items trashed on their own stay behind"

# Names that are searched for later are single alphanumeric tokens, so the query matches exactly
# one document however the search string is tokenized.
TR2_SUB_NAME="${TR_TAG}groupsub"
TR2_DEEP_NAME="${TR_TAG}deepnet"
TR2_F=$(trash_mkfolder "${TR_A}" "${TR_TAG}-group")
TR2_SUB=$(trash_mkfolder "${TR_A}" "${TR2_SUB_NAME}" "${TR2_F}")
TR2_N_MEMBER=$(trash_upload "${TR_A}" "${TR2_F}")
TR2_N_OWN=$(trash_upload "${TR_A}" "${TR2_F}")
TR2_N_DEEP=$(trash_upload "${TR_A}" "${TR2_SUB}")
TR2_S_MEMBER=$(trash_mkshortcut "${TR_A}" "${TR_TAG}-sc" "${TR2_F}" "${TR1_LIVE}")
[[ -n "${TR2_F}" && -n "${TR2_SUB}" && -n "${TR2_N_MEMBER}" && -n "${TR2_N_OWN}" && -n "${TR2_N_DEEP}" && -n "${TR2_S_MEMBER}" ]] \
  || api_fail "trash 2: fixture setup failed"
rn_rename "${TR2_N_DEEP}" "${TR2_DEEP_NAME}"
poll_files_until_present PRIVATE "${TR2_DEEP_NAME}" "${TR2_N_DEEP}" "trash 2: nested network indexed before the delete"
poll_files_until_present PRIVATE "${TR2_SUB_NAME}" "${TR2_SUB}" "trash 2: subfolder indexed before the delete"

# The modification time of everything in the tree, in a fixed order. Neither the forced delete nor
# the restore may change any of them: both used to stamp every row they touched.
tr2_mtimes() {
  local pair
  for pair in "folder:${TR2_F}" "folder:${TR2_SUB}" "network:${TR2_N_MEMBER}" "network:${TR2_N_DEEP}" \
              "shortcut:${TR2_S_MEMBER}" "network:${TR2_N_OWN}"; do
    echo "${pair%%:*} $(trash_mtime "${pair%%:*}" "${pair##*:}")"
  done
}
TR2_MTIMES=$(tr2_mtimes)
[[ "$(echo "${TR2_MTIMES}" | grep -c ' [0-9]')" == "6" ]] || api_fail "trash 2: could not read the modification times of the fixture: ${TR2_MTIMES}"
sleep 1

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/networks/${TR2_N_OWN} — trashed on its own, before its folder"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/networks/${TR2_N_OWN}")
[[ "${TR_HTTP}" =~ ^2 ]] || api_fail "trash 2: soft delete of the network → HTTP ${TR_HTTP}"
TR2_OWN_STAMP=$(trash_trashed_at network "${TR2_N_OWN}")
[[ "${TR2_OWN_STAMP}" != "none" ]] || api_fail "trash 2: the network trashed on its own has no trashed_at"
sleep 1

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/folders/${TR2_F}?force=true — the folder, later"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR2_F}?force=true")
[[ "${TR_HTTP}" =~ ^2 ]] || api_fail "trash 2: forced folder delete → HTTP ${TR_HTTP}"
trash_expect_state folder   "${TR2_F}"        root   "trash 2: the folder the user deleted"
trash_expect_state folder   "${TR2_SUB}"      member "trash 2: a subfolder swept along"
trash_expect_state network  "${TR2_N_MEMBER}" member "trash 2: a network swept along"
trash_expect_state network  "${TR2_N_DEEP}"   member "trash 2: a network two levels down"
trash_expect_state shortcut "${TR2_S_MEMBER}" member "trash 2: a shortcut swept along"
trash_expect_state network  "${TR2_N_OWN}"    root   "trash 2: the network trashed on its own keeps its own entry"
# The folder delete must not touch a row that was already in the trash. It used to re-stamp it.
[[ "$(trash_trashed_at network "${TR2_N_OWN}")" == "${TR2_OWN_STAMP}" ]] \
  || api_fail "REGRESSION: the forced folder delete re-stamped a network that was already in the trash"
# Only the folder the user deleted has a trash time. Members have none: they expire with it.
[[ "$(trash_trashed_at folder "${TR2_F}")" != "none" ]] || api_fail "trash 2: the trashed folder has no trashed_at"
for TR_PAIR in "folder:${TR2_SUB}" "network:${TR2_N_MEMBER}" "network:${TR2_N_DEEP}" "shortcut:${TR2_S_MEMBER}"; do
  [[ "$(trash_trashed_at "${TR_PAIR%%:*}" "${TR_PAIR##*:}")" == "none" ]] \
    || api_fail "trash 2: member ${TR_PAIR} carries a trashed_at; only a trash root may"
done
[[ "$(tr2_mtimes)" == "${TR2_MTIMES}" ]] \
  || api_fail "REGRESSION: moving a folder to the trash changed the modification time of the folder or its contents. Before: ${TR2_MTIMES} After: $(tr2_mtimes)"
poll_files_until_absent PRIVATE "${TR2_DEEP_NAME}" "${TR2_N_DEEP}" "trash 2: nested network de-indexed by the folder delete"
poll_files_until_absent PRIVATE "${TR2_SUB_NAME}" "${TR2_SUB}" "trash 2: subfolder de-indexed by the folder delete"
api_pass "forced delete: the folder is the trash root, live contents become members, the earlier-trashed network is left alone"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: GET /v3/files/trash — lists roots only"
TR_BODY=$(curl -s -u "${TR_A}" "${BASE_URL}/v3/files/trash")
echo "${TR_BODY}" | grep -q "${TR2_F}"     || api_fail "trash 2: the deleted folder is not listed in the trash"
echo "${TR_BODY}" | grep -q "${TR2_N_OWN}" || api_fail "trash 2: the separately trashed network is not listed in the trash"
for TR_ID in "${TR2_SUB}" "${TR2_N_MEMBER}" "${TR2_N_DEEP}" "${TR2_S_MEMBER}"; do
  echo "${TR_BODY}" | grep -q "${TR_ID}" && api_fail "trash 2: member ${TR_ID} is listed in the trash; only roots may be"
done
api_pass "GET /v3/files/trash lists the folder and the separately trashed network, not the members"

# A member cannot be restored or purged on its own: it is not an entry in anyone's bin.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore naming a member — expect 404"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" "{\"networks\":[\"${TR2_N_DEEP}\"]}")
[[ "${TR_HTTP}" == "404" ]] || api_fail "restore of a member → HTTP ${TR_HTTP} (expected 404)"
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/trash/{member} — expect 404"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/trash/${TR2_N_DEEP}")
[[ "${TR_HTTP}" == "404" ]] || api_fail "purge of a member → HTTP ${TR_HTTP} (expected 404)"
trash_expect_state network "${TR2_N_DEEP}" member "trash 2: a member named directly is untouched"
api_pass "a member of a trashed folder cannot be restored or purged on its own → 404"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore {folders:[F]} — expect 204"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" "{\"folders\":[\"${TR2_F}\"]}")
[[ "${TR_HTTP}" == "204" ]] || api_fail "restore of the folder → HTTP ${TR_HTTP} (expected 204)"
trash_expect_state folder   "${TR2_F}"        live "trash 2: the restored folder"
trash_expect_state folder   "${TR2_SUB}"      live "trash 2: its subfolder"
trash_expect_state network  "${TR2_N_MEMBER}" live "trash 2: its network"
trash_expect_state network  "${TR2_N_DEEP}"   live "trash 2: its nested network"
trash_expect_state shortcut "${TR2_S_MEMBER}" live "trash 2: its shortcut"
[[ "$(trash_parent network "${TR2_N_DEEP}")" == "${TR2_SUB}" ]] || api_fail "trash 2: a restored member changed folder"
# Deletion intent: the network trashed on its own is NOT brought back with the folder.
trash_expect_state network  "${TR2_N_OWN}"    root "trash 2: the separately trashed network must stay in the trash"
api_pass "restoring the folder restores every member in place and leaves the separately trashed network in the trash"
[[ "$(tr2_mtimes)" == "${TR2_MTIMES}" ]] \
  || api_fail "REGRESSION: restoring a folder changed the modification time of the folder or its contents. Before: ${TR2_MTIMES} After: $(tr2_mtimes)"
[[ "$(trash_trashed_at folder "${TR2_F}")" == "none" ]] || api_fail "trash 2: a restored folder still carries a trashed_at"
api_pass "a folder and everything in it come back from the trash with their modification times unchanged"

# Search. Trashing the folder removed the search documents of everything inside it; restore used to
# re-index only the id named in the request, so the contents came back to the database and never to
# search.
poll_files_until_present PRIVATE "${TR2_DEEP_NAME}" "${TR2_N_DEEP}" "REGRESSION: a network nested in a restored folder never came back to search"
poll_files_until_present PRIVATE "${TR2_SUB_NAME}" "${TR2_SUB}" "REGRESSION: a subfolder of a restored folder never came back to search"
api_pass "the members of a restored folder are searchable again"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore {networks:[N_own]} — back into its folder"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" "{\"networks\":[\"${TR2_N_OWN}\"]}")
[[ "${TR_HTTP}" == "204" ]] || api_fail "restore of the separately trashed network → HTTP ${TR_HTTP}"
[[ "$(trash_parent network "${TR2_N_OWN}")" == "${TR2_F}" ]] \
  || api_fail "trash 2: a network restored while its folder is live must go back into it"
api_pass "the separately trashed network is restored into its original, now live, folder"

# Order independence. Trash the same pair again and restore both in one request, naming the network
# FIRST. Its folder is in the same request, so it must go back inside rather than to home — which
# is where it went when placement was decided item by item, before the folder had been restored.
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/networks/${TR2_N_OWN}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR2_F}?force=true"
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore {networks:[N_own], folders:[F]} in one request"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" \
  "{\"networks\":[\"${TR2_N_OWN}\"],\"folders\":[\"${TR2_F}\"]}")
[[ "${TR_HTTP}" == "204" ]] || api_fail "combined restore → HTTP ${TR_HTTP} (expected 204)"
[[ "$(trash_parent network "${TR2_N_OWN}")" == "${TR2_F}" ]] \
  || api_fail "trash 2: restored together with its folder, the network must end up inside it (parent is '$(trash_parent network "${TR2_N_OWN}")')"
trash_expect_state network "${TR2_N_DEEP}" live "trash 2: members after the combined restore"
api_pass "restoring a folder and an item trashed inside it in one request puts the item back inside"

# ══════════════════════════════════════════════════════════════════════════════
# 3. Purging a folder: its members go, what is not its member is moved out
#
# Layout:   P ── N_member                    purged with P, files and all
#           ├─── N_own, SUB_own, S_own       each trashed ON ITS OWN before P
#
# Purging P used to fail on the parent foreign key of SUB_own and S_own, and left N_own pointing at a
# folder that no longer existed. It also never removed a purged network's files from disk.
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: purging a folder removes its members and their files, and moves out what was trashed on its own"

TR3_P=$(trash_mkfolder "${TR_A}" "${TR_TAG}-purge")
TR3_N_MEMBER=$(trash_upload "${TR_A}" "${TR3_P}")
TR3_N_OWN=$(trash_upload "${TR_A}" "${TR3_P}")
TR3_SUB_OWN=$(trash_mkfolder "${TR_A}" "${TR_TAG}-purge-sub" "${TR3_P}")
TR3_S_OWN=$(trash_mkshortcut "${TR_A}" "${TR_TAG}-purge-sc" "${TR3_P}" "${TR1_LIVE}")
[[ -n "${TR3_P}" && -n "${TR3_N_MEMBER}" && -n "${TR3_N_OWN}" && -n "${TR3_SUB_OWN}" && -n "${TR3_S_OWN}" ]] \
  || api_fail "trash 3: fixture setup failed"
trash_has_files "${TR3_N_MEMBER}" || api_fail "trash 3: the member network has no data directory to begin with"

trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/networks/${TR3_N_OWN}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR3_SUB_OWN}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/shortcuts/${TR3_S_OWN}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR3_P}?force=true"
trash_expect_state folder   "${TR3_P}"       root "trash 3: setup"
trash_expect_state network  "${TR3_N_OWN}"   root "trash 3: setup"
trash_expect_state folder   "${TR3_SUB_OWN}" root "trash 3: setup"
trash_expect_state shortcut "${TR3_S_OWN}"   root "trash 3: setup"
trash_expect_state network  "${TR3_N_MEMBER}" member "trash 3: setup"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/trash/${TR3_P} — expect 204"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/trash/${TR3_P}")
[[ "${TR_HTTP}" == "204" ]] \
  || api_fail "REGRESSION: purging a folder that holds separately trashed items → HTTP ${TR_HTTP} (expected 204; it used to fail on the parent foreign key)"
trash_expect_state folder  "${TR3_P}"        gone "trash 3: the purged folder"
trash_expect_state network "${TR3_N_MEMBER}" gone "trash 3: its member network"
trash_has_files "${TR3_N_MEMBER}" \
  && api_fail "REGRESSION: the files of a purged network are still on disk"
api_pass "purging the folder removes it, its member network, and that network's files"

for TR_PAIR in "network:${TR3_N_OWN}" "folder:${TR3_SUB_OWN}" "shortcut:${TR3_S_OWN}"; do
  trash_expect_state "${TR_PAIR%%:*}" "${TR_PAIR##*:}" root "trash 3: an item trashed on its own must survive the purge of its folder"
  [[ "$(trash_parent "${TR_PAIR%%:*}" "${TR_PAIR##*:}")" == "home" ]] \
    || api_fail "trash 3: ${TR_PAIR%%:*} ${TR_PAIR##*:} still points at the purged folder"
done
trash_has_files "${TR3_N_OWN}" || api_fail "trash 3: the surviving network lost its files"
api_pass "items trashed on their own survive, still in the trash, moved to home"

# ══════════════════════════════════════════════════════════════════════════════
# 4. A network deleted through the v2 API is not in the bin
#
# DELETE /v2/network/{id} soft-deletes the row and removes the files. That leaves the row looking
# exactly like a member of a trashed folder — deleted, not a root — so while it stayed parented in
# its folder, trashing and restoring that folder brought it back to life with no files behind it.
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: a v2-deleted network is detached from its folder and never restored or purged with it"

TR4_F=$(trash_mkfolder "${TR_A}" "${TR_TAG}-v2")
TR4_N=$(trash_upload "${TR_A}" "${TR4_F}")
[[ -n "${TR4_F}" && -n "${TR4_N}" ]] || api_fail "trash 4: fixture setup failed"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v2/network/${TR4_N}"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v2/network/${TR4_N}")
[[ "${TR_HTTP}" =~ ^2 ]] || api_fail "trash 4: v2 delete → HTTP ${TR_HTTP}"
trash_expect_state network "${TR4_N}" member "trash 4: a v2-deleted network is deleted but not a trash root"
[[ "$(trash_parent network "${TR4_N}")" == "home" ]] \
  || api_fail "REGRESSION: a v2-deleted network is still parented in its folder; restoring the folder would resurrect it"
trash_listed "${TR_A}" "${TR4_N}" && api_fail "trash 4: a v2-deleted network is listed in the trash"
api_pass "DELETE /v2/network detaches the network from its folder and keeps it out of the trash"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: force-delete then restore the folder it was in"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR4_F}?force=true"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" "{\"folders\":[\"${TR4_F}\"]}")
[[ "${TR_HTTP}" == "204" ]] || api_fail "trash 4: restore of the folder → HTTP ${TR_HTTP}"
trash_expect_state folder  "${TR4_F}" live   "trash 4: the restored folder"
trash_expect_state network "${TR4_N}" member "REGRESSION: restoring a folder resurrected a network deleted through the v2 API"
api_pass "restoring the folder does not bring the v2-deleted network back"

# ══════════════════════════════════════════════════════════════════════════════
# 5. A forced delete does not take other people's networks with it
#
# Only a network's owner can delete it. Forcing the delete of a folder was the one way around that:
# it swept up every network inside, whoever owned it. The collaborator's network vanished with no
# entry in their own trash, and the folder's owner could then purge it for good.
#
# Shortcuts and subfolders are different — a shortcut is a pointer, a subfolder holds nothing of its
# own — so they do not block the delete and are swept along.
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: a forced delete is refused while the folder holds another user's network"

TR5_F=$(trash_mkfolder "${TR_A}" "${TR_TAG}-shared")
[[ -n "${TR5_F}" ]] || api_fail "trash 5: could not create the shared folder"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/sharing/members" \
  "{\"files\":{\"${TR5_F}\":\"FOLDER\"},\"members\":{\"${TR_UID_B}\":\"WRITE\"}}")
[[ "${TR_HTTP}" =~ ^2 ]] || api_fail "trash 5: granting WRITE on the folder → HTTP ${TR_HTTP}"

TR5_N_THEIRS=$(trash_upload "${TR_B}" "${TR5_F}")
TR5_SUB_NAME="${TR_TAG}sharedsub"
TR5_SUB_THEIRS=$(trash_mkfolder "${TR_B}" "${TR5_SUB_NAME}" "${TR5_F}")
[[ -n "${TR5_N_THEIRS}" && -n "${TR5_SUB_THEIRS}" ]] || api_fail "trash 5: the collaborator could not add to the shared folder"
TR5_S_THEIRS=$(trash_mkshortcut "${TR_B}" "${TR_TAG}-shared-sc" "${TR5_F}" "${TR5_N_THEIRS}")
[[ -n "${TR5_S_THEIRS}" ]] || api_fail "trash 5: the collaborator could not add a shortcut to the shared folder"

for TR_QUERY in "force=true" "force=true&permanent=true"; do
  CALL_NUM=$((CALL_NUM+1))
  echo "  API call ${CALL_NUM}: DELETE /v3/files/folders/${TR5_F}?${TR_QUERY} by the folder owner — expect 403"
  TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR5_F}?${TR_QUERY}")
  [[ "${TR_HTTP}" == "403" ]] \
    || api_fail "REGRESSION: a forced delete (${TR_QUERY}) of a folder holding another user's network → HTTP ${TR_HTTP} (expected 403)"
  trash_expect_state folder   "${TR5_F}"         live "trash 5: a refused delete (${TR_QUERY}) must change nothing"
  trash_expect_state network  "${TR5_N_THEIRS}"  live "trash 5: a refused delete (${TR_QUERY}) must change nothing"
  trash_expect_state folder   "${TR5_SUB_THEIRS}" live "trash 5: a refused delete (${TR_QUERY}) must change nothing"
  trash_expect_state shortcut "${TR5_S_THEIRS}"  live "trash 5: a refused delete (${TR_QUERY}) must change nothing"
done
api_pass "forced delete of a folder holding another user's network → 403, nothing deleted"

# The collaborator takes their network back. What remains of theirs is a shortcut to it and an empty
# subfolder, and neither blocks the delete.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/batch/networks/move — the collaborator moves their network to their home"
TR_HTTP=$(trash_http POST "${TR_B}" "${BASE_URL}/v3/batch/networks/move" "{\"networks\":[\"${TR5_N_THEIRS}\"]}")
[[ "${TR_HTTP}" =~ ^2 ]] || api_fail "trash 5: the collaborator could not move their network out → HTTP ${TR_HTTP}"
[[ "$(trash_parent network "${TR5_N_THEIRS}")" == "home" ]] || api_fail "trash 5: the network did not move to home"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/folders/${TR5_F}?force=true — now holding only their shortcut and subfolder — expect 204"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR5_F}?force=true")
[[ "${TR_HTTP}" == "204" ]] \
  || api_fail "a forced delete of a folder holding only another user's shortcut and subfolder → HTTP ${TR_HTTP} (expected 204)"
trash_expect_state folder   "${TR5_F}"          root   "trash 5: the deleted folder"
trash_expect_state shortcut "${TR5_S_THEIRS}"   member "trash 5: the collaborator's shortcut is swept along"
trash_expect_state folder   "${TR5_SUB_THEIRS}" member "trash 5: the collaborator's subfolder is swept along"
trash_expect_state network  "${TR5_N_THEIRS}"   live   "trash 5: the network the shortcut points at is untouched"
trash_listed "${TR_B}" "${TR5_S_THEIRS}" && api_fail "trash 5: a swept shortcut is listed in its owner's trash; it belongs to the folder's entry"
api_pass "shortcuts and subfolders owned by others do not block the delete; they go to the trash with the folder"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/files/trash/restore {folders:[F]} — the collaborator's items come back with it"
TR_HTTP=$(trash_http POST "${TR_A}" "${BASE_URL}/v3/files/trash/restore" "{\"folders\":[\"${TR5_F}\"]}")
[[ "${TR_HTTP}" == "204" ]] || api_fail "trash 5: restore of the shared folder → HTTP ${TR_HTTP}"
trash_expect_state shortcut "${TR5_S_THEIRS}"   live "trash 5: the collaborator's shortcut after the restore"
trash_expect_state folder   "${TR5_SUB_THEIRS}" live "trash 5: the collaborator's subfolder after the restore"
# Re-indexed as its own owner, not as the user who ran the restore: the collaborator must find it.
TR_ELAPSED=0
until curl -s -X POST -u "${TR_B}" -H "Content-Type: application/json" -d "{\"searchString\":\"${TR5_SUB_NAME}\"}" \
        "${BASE_URL}/v3/search/files?start=0&size=25" | grep -q "${TR5_SUB_THEIRS}"; do
  if [[ ${TR_ELAPSED} -ge ${LOAD_TIMEOUT} ]]; then
    api_fail "trash 5: the collaborator's subfolder did not come back to their search after the folder's owner restored it"
    break
  fi
  sleep 3; TR_ELAPSED=$((TR_ELAPSED + 3))
done
api_pass "restoring the folder restores the collaborator's items and re-indexes them for their owner"

# A read-only network cannot be deleted directly, and one with a DOI is read-only for good, so a forced
# delete of the folder must not remove either.
TR5_RO_F=$(trash_mkfolder "${TR_A}" "${TR_TAG}-protected")
[[ -n "${TR5_RO_F}" ]] || api_fail "trash 5: could not create the folder for the read-only networks"
TR5_RO_N=$(trash_upload "${TR_A}" "${TR5_RO_F}")
TR5_DOI_N=$(trash_upload "${TR_A}" "${TR5_RO_F}")
[[ -n "${TR5_RO_N}" && -n "${TR5_DOI_N}" ]] || api_fail "trash 5: could not upload the networks to protect"

trash5_expect_refused() {
  local query http
  for query in "force=true" "force=true&permanent=true"; do
    CALL_NUM=$((CALL_NUM+1))
    echo "  API call ${CALL_NUM}: DELETE /v3/files/folders/${TR5_RO_F}?${query} — holds $1, expect 403"
    http=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR5_RO_F}?${query}")
    [[ "${http}" == "403" ]] \
      || api_fail "REGRESSION: a forced delete (${query}) of a folder holding $1 → HTTP ${http} (expected 403)"
    trash_expect_state folder  "${TR5_RO_F}"  live "trash 5: a refused delete (${query}) must change nothing"
    trash_expect_state network "${TR5_RO_N}"  live "trash 5: a refused delete (${query}) must change nothing"
    trash_expect_state network "${TR5_DOI_N}" live "trash 5: a refused delete (${query}) must change nothing"
  done
}

trash_ok PUT "${TR_A}" "${BASE_URL}/v2/network/${TR5_RO_N}/systemproperty" '{"readOnly":true}'
trash5_expect_refused "a read-only network"
trash_ok PUT "${TR_A}" "${BASE_URL}/v2/network/${TR5_RO_N}/systemproperty" '{"readOnly":false}'

psql_ndex "UPDATE network SET readonly = true, ndexdoi = '10.18119/ndex-it-245' WHERE \\\"UUID\\\" = '${TR5_DOI_N}'" >/dev/null
trash5_expect_refused "a network with a DOI"
psql_ndex "UPDATE network SET readonly = false, ndexdoi = NULL WHERE \\\"UUID\\\" = '${TR5_DOI_N}'" >/dev/null
api_pass "forced delete of a folder holding a read-only network or one with a DOI → 403, nothing deleted"

trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR5_RO_F}?force=true&permanent=true"
trash_expect_state network "${TR5_RO_N}" gone "trash 5: the network is deleted with the folder once it is no longer read-only"
api_pass "the folder can be deleted once no network in it is read-only"

# ══════════════════════════════════════════════════════════════════════════════
# 6. A permanent forced delete: files go with the rows, trashed items are moved out
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: a permanent forced delete removes network files and spares what was already in the trash"

TR6_F=$(trash_mkfolder "${TR_A}" "${TR_TAG}-permanent")
TR6_N_LIVE=$(trash_upload "${TR_A}" "${TR6_F}")
TR6_N_TRASHED=$(trash_upload "${TR_A}" "${TR6_F}")
TR6_SUB_TRASHED=$(trash_mkfolder "${TR_A}" "${TR_TAG}-permanent-sub" "${TR6_F}")
[[ -n "${TR6_F}" && -n "${TR6_N_LIVE}" && -n "${TR6_N_TRASHED}" && -n "${TR6_SUB_TRASHED}" ]] \
  || api_fail "trash 6: fixture setup failed"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/networks/${TR6_N_TRASHED}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR6_SUB_TRASHED}"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/folders/${TR6_F}?force=true&permanent=true — expect 204"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR6_F}?force=true&permanent=true")
[[ "${TR_HTTP}" == "204" ]] \
  || api_fail "REGRESSION: a permanent forced delete of a folder holding a trashed subfolder → HTTP ${TR_HTTP} (expected 204; it used to fail on the parent foreign key)"
trash_expect_state folder  "${TR6_F}"      gone "trash 6: the permanently deleted folder"
trash_expect_state network "${TR6_N_LIVE}" gone "trash 6: its live network"
trash_has_files "${TR6_N_LIVE}" && api_fail "REGRESSION: the files of a permanently deleted network are still on disk"
trash_expect_state network "${TR6_N_TRASHED}"   root "trash 6: a network already in the trash is not deleted with the folder"
trash_expect_state folder  "${TR6_SUB_TRASHED}" root "trash 6: a subfolder already in the trash is not deleted with the folder"
[[ "$(trash_parent network "${TR6_N_TRASHED}")" == "home" && "$(trash_parent folder "${TR6_SUB_TRASHED}")" == "home" ]] \
  || api_fail "trash 6: an item spared by the delete still points at the deleted folder"
api_pass "permanent forced delete removes the folder, its live network and that network's files; trashed items move to home"

# ══════════════════════════════════════════════════════════════════════════════
# 7. Emptying the bin purges the bin — every root with its members, and nothing else
#
# It used to delete every row of the caller's with is_deleted = true. That also destroyed rows that
# are soft-deleted without being in the bin, such as the v2-deleted network from scenario 4.
# ══════════════════════════════════════════════════════════════════════════════
step "Trash: emptying the bin purges trash roots with their members and leaves everything else"

# In the bin at this point, among others: the three survivors of scenario 3 and the two of scenario
# 6. Add one more group so the purge of a folder with a member is exercised through this path too.
TR7_F=$(trash_mkfolder "${TR_A}" "${TR_TAG}-empty")
TR7_N=$(trash_upload "${TR_A}" "${TR7_F}")
[[ -n "${TR7_F}" && -n "${TR7_N}" ]] || api_fail "trash 7: fixture setup failed"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${TR7_F}?force=true"
trash_expect_state network "${TR7_N}" member "trash 7: setup"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: DELETE /v3/files/trash — expect 204"
TR_HTTP=$(trash_http DELETE "${TR_A}" "${BASE_URL}/v3/files/trash")
[[ "${TR_HTTP}" == "204" ]] || api_fail "emptying the trash → HTTP ${TR_HTTP} (expected 204)"

for TR_PAIR in "folder:${TR7_F}" "network:${TR7_N}" "network:${TR3_N_OWN}" "folder:${TR3_SUB_OWN}" \
               "shortcut:${TR3_S_OWN}" "network:${TR6_N_TRASHED}" "folder:${TR6_SUB_TRASHED}"; do
  trash_expect_state "${TR_PAIR%%:*}" "${TR_PAIR##*:}" gone "trash 7: emptying the bin must purge every root and member"
done
for TR_ID in "${TR7_N}" "${TR3_N_OWN}" "${TR6_N_TRASHED}"; do
  trash_has_files "${TR_ID}" && api_fail "REGRESSION: emptying the trash left the files of network ${TR_ID} on disk"
done
TR_BODY=$(curl -s -u "${TR_A}" "${BASE_URL}/v3/files/trash")
[[ "${TR_BODY}" == "[]" ]] || api_fail "trash 7: the trash is not empty after emptying it. Body: ${TR_BODY:0:300}"
api_pass "emptying the trash removes every root, its members and their files"

trash_expect_state network "${TR4_N}" member "REGRESSION: emptying the trash destroyed a network that was deleted through the v2 API and is not in the bin"
trash_expect_state network "${TR1_LIVE}" live "trash 7: a live network must be untouched"
trash_expect_state folder  "${TR2_F}"    live "trash 7: a live folder must be untouched"
# The other user's trash is theirs alone.
TR7_B_N=$(trash_upload "${TR_B}")
[[ -n "${TR7_B_N}" ]] || api_fail "trash 7: fixture setup failed"
trash_ok DELETE "${TR_B}" "${BASE_URL}/v3/networks/${TR7_B_N}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/trash"
trash_expect_state network "${TR7_B_N}" root "trash 7: emptying one user's trash must not touch another user's"
api_pass "emptying the trash leaves v2-deleted networks, live items and other users' trash alone"

# ══════════════════════════════════════════════════════════════════════════════
# 8. Retention: the scheduled sweep permanently deletes what has been in the trash too long
#
# POST /v3/admin/trash/purge-expired deletes other users' data, so who may call it and what it does
# without an explicit instruction matter as much as the deletion itself. The server never runs it on
# its own; a scheduler does, through docker/scripts/purge-expired-trash.sh, which is exercised here
# exactly as cron would run it: inside the container.
#
# Layout, all in the trash:
#   OLD ── N_old_member          folder trashed 40 days ago: goes, with its member and its files
#   └───── N_inside_recent       trashed on its own, recently: survives, moved to home
#   N_other_old                  the OTHER user's network, trashed 40 days ago: goes too
#   N_recent                     trashed just now, last MODIFIED 40 days ago: stays
#
# Age is the time in the trash (trashed_at), not the time since the content last changed. The two
# expired entries above were modified minutes ago; N_recent was modified long ago and trashed now. A
# sweep that read modification_time would get all three wrong.
# ══════════════════════════════════════════════════════════════════════════════
step "Trash retention: the sweep deletes expired trash, only with the admin key on the server, only when told to"

RT_URL="http://127.0.0.1:8080/v3/admin/trash/purge-expired"
# The admin key is the system password from ndex.properties, base64 encoded.
RT_SYS_PASS=$(docker exec "${CONTAINER_NAME}" bash -c "grep -m1 '^NdexSystemUserPassword=' /apps/ndex/config/ndex.properties | cut -d= -f2-" | tr -d '\r\n')
[[ -n "${RT_SYS_PASS}" ]] || api_fail "retention: could not read the system password from the container's ndex.properties"
RT_KEY=$(printf '%s' "${RT_SYS_PASS}" | base64 | tr -d '\n')

# rt_call <admin-key-or-empty> <query> [extra curl args] → "<http status> <body>". The call is made
# from INSIDE the container, directly to the server: that is where a scheduled job runs, and the only
# place ALLOWED_ADMIN_HOSTS=localhost accepts.
rt_call() {
  local key="$1" query="$2" extra="${3:-}" keyarg=""
  if [[ -n "${key}" ]]; then keyarg="-H 'NDEx-Admin-Key: ${key}'"; fi
  docker exec "${CONTAINER_NAME}" bash -c \
    "curl -s -X POST ${keyarg} ${extra} -w '\n%{http_code}' '${RT_URL}${query}'" | awk '{a[NR]=$0} END{printf "%s ", a[NR]; for(i=1;i<NR;i++) printf "%s", a[i]; print ""}'
}
# rt_backdate <table> <uuid> — as if it had been trashed 40 days ago
rt_backdate() {
  psql_ndex "UPDATE $1 SET trashed_at = now() - interval '40 days' WHERE \\\"UUID\\\"='$2'" >/dev/null
}

RT_OLD=$(trash_mkfolder "${TR_A}" "${TR_TAG}-retention")
RT_N_OLD_MEMBER=$(trash_upload "${TR_A}" "${RT_OLD}")
RT_N_INSIDE_RECENT=$(trash_upload "${TR_A}" "${RT_OLD}")
RT_N_OTHER_OLD=$(trash_upload "${TR_B}")
RT_N_RECENT=$(trash_upload "${TR_A}")
[[ -n "${RT_OLD}" && -n "${RT_N_OLD_MEMBER}" && -n "${RT_N_INSIDE_RECENT}" && -n "${RT_N_OTHER_OLD}" && -n "${RT_N_RECENT}" ]] \
  || api_fail "retention: fixture setup failed"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/networks/${RT_N_INSIDE_RECENT}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/files/folders/${RT_OLD}?force=true"
trash_ok DELETE "${TR_B}" "${BASE_URL}/v3/networks/${RT_N_OTHER_OLD}"
trash_ok DELETE "${TR_A}" "${BASE_URL}/v3/networks/${RT_N_RECENT}"
rt_backdate folder  "${RT_OLD}"
rt_backdate network "${RT_N_OTHER_OLD}"
psql_ndex "UPDATE network SET modification_time = now() - interval '40 days' WHERE \\\"UUID\\\"='${RT_N_RECENT}'" >/dev/null

rt_expect_untouched() { # <why>
  trash_expect_state folder  "${RT_OLD}"          root   "retention ($1): the expired folder"
  trash_expect_state network "${RT_N_OLD_MEMBER}" member "retention ($1): its member"
  trash_expect_state network "${RT_N_OTHER_OLD}"  root   "retention ($1): the other user's expired network"
}

# ── who may run it ────────────────────────────────────────────────────────────
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: POST /v3/admin/trash/purge-expired?dryRun=false without the admin key — expect 401"
RT_RESP=$(rt_call "" "?dryRun=false")
[[ "${RT_RESP%% *}" == "401" ]] || api_fail "retention without the admin key → HTTP ${RT_RESP%% *} (expected 401)"
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: the same with a wrong key — expect 401"
RT_RESP=$(rt_call "bm90LXRoZS1rZXk=" "?dryRun=false")
[[ "${RT_RESP%% *}" == "401" ]] || api_fail "retention with a wrong admin key → HTTP ${RT_RESP%% *} (expected 401). ${RT_RESP:0:300}"
# Signing in is not what authorizes this call: an ordinary user's credentials do not stand in for the key.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: the same signed in as an ordinary user, no key — expect 401"
RT_RESP=$(rt_call "" "?dryRun=false" "-u '${TR_A}'")
[[ "${RT_RESP%% *}" == "401" ]] || api_fail "retention as a signed-in user without the key → HTTP ${RT_RESP%% *} (expected 401). ${RT_RESP:0:300}"
rt_expect_untouched "calls without a valid key"
api_pass "retention is refused without the admin key, with a wrong key, and for a signed-in user without it (401); nothing deleted"

# A request the web proxy passed on is never local, even though behind a proxy on the same machine
# it arrives from the loopback address. The proxy marks what it forwards with X-Forwarded-For.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: the right key on a request marked as forwarded by a proxy — expect 403"
RT_RESP=$(rt_call "${RT_KEY}" "?dryRun=false" "-H 'X-Forwarded-For: 203.0.113.9'")
[[ "${RT_RESP%% *}" == "403" ]] || api_fail "retention through a proxy → HTTP ${RT_RESP%% *} (expected 403). ${RT_RESP:0:300}"
rt_expect_untouched "a proxied call"
api_pass "the right key on a request forwarded by a proxy is refused (403); nothing deleted"

# The right key from outside the allowed hosts. A request from this machine reaches the container
# through its published port and so does not arrive from the container's loopback address. Some
# container runtimes present it as loopback anyway; then there is no disallowed host to test from.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: the right key from outside the container — expect 403"
RT_HTTP=$(curl -s -o /dev/null -w "%{http_code}" -X POST -H "NDEx-Admin-Key: ${RT_KEY}" \
  "${BASE_URL}/v3/admin/trash/purge-expired")
if [[ "${RT_HTTP}" == "403" ]]; then
  api_pass "the right key is refused from a host that is not in ALLOWED_ADMIN_HOSTS (403)"
elif [[ "${RT_HTTP}" == "200" ]]; then
  echo -e "  ${CYAN}— skipped: this container runtime presents host connections as loopback${NC}"
else
  api_fail "retention with the right key from outside the container → HTTP ${RT_HTTP} (expected 403)"
fi

# ── it deletes only when told to, and never early ─────────────────────────────
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: the right key on the server, no parameters — a dry run by default"
RT_RESP=$(rt_call "${RT_KEY}" "")
[[ "${RT_RESP%% *}" == "200" ]] || api_fail "retention dry run → HTTP ${RT_RESP%% *} (expected 200). ${RT_RESP:0:300}"
echo "${RT_RESP}" | grep -q '"dryRun":true'        || api_fail "retention without dryRun=false was not a dry run. ${RT_RESP:0:300}"
echo "${RT_RESP}" | grep -q '"wouldPurgeRoots":2[,}]'  || api_fail "the dry run should report exactly the 2 expired entries. ${RT_RESP:0:300}"
rt_expect_untouched "dry run"
api_pass "without dryRun=false the sweep reports 2 expired entries and deletes nothing"

for RT_BAD in "?dryRun=flase" "?dryRun=false&olderThanDays=3" "?dryRun=false&limit=0"; do
  CALL_NUM=$((CALL_NUM+1))
  echo "  API call ${CALL_NUM}: POST /v3/admin/trash/purge-expired${RT_BAD} — expect 400"
  RT_RESP=$(rt_call "${RT_KEY}" "${RT_BAD}")
  [[ "${RT_RESP%% *}" == "400" ]] || api_fail "retention ${RT_BAD} → HTTP ${RT_RESP%% *} (expected 400). ${RT_RESP:0:300}"
done
rt_expect_untouched "rejected parameters"
api_pass "a misspelled dryRun, a window shorter than TrashRetentionDays, and a zero limit are refused (400); nothing deleted"

# ── the shipped script, run the way cron runs it ──────────────────────────────
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: purge-expired-trash.sh --dry-run (inside the container)"
RT_OUT=$(docker exec "${CONTAINER_NAME}" purge-expired-trash.sh --dry-run 2>&1) \
  || api_fail "purge-expired-trash.sh --dry-run exited non-zero. Output: ${RT_OUT:0:400}"
echo "${RT_OUT}" | grep -q 'HTTP 200' && echo "${RT_OUT}" | grep -q '"dryRun":true' \
  || api_fail "purge-expired-trash.sh --dry-run did not report a dry run. Output: ${RT_OUT:0:400}"
rt_expect_untouched "script dry run"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: purge-expired-trash.sh --older-than-days 3 — the server refuses, the script must fail"
if RT_OUT=$(docker exec "${CONTAINER_NAME}" purge-expired-trash.sh --older-than-days 3 2>&1); then
  api_fail "purge-expired-trash.sh exited 0 although the server refused the call. Output: ${RT_OUT:0:400}"
fi
rt_expect_untouched "script refused by the server"
api_pass "the script reports a dry run, and exits non-zero when the server refuses the call"

CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: purge-expired-trash.sh — the real sweep"
RT_OUT=$(docker exec "${CONTAINER_NAME}" purge-expired-trash.sh 2>&1) \
  || api_fail "purge-expired-trash.sh exited non-zero. Output: ${RT_OUT:0:500}"
echo "${RT_OUT}" | grep -q '"purgedRoots":2[,}]' && echo "${RT_OUT}" | grep -q '"failedRoots":0[,}]' \
  && echo "${RT_OUT}" | grep -q '"remainingExpiredRoots":0[,}]' \
  || api_fail "the sweep should purge exactly the 2 expired entries with none failed or remaining. Output: ${RT_OUT:0:500}"

trash_expect_state folder  "${RT_OLD}"          gone "retention: the folder trashed 40 days ago"
trash_expect_state network "${RT_N_OLD_MEMBER}" gone "retention: its member network"
trash_expect_state network "${RT_N_OTHER_OLD}"  gone "retention: the other user's network trashed 40 days ago"
for RT_ID in "${RT_N_OLD_MEMBER}" "${RT_N_OTHER_OLD}"; do
  trash_has_files "${RT_ID}" && api_fail "retention left the files of purged network ${RT_ID} on disk"
done
api_pass "the sweep purges expired trash of every user, with its members and their files"

trash_expect_state network "${RT_N_RECENT}" root "retention: a network trashed just now must stay, however long ago it was last modified"
trash_expect_state network "${RT_N_INSIDE_RECENT}" root "retention: a recently trashed network inside an expired folder must stay"
[[ "$(trash_parent network "${RT_N_INSIDE_RECENT}")" == "home" ]] \
  || api_fail "retention: the surviving network still points at the purged folder"
trash_has_files "${RT_N_INSIDE_RECENT}" || api_fail "retention: the surviving network lost its files"
trash_expect_state network "${TR4_N}"    member "retention: a network deleted through the v2 API is not in the bin and must be left alone"
trash_expect_state network "${TR1_LIVE}" live   "retention: a live network must be untouched"
api_pass "recent trash, a recently trashed item inside an expired folder, v2-deleted networks and live items are left alone"

# Nothing left to do: a second run is a clean no-op, which is what every later night looks like.
CALL_NUM=$((CALL_NUM+1))
echo "  API call ${CALL_NUM}: purge-expired-trash.sh again — nothing expired"
RT_OUT=$(docker exec "${CONTAINER_NAME}" purge-expired-trash.sh 2>&1) \
  || api_fail "a second purge-expired-trash.sh run exited non-zero. Output: ${RT_OUT:0:400}"
echo "${RT_OUT}" | grep -q '"purgedRoots":0[,}]' || api_fail "a second run should purge nothing. Output: ${RT_OUT:0:400}"
api_pass "a second run finds nothing expired and exits cleanly"

fi
