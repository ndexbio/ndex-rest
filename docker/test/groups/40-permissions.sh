#!/usr/bin/env bash
# Permissions: folder grants propagating to nested folders, networks and shortcuts.
#
# Sourced by integration-test.sh, never executed on its own: the whole suite shares one shell, so
# this group sees the harness helpers and the fixtures earlier groups created, and leaves its own
# behind for the groups that follow.

# ══════════════════════════════════════════════════════════════════════════════
# GROUP 1 (final): folder permission propagation — issue #165
#
# Folder READ/WRITE must resolve live up the ancestor chain. The ordering below is
# the one that used to fail: GRANT FIRST on an empty folder, then add children.
# Under the old copy-down implementation the grant snapshotted an empty tree and
# nothing added afterwards was ever covered.
#
# Five caller classes, because they take genuinely different code paths:
#   owner      ndextest   — owns the folder
#   WRITE      ndextest2  — inherited write
#   READ       ndextest3  — inherited read, must never gain write
#   no-grant   ndextest4  — authenticated, zero rows (the EXISTS-miss branch)
#   anonymous  no auth    — userId is null, a different SQL branch entirely
# ══════════════════════════════════════════════════════════════════════════════
if [[ -z "${REMOTE_NDEX_URL}" ]]; then

step "Folder permissions propagate to nested objects (#165)"

TEST_USER3="ndextest3"; TEST_PASS3="NDExTest3!"
TEST_USER4="ndextest4"; TEST_PASS4="NDExTest4!"
for U in "${TEST_USER3}:${TEST_PASS3}" "${TEST_USER4}:${TEST_PASS4}"; do
  UN="${U%%:*}"; UP="${U##*:}"
  curl -s -o /dev/null -X POST -u "${TEST_USER}:${TEST_PASS}" -H "Content-Type: application/json" \
    -d "{\"userName\":\"${UN}\",\"password\":\"${UP}\",\"emailAddress\":\"${UN}@ndex-integration.local\",\"firstName\":\"NDEx\",\"lastName\":\"Test\"}" \
    "${BASE_URL}/v2/user" || true
done
P_UID2=$(curl -s -u "${TEST_USER}:${TEST_PASS}" "${BASE_URL}/v2/user?username=${TEST_USER2}" | grep -oE '"externalId":"[0-9a-f-]{36}"' | cut -d'"' -f4 || true)
P_UID3=$(curl -s -u "${TEST_USER}:${TEST_PASS}" "${BASE_URL}/v2/user?username=${TEST_USER3}" | grep -oE '"externalId":"[0-9a-f-]{36}"' | cut -d'"' -f4 || true)
[[ -n "${P_UID2}" && -n "${P_UID3}" ]] || api_fail "#165: could not resolve grantee user ids"

# ── the folder, shared BEFORE it has any content ──────────────────────────────
P_FOLDER=$(curl -s -X POST -u "${TEST_USER}:${TEST_PASS}" -H "Content-Type: application/json" \
  -d '{"name":"perm-propagation-165"}' "${BASE_URL}/v3/files/folders/" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${P_FOLDER}" ]] || api_fail "#165: could not create shared folder"

P_GRANT_HTTP=$(curl -s -o /dev/null -w "%{http_code}" -X POST -u "${TEST_USER}:${TEST_PASS}" \
  -H "Content-Type: application/json" \
  -d "{\"files\":{\"${P_FOLDER}\":\"FOLDER\"},\"members\":{\"${P_UID2}\":\"WRITE\",\"${P_UID3}\":\"READ\"}}" \
  "${BASE_URL}/v3/files/sharing/members")
[[ "${P_GRANT_HTTP}" =~ ^2 ]] || api_fail "#165: grant on empty folder failed with HTTP ${P_GRANT_HTTP}"
api_pass "granted WRITE+READ on an empty folder (children added afterwards)"

# ── children created AFTER the grant ──────────────────────────────────────────
P_NET_B=$(curl -s -X POST -u "${TEST_USER2}:${TEST_PASS2}" -H "Content-Type: application/json" \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" \
  "${BASE_URL}/v3/networks?folderId=${P_FOLDER}" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${P_NET_B}" ]] || api_fail "#165: WRITE grantee could not upload into the shared folder"
api_pass "WRITE grantee can place a network via ?folderId= (inherited write honored)"

P_MOVE_HTTP=$(curl -s -o /dev/null -w "%{http_code}" -X POST -u "${TEST_USER}:${TEST_PASS}" \
  -H "Content-Type: application/json" \
  -d "{\"targetFolder\":\"${P_FOLDER}\",\"networks\":[\"${V2_PRIV_UUID}\"]}" \
  "${BASE_URL}/v3/batch/networks/move")
[[ "${P_MOVE_HTTP}" =~ ^2 ]] || api_fail "#165: owner move into own folder returned ${P_MOVE_HTTP}"

P_SUB=$(curl -s -X POST -u "${TEST_USER}:${TEST_PASS}" -H "Content-Type: application/json" \
  -d "{\"name\":\"perm-sub-165\",\"parent\":\"${P_FOLDER}\"}" "${BASE_URL}/v3/files/folders/" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${P_SUB}" ]] || api_fail "#165: could not create subfolder"

# Shortcut to a PRIVATE network of the folder owner that lives OUTSIDE the shared
# subtree. It is reachable only through the same-owner shortcut seed, so this cell
# fails if that rule is missing.
P_SC=$(curl -s -X POST -u "${TEST_USER}:${TEST_PASS}" -H "Content-Type: application/json" \
  -d "{\"name\":\"perm-sc-165\",\"parent\":\"${P_FOLDER}\",\"target\":\"${V3_PRIV_UUID}\",\"targetType\":\"NETWORK\"}" \
  "${BASE_URL}/v3/files/shortcuts/" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${P_SC}" ]] || api_fail "#165: could not create shortcut in shared folder"
api_pass "children created after the grant: network, subfolder, shortcut"

# ── helpers ───────────────────────────────────────────────────────────────────
p_code() { # auth(or empty) method url
  if [[ -z "$1" ]]; then curl -s -o /dev/null -w "%{http_code}" -X "$2" "$3"
  else curl -s -o /dev/null -w "%{http_code}" -u "$1" -X "$2" "$3"; fi
}
p_listed() { # auth(or empty) uuid -> yes|no
  local body
  if [[ -z "$1" ]]; then body=$(curl -s "${BASE_URL}/v3/files/folders/${P_FOLDER}/list")
  else body=$(curl -s -u "$1" "${BASE_URL}/v3/files/folders/${P_FOLDER}/list"); fi
  if grep -q "$2" <<<"${body}"; then echo yes; else echo no; fi
}
p_expect() { # label actual expected
  # Exactly three arguments, or the comparison below is not the one the caller wrote. bash 3.2, the
  # /bin/bash on macOS, brace-expands a JSON body that holds a comma when it is written inside
  # "$(...)" as an argument: the request is sent once per piece with a broken body, and the status
  # codes arrive here as $2 and $3, so the two compare equal whatever the server did. Capture the
  # status in a variable first (p_status, or CODE=$(...)) and pass the variable.
  [[ $# -eq 3 ]] || api_fail "#165: $1 — p_expect was given $# arguments, not 3; see the note in p_expect"
  [[ "$2" == "$3" ]] || api_fail "#165: $1 — got '$2', expected '$3'"
  api_pass "$1 = $3"
}

A_AUTH="${TEST_USER}:${TEST_PASS}"
B_AUTH="${TEST_USER2}:${TEST_PASS2}"
C_AUTH="${TEST_USER3}:${TEST_PASS3}"
D_AUTH="${TEST_USER4}:${TEST_PASS4}"

# ── the headline assertion: no re-grant anywhere ──────────────────────────────
for PAIR in "owner:${A_AUTH}" "write:${B_AUTH}" "read:${C_AUTH}"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "${CLS} sees the WRITE-grantee's network in /list" "$(p_listed "${AUTH}" "${P_NET_B}")" yes
  p_expect "${CLS} sees the owner's moved network in /list"   "$(p_listed "${AUTH}" "${V2_PRIV_UUID}")" yes
  p_expect "${CLS} sees the subfolder in /list"               "$(p_listed "${AUTH}" "${P_SUB}")" yes
  p_expect "${CLS} sees the shortcut in /list"                "$(p_listed "${AUTH}" "${P_SC}")" yes
  p_expect "${CLS} GET nested network"        "$(p_code "${AUTH}" GET "${BASE_URL}/v3/networks/${P_NET_B}")" 200
  p_expect "${CLS} GET nested network summary" "$(p_code "${AUTH}" GET "${BASE_URL}/v3/networks/${P_NET_B}/summary")" 200
  p_expect "${CLS} GET subfolder"             "$(p_code "${AUTH}" GET "${BASE_URL}/v3/files/folders/${P_SUB}")" 200
  p_expect "${CLS} GET shortcut"              "$(p_code "${AUTH}" GET "${BASE_URL}/v3/files/shortcuts/${P_SC}")" 200
  p_expect "${CLS} GET shortcut target via same-owner seed" \
      "$(p_code "${AUTH}" GET "${BASE_URL}/v3/networks/${V3_PRIV_UUID}")" 200
done

# the folder owner must see the collaborator's contribution — the reciprocal case
p_expect "owner can read the WRITE-grantee's network" "$(p_code "${A_AUTH}" GET "${BASE_URL}/v3/networks/${P_NET_B}")" 200

# ── negative classes: no grant, and anonymous ─────────────────────────────────
for PAIR in "no-grant:${D_AUTH}" "anonymous:"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "${CLS} does NOT see the nested network in /list" "$(p_listed "${AUTH}" "${P_NET_B}")" no
  p_expect "${CLS} does NOT see the subfolder in /list"      "$(p_listed "${AUTH}" "${P_SUB}")" no
  p_expect "${CLS} GET nested network denied" "$(p_code "${AUTH}" GET "${BASE_URL}/v3/networks/${P_NET_B}")" 401
  p_expect "${CLS} GET subfolder denied"      "$(p_code "${AUTH}" GET "${BASE_URL}/v3/files/folders/${P_SUB}")" 401
done

# ── /list and /count must agree ───────────────────────────────────────────────
for PAIR in "owner:${A_AUTH}" "write:${B_AUTH}" "read:${C_AUTH}"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  CNT=$(curl -s -u "${AUTH}" "${BASE_URL}/v3/files/folders/${P_FOLDER}/count")
  CNT_N=$(grep -oE '"network"[[:space:]]*:[[:space:]]*[0-9]+' <<<"${CNT}" | grep -oE '[0-9]+$' || true)
  CNT_F=$(grep -oE '"folder"[[:space:]]*:[[:space:]]*[0-9]+' <<<"${CNT}" | grep -oE '[0-9]+$' || true)
  CNT_S=$(grep -oE '"shortcut"[[:space:]]*:[[:space:]]*[0-9]+' <<<"${CNT}" | grep -oE '[0-9]+$' || true)
  p_expect "${CLS} /count networks agrees with /list"  "${CNT_N}" 2
  p_expect "${CLS} /count folders agrees with /list"   "${CNT_F}" 1
  p_expect "${CLS} /count shortcuts agrees with /list" "${CNT_S}" 1
done

# ── writes: only owner and WRITE ──────────────────────────────────────────────
p_expect "owner can PUT the nested network" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X PUT -u "${A_AUTH}" -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks/${P_NET_B}")" 200
p_expect "READ grantee CANNOT PUT (read must never confer write)" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X PUT -u "${C_AUTH}" -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks/${P_NET_B}")" 401

# ── placement authorization (the ?folderId= hole) ─────────────────────────────
p_expect "READ grantee CANNOT place a network into the shared folder" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${C_AUTH}" -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks?folderId=${P_FOLDER}")" 401
p_expect "no-grant user CANNOT place a network into a stranger's folder" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${D_AUTH}" -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks?folderId=${P_FOLDER}")" 401
P_CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${D_AUTH}" -H 'Content-Type: application/json' \
     -d "{\"targetFolder\":\"${P_FOLDER}\",\"networks\":[\"${V3_PUB_UUID}\"]}" \
     "${BASE_URL}/v3/batch/networks/move")
p_expect "no-grant user CANNOT move networks into a stranger's folder" "${P_CODE}" 401

# Anonymous placement, not just under-privileged placement. The folder is authorized before
# the upload is stored, so assert the status AND that nothing was written — a 401 returned
# after the network row was created would still be a hole.
P_NETS_BEFORE=$(psql_ndex "SELECT count(*) FROM core.network WHERE parent='${P_FOLDER}'")
p_expect "ANONYMOUS caller CANNOT place a network into a folder" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks?folderId=${P_FOLDER}")" 401
P_CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
     -d "{\"targetFolder\":\"${P_FOLDER}\",\"networks\":[\"${V3_PUB_UUID}\"]}" \
     "${BASE_URL}/v3/batch/networks/move")
p_expect "ANONYMOUS caller CANNOT move networks into a folder" "${P_CODE}" 401
P_NETS_AFTER=$(psql_ndex "SELECT count(*) FROM core.network WHERE parent='${P_FOLDER}'")
p_expect "the rejected anonymous placements created nothing" "${P_NETS_AFTER}" "${P_NETS_BEFORE}"

# ── sharing input validation ──────────────────────────────────────────────────
P_CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
     -d "{\"files\":{\"${P_FOLDER}\":\"FOLDER\"},\"members\":{\"${P_UID3}\":\"ADMIN\"}}" \
     "${BASE_URL}/v3/files/sharing/members")
p_expect "granting an unsupported permission is rejected, not silently stored" "${P_CODE}" 400

# Sibling rejections on the same services, which share the failure mode above: throwing the JAX-RS
# BadRequestException instead of NDEx's own means the catch-all ExceptionMapper<Throwable> reports a
# 500 "Uncaught exception" rather than the 400 the caller should see.
p_expect "creating a folder with no body is a 400, not a 500" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
     -d '{}' "${BASE_URL}/v3/files/folders/")" 400
p_expect "creating a folder with an empty name is a 400, not a 500" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
     -d '{"name":"  "}' "${BASE_URL}/v3/files/folders/")" 400
p_expect "a restore request naming nothing is a 400, not a 500" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
     -d '{}' "${BASE_URL}/v3/files/trash/restore")" 400

# ── cross-owner shortcut must grant nothing (the escalation guard) ────────────
# The same-owner seed lets a folder grant reach a network that is only *referenced*
# from the folder by one of its owner's shortcuts. The guard is that the shortcut's
# owner must equal the network's owner — otherwise a folder owner could hand out
# access to a network they do not own simply by dropping a shortcut to it.
#
# To exercise the guard the target must sit OUTSIDE the shared subtree and be owned
# by someone other than the shortcut's creator, and the probing user must genuinely
# HOLD a grant on the folder. Probing with a user who has no grant at all would
# return 401 whether or not the guard exists, and prove nothing.
P_FOREIGN=$(curl -s -X POST -u "${B_AUTH}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" \
  "${BASE_URL}/v3/networks" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${P_FOREIGN}" ]] || api_fail "#165: could not create the cross-owner fixture network"

# Wait out CX2 processing before probing. An in-flight upload answers 404, which would be
# indistinguishable here from "denied" and would make the guard assertions below meaningless.
P_WAIT=0
until curl -s -u "${B_AUTH}" "${BASE_URL}/v3/networks/${P_FOREIGN}/summary" | grep -q '"completed":true'; do
  P_WAIT=$((P_WAIT+2))
  [[ ${P_WAIT} -ge ${LOAD_TIMEOUT} ]] && api_fail "#165: cross-owner fixture did not finish loading in ${LOAD_TIMEOUT}s"
  sleep 2
done

# sanity: the READ grantee cannot reach it before any shortcut exists
p_expect "cross-owner fixture starts unreachable to the READ grantee" \
  "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/networks/${P_FOREIGN}")" 401

# Creating a shortcut requires read access to its target (validateShortcutTarget), so the folder
# owner must first be given read on ndextest2's network directly. That direct grant is deliberately
# NOT transitive: it lets the owner reference the network, and the cross-owner guard below is what
# must stop that reference from leaking it onward to the folder's grantees.
P_UID1=$(curl -s -u "${A_AUTH}" "${BASE_URL}/v2/user?username=${TEST_USER}" | grep -oE '"externalId":"[0-9a-f-]{36}"' | cut -d'"' -f4 || true)
[[ -n "${P_UID1}" ]] || api_fail "#165: could not resolve the folder owner's user id"
curl -s -o /dev/null -X POST -u "${B_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${P_FOREIGN}\":\"NETWORK\"},\"members\":{\"${P_UID1}\":\"READ\"}}" \
  "${BASE_URL}/v3/files/sharing/members" || true
p_expect "folder owner can read the foreign network after a DIRECT share" \
  "$(p_code "${A_AUTH}" GET "${BASE_URL}/v3/networks/${P_FOREIGN}")" 200

# the folder OWNER drops a shortcut to ndextest2's network into the shared folder
P_XSC=$(curl -s -X POST -u "${A_AUTH}" -H "Content-Type: application/json" \
  -d "{\"name\":\"perm-xowner-165\",\"parent\":\"${P_FOLDER}\",\"target\":\"${P_FOREIGN}\",\"targetType\":\"NETWORK\"}" \
  "${BASE_URL}/v3/files/shortcuts/" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${P_XSC}" ]] || api_fail "#165: could not create the cross-owner shortcut"

p_expect "cross-owner shortcut does NOT grant the READ grantee access to its target" \
  "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/networks/${P_FOREIGN}")" 401
# control: the network is genuinely reachable by its own owner, so the 401 above is
# the guard doing its job rather than the fixture simply being broken
p_expect "cross-owner fixture is still reachable by the user who owns it" \
  "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/networks/${P_FOREIGN}")" 200

# ── DB evidence: one row covers the whole subtree, no copy-down ───────────────
P_FP_ROWS=$(psql_ndex "SELECT count(*) FROM core.folder_permission fp JOIN core.folder f ON f.\\\"UUID\\\"=fp.folder_id WHERE f.name IN ('perm-propagation-165','perm-sub-165')")
p_expect "grant stored on the named folder only (no copy-down to the subfolder)" "${P_FP_ROWS}" 2
P_UNM_ROWS=$(psql_ndex "SELECT count(*) FROM core.user_network_membership WHERE network_id='${P_NET_B}'")
p_expect "no membership rows fabricated for the nested network" "${P_UNM_ROWS}" 0

# ── search resolves folder permissions at query time ──────────────────────────
# Search has no traversal gate to authorize against — it queries Solr directly — so it used
# to answer from an access list copied onto each document at index time. That copy went
# stale the moment a folder was shared, moved into, or revoked. The index now stores no
# permissions at all: the ids a caller can reach are resolved from the database per query.
#
# Searching by UUID isolates exactly one document (uuid is a query field), so a yes/no here
# is a permission answer rather than a relevance or pagination artifact.
p_search() { # auth(or empty) uuid [visibility, or ANY to omit the parameter] -> yes|no
  local vis="${3:-PRIVATE}" q body
  # ANY sends no visibility, which is the request for everything the caller may see. It reaches the
  # permission filter alone, with no partition clause narrowing the result first.
  [[ "${vis}" == "ANY" ]] && q="" || q="visibility=${vis}&"
  if [[ -z "$1" ]]; then
    body=$(curl -s -X POST -H 'Content-Type: application/json' -d "{\"searchString\":\"$2\"}" \
      "${BASE_URL}/v3/search/files?${q}start=0&size=50" || true)
  else
    body=$(curl -s -X POST -u "$1" -H 'Content-Type: application/json' -d "{\"searchString\":\"$2\"}" \
      "${BASE_URL}/v3/search/files?${q}start=0&size=50" || true)
  fi
  if grep -q "$2" <<<"${body}"; then echo yes; else echo no; fi
}

# Wait for indexing ONCE, as someone who can already see the document. Everything asserted
# afterwards is a permission question rather than an indexing one: because reachability is
# recomputed on every query, a grantee must see it on the very next request — no re-share,
# no reindex, no convergence window.
p_wait_indexed() { # auth uuid label [visibility]
  local elapsed=0
  until [[ "$(p_search "$1" "$2" "${4:-PRIVATE}")" == yes ]]; do
    [[ ${elapsed} -ge ${LOAD_TIMEOUT} ]] && api_fail "#165 search: $3 ($2) never reached the ${4:-PRIVATE} partition within ${LOAD_TIMEOUT}s"
    sleep 3; (( elapsed += 3 )) || true
    echo "  Waiting for $3 to be indexed and visible under ${4:-PRIVATE}... (${elapsed}s)"
  done
}

# Waited for as its OWNER (ndextest2 uploaded it), whose match does not depend on parentUuid.
# That keeps "the document is indexed" separate from "folder propagation works" — the
# assertions immediately below are the ones that test propagation.
p_wait_indexed "${B_AUTH}" "${P_NET_B}" "network added to the shared folder"
api_pass "network added after the grant reached the index"

# A grantee finds folder-propagated content with no re-share and no reindex. The moved
# network additionally proves reindex-on-move: /v3/batch/networks/move must rewrite that
# document, or it stays findable under the folder it left and invisible in the new one.
for PAIR in "owner:${A_AUTH}" "write:${B_AUTH}" "read:${C_AUTH}"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "${CLS} FINDS the network added after the grant" "$(p_search "${AUTH}" "${P_NET_B}")" yes
  p_expect "${CLS} FINDS the network moved into the folder" "$(p_search "${AUTH}" "${V2_PRIV_UUID}")" yes
  p_expect "${CLS} FINDS the subfolder"                     "$(p_search "${AUTH}" "${P_SUB}")" yes
  p_expect "${CLS} FINDS the shortcut in the shared folder" "$(p_search "${AUTH}" "${P_SC}")" yes
done

# No-grant and anonymous callers find none of it.
for PAIR in "no-grant:${D_AUTH}" "anonymous:"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "${CLS} does NOT find the nested network" "$(p_search "${AUTH}" "${P_NET_B}")" no
  p_expect "${CLS} does NOT find the subfolder"      "$(p_search "${AUTH}" "${P_SUB}")" no
  p_expect "${CLS} does NOT find the shortcut"       "$(p_search "${AUTH}" "${P_SC}")" no
done

# Search, fetch-by-id and /list must give the SAME answer for the same shortcut and caller.
# Unifying that rule is the point of the change; asserting the three together means a
# divergence cannot slip through as three separately-passing checks.
for PAIR in "owner:${A_AUTH}" "write:${B_AUTH}" "read:${C_AUTH}"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "${CLS} shortcut: search agrees with /list" \
    "$(p_search "${AUTH}" "${P_SC}")" "$(p_listed "${AUTH}" "${P_SC}")"
  p_expect "${CLS} shortcut: fetch-by-id agrees too" \
    "$(p_code "${AUTH}" GET "${BASE_URL}/v3/files/shortcuts/${P_SC}")" 200
done
for PAIR in "no-grant:${D_AUTH}" "anonymous:"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "${CLS} shortcut: search agrees with /list (both no)" \
    "$(p_search "${AUTH}" "${P_SC}")" "$(p_listed "${AUTH}" "${P_SC}")"
  p_expect "${CLS} shortcut fetch-by-id denied" \
    "$(p_code "${AUTH}" GET "${BASE_URL}/v3/files/shortcuts/${P_SC}")" 401
done

# The same-owner shortcut seed makes a network findable that has no granted folder above
# it — its own parent is elsewhere in the tree, so no parentUuid clause can reach it.
p_wait_indexed "${A_AUTH}" "${V3_PRIV_UUID}" "same-owner shortcut target"
p_expect "READ grantee FINDS a network reachable only via a same-owner shortcut" \
  "$(p_search "${C_AUTH}" "${V3_PRIV_UUID}")" yes

# The cross-owner guard, in search form. The shortcut sits in a folder the READ grantee can
# reach, so only the same-owner guard can be keeping its target out of their results.
p_wait_indexed "${B_AUTH}" "${P_FOREIGN}" "cross-owner fixture"
p_expect "cross-owner shortcut does NOT make its target findable to the READ grantee" \
  "$(p_search "${C_AUTH}" "${P_FOREIGN}")" no
p_expect "the cross-owner target is still findable by the user who owns it" \
  "$(p_search "${B_AUTH}" "${P_FOREIGN}")" yes

# parentUuid must actually be on the document — the whole query-time scheme rests on it.
P_PARENT_HITS=$(docker exec "${CONTAINER_NAME}" bash -c \
  "curl -s 'http://localhost:8983/solr/ndex-nfs/select?q=uuid:${P_NET_B}&fq=parentUuid:${P_FOLDER}&rows=0&wt=json'" 2>/dev/null \
  | grep -oE '"numFound":[0-9]+' | grep -oE '[0-9]+$' || true)
p_expect "network document carries parentUuid for its folder" "${P_PARENT_HITS}" 1

# UNLISTED is a listing rule, not an access rule: no grant of any kind may make an unlisted
# file searchable by anyone but its owner, and it lives in a shared folder here precisely so
# that folder propagation gets its chance to leak it.
# The fixture is the folder owner's own network, already sitting in the shared folder, so
# the grantees hold inherited access to it and folder propagation gets a genuine chance to
# surface it. Only the owner may set visibility, which is why this one and not the
# collaborator's upload.
curl -s -o /dev/null -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"visibility\":\"UNLISTED\",\"files\":{\"${V2_PRIV_UUID}\":\"NETWORK\"}}" \
  "${BASE_URL}/v3/batch/files/setvisibility" || true
p_wait_indexed "${A_AUTH}" "${V2_PRIV_UUID}" "UNLISTED network" "PUBLIC"
p_expect "UNLISTED network IS searchable by its owner" \
  "$(p_search "${A_AUTH}" "${V2_PRIV_UUID}" PUBLIC)" yes
p_expect "UNLISTED network IS searchable by its owner with visibility omitted" \
  "$(p_search "${A_AUTH}" "${V2_PRIV_UUID}" ANY)" yes
# Both are asserted for every class: visibility=PUBLIC narrows to the partition that holds UNLISTED
# documents, while omitting it narrows nothing at all. Only the permission filter separates a grantee
# from an unlisted file in either case, and it is the scope clauses' pinning to PRIVATE that does it.
for PAIR in "write-grantee:${B_AUTH}" "read-grantee:${C_AUTH}" "no-grant:${D_AUTH}" "anonymous:"; do
  CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
  p_expect "UNLISTED stays unlisted for ${CLS}, despite the folder grant" \
    "$(p_search "${AUTH}" "${V2_PRIV_UUID}" PUBLIC)" no
  p_expect "UNLISTED stays unlisted for ${CLS} with visibility omitted" \
    "$(p_search "${AUTH}" "${V2_PRIV_UUID}" ANY)" no
done
# ...and it is still openable by id — unlisted restricts listing, never access.
p_expect "the WRITE grantee can still OPEN the unlisted network by id" \
  "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/networks/${V2_PRIV_UUID}")" 200
curl -s -o /dev/null -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"visibility\":\"PRIVATE\",\"files\":{\"${V2_PRIV_UUID}\":\"NETWORK\"}}" \
  "${BASE_URL}/v3/batch/files/setvisibility" || true
p_wait_indexed "${A_AUTH}" "${V2_PRIV_UUID}" "network restored to PRIVATE"

# The same rule, for the two types a folder grant reaches by their OWN uuid rather than through a
# parent. The network above is reached by parentUuid, so it exercises a different scope clause than
# these do: grantedFolderIds expands to every descendant, and readableShortcutIds covers shortcuts
# sitting in a granted folder. Both clauses sit inside the same PRIVATE pin, and that pin is the only
# thing keeping an unlisted folder or shortcut out of a grantee's results.
#
# Both fixtures are asserted FOUND by all three granted classes earlier in this group, so a "no" here
# is the visibility flip and nothing else.
for ENT in "subfolder:${P_SUB}:folders" "shortcut:${P_SC}:shortcuts"; do
  E_LBL="${ENT%%:*}"; E_REST="${ENT#*:}"; E_ID="${E_REST%%:*}"; E_PATH="${E_REST##*:}"

  curl -s -o /dev/null -X PUT -u "${A_AUTH}" -H 'Content-Type: application/json' \
    -d '{"visibility":"UNLISTED"}' "${BASE_URL}/v3/files/${E_PATH}/${E_ID}" || true
  p_wait_indexed "${A_AUTH}" "${E_ID}" "UNLISTED ${E_LBL}" "PUBLIC"

  p_expect "UNLISTED ${E_LBL} IS searchable by its owner" \
    "$(p_search "${A_AUTH}" "${E_ID}" PUBLIC)" yes
  p_expect "UNLISTED ${E_LBL} IS searchable by its owner with visibility omitted" \
    "$(p_search "${A_AUTH}" "${E_ID}" ANY)" yes

  for PAIR in "write-grantee:${B_AUTH}" "read-grantee:${C_AUTH}" "no-grant:${D_AUTH}" "anonymous:"; do
    CLS="${PAIR%%:*}"; AUTH="${PAIR#*:}"
    p_expect "UNLISTED ${E_LBL} stays unlisted for ${CLS}, despite the folder grant" \
      "$(p_search "${AUTH}" "${E_ID}" PUBLIC)" no
    p_expect "UNLISTED ${E_LBL} stays unlisted for ${CLS} with visibility omitted" \
      "$(p_search "${AUTH}" "${E_ID}" ANY)" no
  done

  # ...and still openable by id, the same as the network: unlisted restricts listing, never access.
  p_expect "the WRITE grantee can still OPEN the unlisted ${E_LBL} by id" \
    "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/files/${E_PATH}/${E_ID}")" 200

  # Restored, because later assertions in this group expect both back in the PRIVATE partition.
  curl -s -o /dev/null -X PUT -u "${A_AUTH}" -H 'Content-Type: application/json' \
    -d '{"visibility":"PRIVATE"}' "${BASE_URL}/v3/files/${E_PATH}/${E_ID}" || true
  p_wait_indexed "${A_AUTH}" "${E_ID}" "${E_LBL} restored to PRIVATE"
done

# A rename must not move the item. Both update statements used to write the parent column on every
# request, so a body that carried only a name reparented the item to the root — taking it out of the
# shared folder and silently revoking the access its grantees inherited from that folder. The grantee
# assertions are the point: a preserved parent is only meaningful if the grant it carries survives.
for ENT in "subfolder:${P_SUB}:folders" "shortcut:${P_SC}:shortcuts"; do
  E_LBL="${ENT%%:*}"; E_REST="${ENT#*:}"; E_ID="${E_REST%%:*}"; E_PATH="${E_REST##*:}"
  E_NEW="Renamed${E_LBL}${RANDOM}${RANDOM}"

  curl -s -o /dev/null -X PUT -u "${A_AUTH}" -H 'Content-Type: application/json' \
    -d "{\"name\":\"${E_NEW}\"}" "${BASE_URL}/v3/files/${E_PATH}/${E_ID}" || true

  p_expect "renaming the ${E_LBL} without a parent leaves it in the shared folder" \
    "$(curl -s -u "${A_AUTH}" "${BASE_URL}/v3/files/${E_PATH}/${E_ID}" | grep -c "${P_FOLDER}")" 1
  p_expect "the renamed ${E_LBL} is still listed under the shared folder" \
    "$(p_listed "${A_AUTH}" "${E_ID}")" yes
  p_expect "the WRITE grantee still reaches the renamed ${E_LBL} through the folder grant" \
    "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/files/${E_PATH}/${E_ID}")" 200
  p_expect "the READ grantee still finds the renamed ${E_LBL} in search" \
    "$(p_search "${C_AUTH}" "${E_ID}")" yes
done

# Direct and inherited grants are a union — most permissive wins and neither lowers the
# other. Easy to regress into an override, so assert both directions.
# The subject is the folder owner's network inside the shared folder: the WRITE grantee holds
# only inherited write on it (they do not own it), so a PUT by them genuinely measures
# inheritance rather than ownership.
P_ADD_HTTP=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${V2_PRIV_UUID}\":\"NETWORK\"},\"members\":{\"${P_UID3}\":\"READ\"}}" \
  "${BASE_URL}/v3/files/sharing/members")
[[ "${P_ADD_HTTP}" =~ ^2 ]] || api_fail "#165 search: direct READ grant failed with HTTP ${P_ADD_HTTP}"
p_expect "a direct READ alongside an inherited READ still reads" \
  "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/networks/${V2_PRIV_UUID}")" 200
p_expect "a direct READ for one user does NOT lower another's inherited WRITE" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X PUT -u "${B_AUTH}" -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks/${V2_PRIV_UUID}")" 200
p_expect "and the direct READ still confers no write" \
  "$(curl -s -o /dev/null -w '%{http_code}' -X PUT -u "${C_AUTH}" -H 'Content-Type: application/json' \
     --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks/${V2_PRIV_UUID}")" 401

# The accepted PUT above re-runs CX2 processing, and a network mid-reload answers 404. Settle
# before the revoke assertions, or a 404 would masquerade as a permission result.
P_SETTLE=0
until curl -s -u "${A_AUTH}" "${BASE_URL}/v3/networks/${V2_PRIV_UUID}/summary" | grep -q '"completed":true'; do
  P_SETTLE=$((P_SETTLE+2))
  [[ ${P_SETTLE} -ge ${LOAD_TIMEOUT} ]] && api_fail "#165 search: network did not finish reloading after the PUT"
  sleep 2
done

# Revoking the folder grant takes effect immediately — no reindex, no window — and leaves
# the direct grant standing. Revoke is a null permission on the same endpoint.
P_REVOKE_HTTP=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${P_FOLDER}\":\"FOLDER\"},\"members\":{\"${P_UID3}\":null}}" \
  "${BASE_URL}/v3/files/sharing/members")
[[ "${P_REVOKE_HTTP}" =~ ^2 ]] || api_fail "#165 search: revoke returned HTTP ${P_REVOKE_HTTP}"
p_expect "revoke hides the subfolder from search immediately (no reindex)" \
  "$(p_search "${C_AUTH}" "${P_SUB}")" no
p_expect "revoke leaves the DIRECT grant on the network standing" \
  "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/networks/${V2_PRIV_UUID}")" 200
p_expect "and the directly-granted network is still findable" \
  "$(p_search "${C_AUTH}" "${V2_PRIV_UUID}")" yes
p_expect "but the network they only reached through the folder is gone from search" \
  "$(p_search "${C_AUTH}" "${P_NET_B}")" no

# ── a grant on the NETWORK itself, with no folder grant anywhere above it ─────
# The regression guard for removing the indexed access lists. A direct grant is the one reachability
# path that owes nothing to the folder hierarchy: the folder above this network is PRIVATE and shared
# with nobody, so if fetch, shared-with-me or search ever start requiring a folder grant, the network
# silently vanishes for the person it was actually shared with.
D_FOLDER=$(curl -s -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d '{"name":"direct-grant-only-165"}' "${BASE_URL}/v3/files/folders/" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${D_FOLDER}" ]] || api_fail "#165 direct-grant: could not create the unshared private folder"

D_NET=$(curl -s -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" \
  "${BASE_URL}/v3/networks?folderId=${D_FOLDER}" \
  | grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true)
[[ -n "${D_NET}" ]] || api_fail "#165 direct-grant: could not upload the network"
D_WAIT=0
until curl -s -u "${A_AUTH}" "${BASE_URL}/v3/networks/${D_NET}/summary" | grep -q '"completed":true'; do
  D_WAIT=$((D_WAIT+2))
  [[ ${D_WAIT} -ge ${LOAD_TIMEOUT} ]] && api_fail "#165 direct-grant: network did not finish loading"
  sleep 2
done

# The ONLY grants are on the network: READ to userc, WRITE to userb. Nothing on D_FOLDER.
D_SHARE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${D_NET}\":\"NETWORK\"},\"members\":{\"${P_UID3}\":\"READ\",\"${P_UID2}\":\"WRITE\"}}" \
  "${BASE_URL}/v3/files/sharing/members")
[[ "${D_SHARE}" =~ ^2 ]] || api_fail "#165 direct-grant: direct network share failed with HTTP ${D_SHARE}"
p_expect "the folder above it is shared with nobody" \
  "$(psql_ndex "SELECT count(*) FROM core.folder_permission WHERE folder_id='${D_FOLDER}'")" 0

p_shared() { # auth -> yes|no : is D_NET in this caller's shared-with-me list?
  if curl -s -u "$1" "${BASE_URL}/v3/files/sharing/list" | grep -q "${D_NET}"; then echo yes; else echo no; fi
}
p_search_write() { # auth uuid -> yes|no : search filtered to WRITE
  local body
  body=$(curl -s -u "$1" -X POST -H 'Content-Type: application/json' \
    -d "{\"searchString\":\"$2\",\"permission\":\"WRITE\"}" \
    "${BASE_URL}/v3/search/files?visibility=PRIVATE&start=0&size=50" || true)
  if grep -q "$2" <<<"${body}"; then echo yes; else echo no; fi
}

p_wait_indexed "${A_AUTH}" "${D_NET}" "directly-granted network"

# owner — reaches it by ownership on all three surfaces
p_expect "owner GETs the directly-granted network"   "$(p_code "${A_AUTH}" GET "${BASE_URL}/v3/networks/${D_NET}")" 200
p_expect "owner FINDS it in search"                  "$(p_search "${A_AUTH}" "${D_NET}")" yes
p_expect "owner can browse the private folder"       "$(p_code "${A_AUTH}" GET "${BASE_URL}/v3/files/folders/${D_FOLDER}/list")" 200

# READ grantee — reaches it by the network grant alone
p_expect "READ grantee GETs the network"             "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/networks/${D_NET}")" 200
p_expect "READ grantee FINDS it in search"           "$(p_search "${C_AUTH}" "${D_NET}")" yes
p_expect "READ grantee sees it in shared-with-me"    "$(p_shared "${C_AUTH}")" yes
# ...but a grant on a network is not a grant on its folder: the folder stays closed to them.
p_expect "READ grantee still CANNOT browse the folder" \
  "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/files/folders/${D_FOLDER}/list")" 401

# authenticated with no grant of any kind
p_expect "no-grant user GET denied"                  "$(p_code "${D_AUTH}" GET "${BASE_URL}/v3/networks/${D_NET}")" 401
p_expect "no-grant user does NOT find it in search"  "$(p_search "${D_AUTH}" "${D_NET}")" no
p_expect "no-grant user does not see it in shared-with-me" "$(p_shared "${D_AUTH}")" no
p_expect "no-grant user CANNOT browse the folder"    "$(p_code "${D_AUTH}" GET "${BASE_URL}/v3/files/folders/${D_FOLDER}/list")" 401

# anonymous
p_expect "anonymous GET denied"                      "$(p_code "" GET "${BASE_URL}/v3/networks/${D_NET}")" 401
p_expect "anonymous does NOT find it in search"      "$(p_search "" "${D_NET}")" no
p_expect "shared-with-me requires authentication"    "$(p_code "" GET "${BASE_URL}/v3/files/sharing/list")" 401
p_expect "anonymous CANNOT browse the folder"        "$(p_code "" GET "${BASE_URL}/v3/files/folders/${D_FOLDER}/list")" 401

# A WRITE-filtered search must narrow the direct-grant arm too, not just the folder arm. Before this
# was fixed the arm matched any grant, so a read-only grantee's networks came back from a search that
# asked for WRITE — the filter claimed write access and returned things they could only read.
p_expect "READ grantee is EXCLUDED from a WRITE-filtered search" \
  "$(p_search_write "${C_AUTH}" "${D_NET}")" no
p_expect "WRITE grantee IS included in a WRITE-filtered search" \
  "$(p_search_write "${B_AUTH}" "${D_NET}")" yes
p_expect "owner is included in a WRITE-filtered search" \
  "$(p_search_write "${A_AUTH}" "${D_NET}")" yes
p_expect "no-grant user is excluded from a WRITE-filtered search" \
  "$(p_search_write "${D_AUTH}" "${D_NET}")" no
# ...and the READ grantee is still there unfiltered, so the exclusion above is the filter working
# rather than the network having become unreachable.
p_expect "READ grantee still finds it without a permission filter" \
  "$(p_search "${C_AUTH}" "${D_NET}")" yes

# ── "shared with me" pages with start/size (#167) ─────────────────────────────
# userb is the fixture: the WRITE grant on P_FOLDER and the WRITE grant on D_NET above are both
# direct, so their shared-with-me list holds a folder and a network, the two types the listing reads
# with one ordered statement. The DAO unit tests mock JDBC, so these calls are the only place that
# statement runs against a real database.
s167_jq() { docker exec -i "${CONTAINER_NAME}" jq -r "$1"; }                 # stdin: a response body
s167_get() { curl -s -u "${B_AUTH}" "${BASE_URL}/v3/files/sharing/list$1"; }  # $1: query string, or empty
s167_ids() { s167_jq '[.[].uuid] | join(" ")'; }                             # item ids, in response order

S167_ALL=$(s167_get "")
S167_IDS=$(echo "${S167_ALL}" | s167_ids)
S167_N=$(echo "${S167_ALL}" | s167_jq 'length')
# Guards the comparisons below: two empty id lists would compare equal whatever the server did.
[[ "${S167_N}" =~ ^[0-9]+$ && ${S167_N} -ge 2 ]] \
  || api_fail "#167: expected at least two items shared with ${TEST_USER2}. Body: ${S167_ALL:0:400}"
S167_HAS=$(echo "${S167_ALL}" | s167_jq "[.[].uuid] | (index(\"${P_FOLDER}\") != null) and (index(\"${D_NET}\") != null)")
p_expect "#167 the bare list holds the shared folder and the shared network" "${S167_HAS}" true

# One order for the whole list, newest first, folders and networks interleaved. The listing used to
# return every folder and then every network.
S167_SORTED=$(echo "${S167_ALL}" | s167_jq '[.[].modificationTime] as $t | $t == ($t | sort | reverse)')
p_expect "#167 the list is ordered by modification time, newest first" "${S167_SORTED}" true

# The folder arm of the statement pads the network-only columns with NULLs. They must stay absent
# from a folder entry instead of turning into false, and each arm must still report its permission:
# one is a varchar column and the other an enum.
S167_FOLDER=$(echo "${S167_ALL}" | s167_jq ".[] | select(.uuid==\"${P_FOLDER}\") | [.type, .permission, has(\"isReadOnly\"), has(\"isCertified\"), has(\"edges\")] | join(\" \")")
p_expect "#167 a shared folder entry has its permission and no network fields" "${S167_FOLDER}" "FOLDER WRITE false false false"
S167_NET=$(echo "${S167_ALL}" | s167_jq ".[] | select(.uuid==\"${D_NET}\") | [.type, .permission, has(\"isReadOnly\"), has(\"isCertified\")] | join(\" \")")
p_expect "#167 a shared network entry has its permission and its status fields" "${S167_NET}" "NETWORK WRITE true true"

S167_SIZE_ALL=$(s167_get "?size=-1" | s167_ids)
p_expect "#167 size=-1 returns the same list as no parameters" "${S167_SIZE_ALL}" "${S167_IDS}"

# `limit` was declared and never applied, and at least one client library sends it when its caller
# passes one. It must stay ignored: honouring it would cut such a response with no offset to reach
# the rest.
S167_LIMIT=$(s167_get "?limit=1" | s167_ids)
p_expect "#167 limit is still ignored" "${S167_LIMIT}" "${S167_IDS}"

# Pages of one, concatenated, must be the bare list: every item once, in the same order.
S167_WALK=""
S167_I=0
while [[ ${S167_I} -lt ${S167_N} ]]; do
  S167_PAGE=$(s167_get "?start=${S167_I}&size=1" | s167_ids)
  S167_WALK="${S167_WALK}${S167_WALK:+ }${S167_PAGE}"
  S167_I=$((S167_I+1))
done
p_expect "#167 pages of one, concatenated, are the bare list" "${S167_WALK}" "${S167_IDS}"

S167_PAST=$(s167_get "?start=${S167_N}&size=5")
p_expect "#167 a start past the last item returns an empty array" "${S167_PAST}" "[]"
p_expect "#167 a start past the last item is not an error" \
  "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/files/sharing/list?start=${S167_N}&size=5")" 200
p_expect "#167 a negative start is rejected" \
  "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/files/sharing/list?start=-1")" 400

# A start or size that is not a whole number is the caller's mistake: 400, not the 500 the server's
# catch-all gave when JAX-RS converted these values. Only a deployed server shows the difference; the
# unit tests' mock dispatcher answers 404 for the old failure unless the catch-all is registered.
for S167_BAD in "start=abc" "size=abc" "start=1.5" "size=2147483648"; do
  p_expect "#167 ${S167_BAD} is rejected as a bad request" \
    "$(p_code "${B_AUTH}" GET "${BASE_URL}/v3/files/sharing/list?${S167_BAD}")" 400
done
# The same two parameters, and the same conversion, on the other endpoints that page with them.
p_expect "#167 the folder listing rejects size=abc as a bad request" \
  "$(p_code "${A_AUTH}" GET "${BASE_URL}/v3/files/folders/${P_FOLDER}/list?size=abc")" 400
S167_SEARCH_BAD=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d '{"searchString":"*"}' "${BASE_URL}/v3/search/files?start=abc")
p_expect "#167 the file search rejects start=abc as a bad request" "${S167_SEARCH_BAD}" 400
# An empty value is the parameter left out, for start as it always was for size.
S167_EMPTY=$(s167_get "?start=&size=" | s167_ids)
p_expect "#167 empty start and size mean the parameters were left out" "${S167_EMPTY}" "${S167_IDS}"

# Revoking the only grant removes it from all three surfaces at once, with no reindex.
D_REVOKE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  -d "{\"files\":{\"${D_NET}\":\"NETWORK\"},\"members\":{\"${P_UID3}\":null}}" \
  "${BASE_URL}/v3/files/sharing/members")
[[ "${D_REVOKE}" =~ ^2 ]] || api_fail "#165 direct-grant: revoke returned HTTP ${D_REVOKE}"
p_expect "after revoke the grantee GET is denied"      "$(p_code "${C_AUTH}" GET "${BASE_URL}/v3/networks/${D_NET}")" 401
p_expect "after revoke it is gone from their search"   "$(p_search "${C_AUTH}" "${D_NET}")" no
p_expect "after revoke it is gone from shared-with-me" "$(p_shared "${C_AUTH}")" no
p_expect "the owner still reaches it"                  "$(p_code "${A_AUTH}" GET "${BASE_URL}/v3/networks/${D_NET}")" 200

# ── write access to the destination folder, on every route that fills one (#235) ──
# Putting anything into a folder needs ownership of that folder or WRITE on it, and WRITE inherited
# from a folder above it counts. The routes used to disagree: the shortcut routes checked nothing,
# the folder routes read only the rows stored on the destination itself, and copying a network
# accepted only the destination's owner.
#
# Everything is aimed at W_SUB, which has no permission rows of its own. The grants sit one level
# up on W_ROOT, so the WRITE grantee's access to W_SUB is inherited: the case the folder routes and
# the network copy used to refuse.
w_uuid() { grep -oiE '"uuid"[[:space:]]*:[[:space:]]*"[0-9a-f-]{36}"' | grep -oiE '[0-9a-f-]{36}' | head -1 || true; }
w_send() { # auth method url json -> http code
  curl -s -o /dev/null -w '%{http_code}' -X "$2" -u "$1" -H 'Content-Type: application/json' -d "$4" "$3"
}
w_expect() { # label expected auth method url json
  # The status is captured by assignment before it is asserted on; see the note in p_expect.
  local code
  code=$(w_send "$3" "$4" "$5" "$6")
  p_expect "$1" "${code}" "$2"
}
w_make() { # auth url json -> uuid of what was created
  curl -s -X POST -u "$1" -H 'Content-Type: application/json' -d "$3" "$2" | w_uuid
}
w_rows_in() { # folder uuid -> live folders + shortcuts + networks directly inside it
  psql_ndex "SELECT (SELECT count(*) FROM core.folder WHERE parent='$1') + (SELECT count(*) FROM core.shortcut WHERE parent='$1') + (SELECT count(*) FROM core.network WHERE parent='$1')"
}
w_db_expect() { # label expected sql   (psql_ndex strips all whitespace from the answer)
  local got
  got=$(psql_ndex "$3")
  p_expect "$1" "${got}" "$2"
}

W_ROOT=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235"}')
[[ -n "${W_ROOT}" ]] || api_fail "#235: could not create the shared folder"
W_SUB=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" "{\"name\":\"write-check-235-sub\",\"parent\":\"${W_ROOT}\"}")
[[ -n "${W_SUB}" ]] || api_fail "#235: could not create the subfolder"
W_GRANT_HTTP=$(w_send "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/members" \
  "{\"files\":{\"${W_ROOT}\":\"FOLDER\"},\"members\":{\"${P_UID2}\":\"WRITE\",\"${P_UID3}\":\"READ\"}}")
[[ "${W_GRANT_HTTP}" =~ ^2 ]] || api_fail "#235: grant on the shared folder returned HTTP ${W_GRANT_HTTP}"

# Each caller's own folder and shortcut, at their own top level, to be moved or copied. The
# shortcuts point at a public network so that reading the target is never what decides the outcome.
w_fixture() { # auth label -> sets W_OWN_FOLDER and W_OWN_SC
  W_OWN_FOLDER=$(w_make "$1" "${BASE_URL}/v3/files/folders/" "{\"name\":\"w235-own-$2\"}")
  W_OWN_SC=$(w_make "$1" "${BASE_URL}/v3/files/shortcuts/" \
    "{\"name\":\"w235-own-sc-$2\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}")
  [[ -n "${W_OWN_FOLDER}" && -n "${W_OWN_SC}" ]] || api_fail "#235: could not create the $2 caller's own folder and shortcut"
}
# Runs all seven routes against W_SUB as one caller. Args: auth label created-code updated-code
w_all_routes() {
  local auth="$1" cls="$2" created="$3" updated="$4"
  # The v2 route first. A network set is a folder and its id is the folder's id, so adding a member
  # is creating a shortcut in that folder. The route skips a network the set already has a shortcut
  # to, and the routes below add shortcuts to this same network.
  w_expect "${cls}: add a network to the subfolder as a v2 network set" "${created}" \
    "${auth}" POST "${BASE_URL}/v2/networkset/${W_SUB}/members" "[\"${V3_PUB_UUID}\"]"
  w_expect "${cls}: create a folder in the subfolder" "${created}" \
    "${auth}" POST "${BASE_URL}/v3/files/folders/" "{\"name\":\"w235-new\",\"parent\":\"${W_SUB}\"}"
  w_expect "${cls}: move own folder into the subfolder" "${updated}" \
    "${auth}" PUT "${BASE_URL}/v3/files/folders/${W_OWN_FOLDER}" "{\"parent\":\"${W_SUB}\"}"
  w_expect "${cls}: create a shortcut in the subfolder" "${created}" \
    "${auth}" POST "${BASE_URL}/v3/files/shortcuts/" \
    "{\"name\":\"w235-new-sc\",\"parent\":\"${W_SUB}\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}"
  w_expect "${cls}: copy own shortcut into the subfolder" "${created}" \
    "${auth}" POST "${BASE_URL}/v3/files/copy" \
    "{\"fileId\":\"${W_OWN_SC}\",\"type\":\"SHORTCUT\",\"targetId\":\"${W_SUB}\"}"
  w_expect "${cls}: move own shortcut into the subfolder" "${updated}" \
    "${auth}" PUT "${BASE_URL}/v3/files/shortcuts/${W_OWN_SC}" "{\"parent\":\"${W_SUB}\"}"
  w_expect "${cls}: copy a network into the subfolder" "${created}" \
    "${auth}" POST "${BASE_URL}/v3/files/copy" \
    "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${W_SUB}\"}"
}

# Refusals first, so the row count below can show that a 401 really wrote nothing.
w_fixture "${C_AUTH}" read
w_all_routes "${C_AUTH}" "READ grantee" 401 401
w_fixture "${D_AUTH}" none
w_all_routes "${D_AUTH}" "no-grant user" 401 401
p_expect "the refused requests put nothing into the subfolder" "$(w_rows_in "${W_SUB}")" 0

# A destination that does not exist, or is in the trash, is refused the same way. Before the check
# the first of these reached the foreign key and answered 500, and the second was accepted.
w_expect "a shortcut cannot be created in a folder that does not exist" 401 \
  "${D_AUTH}" POST "${BASE_URL}/v3/files/shortcuts/" \
  "{\"name\":\"w235-nowhere\",\"parent\":\"00000000-0000-0000-0000-000000000235\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}"
W_TRASHED=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" "{\"name\":\"write-check-235-trashed\",\"parent\":\"${W_ROOT}\"}")
[[ -n "${W_TRASHED}" ]] || api_fail "#235: could not create the folder to trash"
p_expect "owner trashes a folder" "$(p_code "${A_AUTH}" DELETE "${BASE_URL}/v3/files/folders/${W_TRASHED}")" 204
w_expect "its owner cannot create a shortcut in a folder that is in the trash" 401 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/shortcuts/" \
  "{\"name\":\"w235-in-trash\",\"parent\":\"${W_TRASHED}\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}"
w_expect "its owner cannot add a network to it as a v2 network set either" 401 \
  "${A_AUTH}" POST "${BASE_URL}/v2/networkset/${W_TRASHED}/members" "[\"${V3_PUB_UUID}\"]"
p_expect "nothing was put into the trashed folder" "$(w_rows_in "${W_TRASHED}")" 0

# The WRITE grantee, whose access to the subfolder is inherited, is let through on every route.
w_fixture "${B_AUTH}" write
w_all_routes "${B_AUTH}" "WRITE grantee, inherited" 201 204
# 2 folders (created, moved) + 4 shortcuts (v2 member, created, copied, moved) + 1 network (copied)
p_expect "all seven of the WRITE grantee's items are in the subfolder" "$(w_rows_in "${W_SUB}")" 7
# The v2 route used to accept only the folder's owner. The grantee's member is their own shortcut.
w_db_expect "all four shortcuts in the subfolder belong to the WRITE grantee" 4 \
  "SELECT count(*) FROM core.shortcut WHERE parent='${W_SUB}' AND owneruuid='${P_UID2}' AND is_deleted=false"

# ── what the rule must leave alone once the grant is gone (#235) ──
# The check is on a destination. Items stay where they are when their owner loses WRITE on the
# folder around them, and the owner must still be able to work on them there.
w_transfer() { # label auth network-uuid new-owner-uuid
  w_expect "$1" 204 "$2" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"$3\"],\"newOwner\":\"$4\"}"
}

# Two more networks of the WRITE grantee's in the subfolder, to be handed to the folder's owner:
# one while the grantee can still write there, one after.
W_NET_KEEP=$(w_make "${B_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${W_SUB}\"}")
W_NET_LOST=$(w_make "${B_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${W_SUB}\"}")
[[ -n "${W_NET_KEEP}" && -n "${W_NET_LOST}" ]] || api_fail "#235: could not copy the networks to transfer"
wait_for_task_queue_drain "the #235 networks to transfer"

# Transferring a network leaves its old owner a shortcut where the network was. While they can
# write to that folder, that is where it goes.
w_transfer "WRITE grantee transfers a network out of the subfolder" "${B_AUTH}" "${W_NET_KEEP}" "${P_UID1}"
w_db_expect "their shortcut to it is created in the subfolder" "${W_SUB}" \
  "SELECT COALESCE(parent::text,'top') FROM core.shortcut WHERE target='${W_NET_KEEP}' AND owneruuid='${P_UID2}'"

W_REVOKE_HTTP=$(w_send "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/members" \
  "{\"files\":{\"${W_ROOT}\":\"FOLDER\"},\"members\":{\"${P_UID2}\":null}}")
[[ "${W_REVOKE_HTTP}" =~ ^2 ]] || api_fail "#235: revoking the WRITE grant returned HTTP ${W_REVOKE_HTTP}"
w_expect "after the revoke the former grantee cannot create a folder in the subfolder" 401 \
  "${B_AUTH}" POST "${BASE_URL}/v3/files/folders/" "{\"name\":\"w235-too-late\",\"parent\":\"${W_SUB}\"}"

# A rename can arrive two ways: with the parent left out, or with the parent the client read sent
# back unchanged. Neither is a placement. The second was refused with 401 while the check ran on
# every request that named a parent.
w_expect "former grantee renames own shortcut in the subfolder, parent omitted" 204 \
  "${B_AUTH}" PUT "${BASE_URL}/v3/files/shortcuts/${W_OWN_SC}" '{"name":"w235-sc-renamed-1"}'
w_expect "former grantee renames own shortcut in the subfolder, unchanged parent sent" 204 \
  "${B_AUTH}" PUT "${BASE_URL}/v3/files/shortcuts/${W_OWN_SC}" "{\"name\":\"w235-sc-renamed-2\",\"parent\":\"${W_SUB}\"}"
w_db_expect "the shortcut carries the second name and has not moved" "w235-sc-renamed-2|${W_SUB}" \
  "SELECT name || '|' || parent FROM core.shortcut WHERE \\\"UUID\\\"='${W_OWN_SC}'"
w_expect "former grantee renames own folder in the subfolder, parent omitted" 204 \
  "${B_AUTH}" PUT "${BASE_URL}/v3/files/folders/${W_OWN_FOLDER}" '{"name":"w235-folder-renamed-1"}'
w_expect "former grantee renames own folder in the subfolder, unchanged parent sent" 204 \
  "${B_AUTH}" PUT "${BASE_URL}/v3/files/folders/${W_OWN_FOLDER}" "{\"name\":\"w235-folder-renamed-2\",\"parent\":\"${W_SUB}\"}"
w_db_expect "the folder carries the second name and has not moved" "w235-folder-renamed-2|${W_SUB}" \
  "SELECT name || '|' || parent FROM core.folder WHERE \\\"UUID\\\"='${W_OWN_FOLDER}'"
# A parent that differs from the stored one is still a placement, and still refused.
w_expect "former grantee cannot move the shortcut on to another folder they cannot write to" 401 \
  "${B_AUTH}" PUT "${BASE_URL}/v3/files/shortcuts/${W_OWN_SC}" "{\"parent\":\"${W_ROOT}\"}"
w_expect "former grantee cannot move the folder on to another folder they cannot write to" 401 \
  "${B_AUTH}" PUT "${BASE_URL}/v3/files/folders/${W_OWN_FOLDER}" "{\"parent\":\"${W_ROOT}\"}"
w_db_expect "the refused moves moved nothing into the shared root" 0 \
  "SELECT (SELECT count(*) FROM core.shortcut WHERE parent='${W_ROOT}') + (SELECT count(*) FROM core.folder WHERE parent='${W_ROOT}' AND owneruuid='${P_UID2}')"

# The same transfer after the revoke. The shortcut is a new item and the old owner may no longer
# put one in that folder, so it goes to the top level of their account instead of being lost.
w_transfer "former grantee transfers the network still sitting in the subfolder" "${B_AUTH}" "${W_NET_LOST}" "${P_UID1}"
w_db_expect "their shortcut to it is created at their top level" "top" \
  "SELECT COALESCE(parent::text,'top') FROM core.shortcut WHERE target='${W_NET_LOST}' AND owneruuid='${P_UID2}'"
w_db_expect "exactly one shortcut was created for it" 1 \
  "SELECT count(*) FROM core.shortcut WHERE target='${W_NET_LOST}'"
w_db_expect "the network itself went to its new owner's top level" "${P_UID1}|top" \
  "SELECT owneruuid || '|' || COALESCE(parent::text,'top') FROM core.network WHERE \\\"UUID\\\"='${W_NET_LOST}'"
wait_for_task_queue_drain "the #235 transfers"

# ── placing a network and deleting its folder at the same time (#235) ──
# A network copy authorizes the folder, copies the files, and writes the parent last, so the folder
# can be trashed in between. The write locks the live folder row and checks again, and a delete
# locks the folders it covers before it reads what they hold. Each case below holds one side open
# in a psql transaction and sends the other through the API: the request has to wait for the
# transaction, and then act on what it committed.
#
# A transaction that stands in for the trashing of a folder sets trashed_at as the server does. A
# trash root without one violates folder_trash_root_has_trashed_at (3.1.0), and w_hold discards
# psql's output, so the only sign would be "never got as far as holding its locks".
W_HOLD_SECONDS=10
w_holders() { psql_ndex "SELECT count(*) FROM pg_stat_activity WHERE wait_event = 'PgSleep' AND query LIKE '%w235-hold%'"; }
w_hold() { # sql [sql-after-the-wait] -> returns once a background transaction has run the first and is holding its locks
  local waited=0 after="${2:-SELECT 1}"
  docker exec "${CONTAINER_NAME}" bash -c "
    DB_USER=\$(grep '^NdexDBUsername=' /apps/ndex/config/ndex.properties | cut -d= -f2-)
    DB_PASS=\$(grep '^NdexDBDBPassword=' /apps/ndex/config/ndex.properties | cut -d= -f2-)
    PGPASSWORD=\"\$DB_PASS\" psql -q -h 127.0.0.1 -p 5432 -U \"\$DB_USER\" -d ndex -c \"BEGIN; $1; SELECT pg_sleep(${W_HOLD_SECONDS}) /* w235-hold */; ${after}; COMMIT;\"
  " >/dev/null 2>&1 &
  W_HOLD_PID=$!
  until [[ "$(w_holders)" == "1" ]]; do
    [[ ${waited} -ge 20 ]] && api_fail "#235: the background transaction never got as far as holding its locks"
    sleep 1; (( waited += 1 )) || true
  done
}
w_released() { # label -> the request that just returned cannot have returned before the commit
  local holders
  holders=$(w_holders)
  p_expect "$1" "${holders}" 0
  wait "${W_HOLD_PID}" || true
}
w_staged_dirs() {
  docker exec "${CONTAINER_NAME}" bash -c 'ls "$(grep "^NdexRoot=" /apps/ndex/config/ndex.properties | cut -d= -f2-)/data" | wc -l' | tr -d '[:space:]'
}

# 1. The folder is trashed while a copy into it is under way. The trashing is not committed when
#    the copy starts, so the copy's first check passes; its last step must then refuse.
W_RACE=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-race"}')
[[ -n "${W_RACE}" ]] || api_fail "#235: could not create the folder to trash during a copy"
W_NETS_BEFORE=$(psql_ndex "SELECT count(*) FROM core.network")
W_DIRS_BEFORE=$(w_staged_dirs)
w_hold "UPDATE core.folder SET is_deleted = true, show_in_trash = true, trashed_at = localtimestamp WHERE \\\"UUID\\\" = '${W_RACE}'"
w_expect "a copy into a folder that is trashed while the copy runs is refused" 401 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${W_RACE}\"}"
w_released "it was refused only once the trashing had committed"
w_db_expect "the folder is in the trash" t "SELECT is_deleted FROM core.folder WHERE \\\"UUID\\\"='${W_RACE}'"
w_db_expect "no network was left inside the trashed folder" 0 "SELECT count(*) FROM core.network WHERE parent='${W_RACE}'"
w_db_expect "the refused copy left no network row behind" "${W_NETS_BEFORE}" "SELECT count(*) FROM core.network"
W_DIRS_AFTER=$(w_staged_dirs)
p_expect "the refused copy left no staged files behind" "${W_DIRS_AFTER}" "${W_DIRS_BEFORE}"

# 2. The other order: a placement holds the folder, as lockFolderIfWritable does, and has put
#    a network into it but not committed. Deleting the folder must wait, and then see the network.
W_DEL=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-delete"}')
W_NET_A1=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
W_NET_A2=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
[[ -n "${W_DEL}" && -n "${W_NET_A1}" && -n "${W_NET_A2}" ]] || api_fail "#235: could not create the folder and networks for the delete cases"
wait_for_task_queue_drain "the #235 networks to place"
w_place_held() { # network uuid
  w_hold "SELECT 1 FROM core.folder WHERE \\\"UUID\\\" = '${W_DEL}' AND is_deleted = false FOR SHARE; UPDATE core.network SET parent = '${W_DEL}' WHERE \\\"UUID\\\" = '$1'"
}

#    Without force the folder has to be empty. It is not, once the placement commits.
w_place_held "${W_NET_A1}"
W_DEL_HTTP=$(p_code "${A_AUTH}" DELETE "${BASE_URL}/v3/files/folders/${W_DEL}")
w_released "deleting a folder waits for a placement into it to commit"
[[ ! "${W_DEL_HTTP}" =~ ^2 ]] || api_fail "#235: a folder that had just received a network was deleted as empty (HTTP ${W_DEL_HTTP})"
api_pass "the delete then finds the folder is not empty and is refused (HTTP ${W_DEL_HTTP})"
w_db_expect "the folder is still live, with the network live inside it" "0|0" \
  "SELECT f.is_deleted::int || '|' || n.is_deleted::int FROM core.folder f JOIN core.network n ON n.parent = f.\\\"UUID\\\" WHERE f.\\\"UUID\\\"='${W_DEL}' AND n.\\\"UUID\\\"='${W_NET_A1}'"

#    With force the delete takes its contents with it, and that has to include the late arrival.
w_place_held "${W_NET_A2}"
W_DEL_HTTP=$(p_code "${A_AUTH}" DELETE "${BASE_URL}/v3/files/folders/${W_DEL}?force=true")
w_released "force-deleting a folder waits for a placement into it to commit"
p_expect "the force delete then goes through" "${W_DEL_HTTP}" 204
w_db_expect "both networks went into the trash with the folder, none left live inside it" "2|0" \
  "SELECT count(*) || '|' || count(*) FILTER (WHERE NOT is_deleted) FROM core.network WHERE parent='${W_DEL}'"
w_db_expect "the folder is in the trash" t "SELECT is_deleted FROM core.folder WHERE \\\"UUID\\\"='${W_DEL}'"

# 3. A rename that sends back the parent it read, while another request moves the item. The move
#    is held uncommitted, so the rename reads the old parent and takes the request for a rename.
#    It must then write the name only: writing the parent back would undo the move.
W_MV_FROM=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-move-from"}')
W_MV_TO=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-move-to"}')
[[ -n "${W_MV_FROM}" && -n "${W_MV_TO}" ]] || api_fail "#235: could not create the folders for the rename cases"
W_MV_SC=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/shortcuts/" \
  "{\"name\":\"w235-to-rename\",\"parent\":\"${W_MV_FROM}\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}")
W_MV_F=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" "{\"name\":\"w235-to-rename\",\"parent\":\"${W_MV_FROM}\"}")
[[ -n "${W_MV_SC}" && -n "${W_MV_F}" ]] || api_fail "#235: could not create the shortcut and folder to rename"

w_hold "UPDATE core.shortcut SET parent = '${W_MV_TO}' WHERE \\\"UUID\\\" = '${W_MV_SC}'"
w_expect "a shortcut is renamed, with its old parent sent back, while it is being moved" 204 \
  "${A_AUTH}" PUT "${BASE_URL}/v3/files/shortcuts/${W_MV_SC}" "{\"name\":\"w235-raced-sc\",\"parent\":\"${W_MV_FROM}\"}"
w_released "the rename waited for the move to commit"
w_db_expect "the shortcut is renamed and the move is kept" "w235-raced-sc|${W_MV_TO}" \
  "SELECT name || '|' || parent FROM core.shortcut WHERE \\\"UUID\\\"='${W_MV_SC}'"

w_hold "UPDATE core.folder SET parent = '${W_MV_TO}' WHERE \\\"UUID\\\" = '${W_MV_F}'"
w_expect "a folder is renamed, with its old parent sent back, while it is being moved" 204 \
  "${A_AUTH}" PUT "${BASE_URL}/v3/files/folders/${W_MV_F}" "{\"name\":\"w235-raced-folder\",\"parent\":\"${W_MV_FROM}\"}"
w_released "the rename waited for the move to commit"
w_db_expect "the folder is renamed and the move is kept" "w235-raced-folder|${W_MV_TO}" \
  "SELECT name || '|' || parent FROM core.folder WHERE \\\"UUID\\\"='${W_MV_F}'"

# 4. The folder a network sits in is trashed while the network is being transferred. The transfer
#    locks that folder before it writes anything, so it waits for the trashing, then finds the
#    folder gone and puts the old owner's shortcut at their top level. Until #236 the shortcut was
#    written in a second transaction, after the transfer had been committed, and that transaction
#    had to decide again.
W_TR=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-transfer"}')
[[ -n "${W_TR}" ]] || api_fail "#235: could not create the folder to trash during a transfer"
W_TR_NET=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${W_TR}\"}")
[[ -n "${W_TR_NET}" ]] || api_fail "#235: could not copy the network to transfer"
wait_for_task_queue_drain "the #235 network to transfer during a trashing"
w_hold "UPDATE core.folder SET is_deleted = true, show_in_trash = true, trashed_at = localtimestamp WHERE \\\"UUID\\\" = '${W_TR}'"
w_transfer "a network is transferred while the folder it sits in is being trashed" "${A_AUTH}" "${W_TR_NET}" "${P_UID2}"
w_released "the shortcut was written only once the trashing had committed"
w_db_expect "the old owner's shortcut is at their top level, not inside the trashed folder" "top" \
  "SELECT COALESCE(parent::text,'top') FROM core.shortcut WHERE target='${W_TR_NET}' AND owneruuid='${P_UID1}'"
w_db_expect "the network went to its new owner" "${P_UID2}|top" \
  "SELECT owneruuid || '|' || COALESCE(parent::text,'top') FROM core.network WHERE \\\"UUID\\\"='${W_TR_NET}'"

# 5. Every other route that puts an item into a folder, against a folder that is trashed while the
#    request is in flight. The first check runs on its own connection and passes, because the
#    trashing is not committed yet. The folder's row is still there afterwards, so the insert or
#    update would be accepted: only the check made in the writing transaction can refuse it.
w_into_folder_being_trashed() { # label auth method url json   (__DEST__ in url and json is the folder)
  local dest rows
  dest=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-going"}')
  [[ -n "${dest}" ]] || api_fail "#235: could not create a folder to trash ($1)"
  w_hold "UPDATE core.folder SET is_deleted = true, show_in_trash = true, trashed_at = localtimestamp WHERE \\\"UUID\\\" = '${dest}'"
  w_expect "$1 a folder that is trashed meanwhile is refused" 401 "$2" "$3" "${4//__DEST__/${dest}}" "${5//__DEST__/${dest}}"
  w_released "it was refused only once the trashing had committed"
  rows=$(w_rows_in "${dest}")
  p_expect "nothing was put into the trashed folder" "${rows}" 0
}
W_BM_NET=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
[[ -n "${W_BM_NET}" ]] || api_fail "#235: could not copy the network to move"
wait_for_task_queue_drain "the #235 network to move"

w_into_folder_being_trashed "creating a shortcut in" "${A_AUTH}" POST "${BASE_URL}/v3/files/shortcuts/" \
  "{\"name\":\"w235-late-sc\",\"parent\":\"__DEST__\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}"
w_into_folder_being_trashed "copying a shortcut into" "${A_AUTH}" POST "${BASE_URL}/v3/files/copy" \
  "{\"fileId\":\"${W_MV_SC}\",\"type\":\"SHORTCUT\",\"targetId\":\"__DEST__\"}"
w_into_folder_being_trashed "moving a shortcut into" "${A_AUTH}" PUT "${BASE_URL}/v3/files/shortcuts/${W_MV_SC}" \
  "{\"parent\":\"__DEST__\"}"
w_into_folder_being_trashed "creating a folder in" "${A_AUTH}" POST "${BASE_URL}/v3/files/folders/" \
  "{\"name\":\"w235-late-folder\",\"parent\":\"__DEST__\"}"
w_into_folder_being_trashed "moving a folder into" "${A_AUTH}" PUT "${BASE_URL}/v3/files/folders/${W_MV_F}" \
  "{\"parent\":\"__DEST__\"}"
w_into_folder_being_trashed "moving a network into" "${A_AUTH}" POST "${BASE_URL}/v3/batch/networks/move" \
  "{\"targetFolder\":\"__DEST__\",\"networks\":[\"${W_BM_NET}\"]}"
w_into_folder_being_trashed "adding a network to a v2 network set in" "${A_AUTH}" POST "${BASE_URL}/v2/networkset/__DEST__/members" \
  "[\"${V3_PUB_UUID}\"]"
w_db_expect "the refused moves left the shortcut and the folder where they were" "${W_MV_TO}|${W_MV_TO}" \
  "SELECT (SELECT parent FROM core.shortcut WHERE \\\"UUID\\\"='${W_MV_SC}') || '|' || (SELECT parent FROM core.folder WHERE \\\"UUID\\\"='${W_MV_F}')"

#    Uploading a network into a folder: the entry and its folder are written in one transaction
#    now, so a refusal leaves no network at the top level and no stored upload.
W_UP=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-upload"}')
[[ -n "${W_UP}" ]] || api_fail "#235: could not create the folder to trash during an upload"
W_NETS_BEFORE=$(psql_ndex "SELECT count(*) FROM core.network")
W_DIRS_BEFORE=$(w_staged_dirs)
w_hold "UPDATE core.folder SET is_deleted = true, show_in_trash = true, trashed_at = localtimestamp WHERE \\\"UUID\\\" = '${W_UP}'"
W_UP_HTTP=$(curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' \
  --data-binary "@${FIXTURES_DIR}/C. burnetii Network.cx2" "${BASE_URL}/v3/networks?folderId=${W_UP}")
p_expect "uploading a network into a folder that is trashed meanwhile is refused" "${W_UP_HTTP}" 401
w_released "it was refused only once the trashing had committed"
w_db_expect "the refused upload left no network row behind" "${W_NETS_BEFORE}" "SELECT count(*) FROM core.network"
W_DIRS_AFTER=$(w_staged_dirs)
p_expect "the refused upload left no stored file behind" "${W_DIRS_AFTER}" "${W_DIRS_BEFORE}"

# 6. Lock order. A forced delete locks the folder first and then, as it trashes each network, the
#    row of that network's owner (the storage triggers on network update it). Copying a network
#    inserts the clone, which locks the copier's row through the same triggers. If the copy locked
#    the folder after that insert, the two would hold one lock each and wait for the other, and
#    PostgreSQL would abort one of them. The transaction held here takes the delete's locks in the
#    delete's order: the folder, then the copier's row. The marker it writes last is only there
#    if it was not the one aborted.
W_LO=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"write-check-235-lock-order"}')
[[ -n "${W_LO}" ]] || api_fail "#235: could not create the folder for the lock-order case"
w_hold "SELECT 1 FROM core.folder WHERE \\\"UUID\\\" = '${W_LO}' FOR UPDATE" \
  "UPDATE core.ndex_user SET storage_usage = storage_usage WHERE \\\"UUID\\\" = '${P_UID1}'; UPDATE core.folder SET description = 'w235-not-aborted' WHERE \\\"UUID\\\" = '${W_LO}'"
w_expect "a copy into a folder goes through while the folder and then the copier's row are locked" 201 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${W_LO}\"}"
w_released "the copy waited for the folder"
w_db_expect "the transaction holding the folder was not aborted by a deadlock" "w235-not-aborted" \
  "SELECT description FROM core.folder WHERE \\\"UUID\\\"='${W_LO}'"
w_db_expect "the copied network is in the folder" 1 "SELECT count(*) FROM core.network WHERE parent='${W_LO}' AND is_deleted=false"

# The copied network is indexed in the background; let that finish before the server is restarted below.
wait_for_task_queue_drain "the #235 network copies and the folder delete"

# ── an upload that fails before its commit leaves no stored file (#241) ──
# An upload stores its file under data/<uuid> first and creates the network row afterwards. The file
# used to be removed only when the folder check refused the upload, which is the last case of 5
# above. Any other failure rolled the row back and left the file on disk with nothing referring to
# it.
#
# The failure here is a database error, brought about with a constraint the upload's own write
# violates. NOT VALID applies a constraint to new and changed rows only, and each constraint below
# is one that no row but the upload's can violate. The queue was drained just above, so no
# background task is writing to core.network while a constraint is in place.
u_upload() { # json|multipart file [folder uuid] -> http code
  local url="${BASE_URL}/v3/networks${3:+?folderId=$3}"
  if [[ "$1" == multipart ]]; then
    curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -F "CXNetworkStream=@$2;type=application/json" "${url}"
  else
    curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' --data-binary "@$2" "${url}"
  fi
}
u_constraints() { psql_ndex "SELECT count(*) FROM pg_constraint WHERE conname LIKE 'it241_%'"; }
U_FILE="${FIXTURES_DIR}/C. burnetii Network.cx2"
U_F=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"upload-241"}')
[[ -n "${U_F}" ]] || api_fail "#241: could not create the folder to upload into"
U_NETS_BEFORE=$(psql_ndex "SELECT count(*) FROM core.network")
U_DIRS_BEFORE=$(w_staged_dirs)

# 1. The row is inserted and its folder cannot be set. Before the entry and its folder were one
#    transaction (#237) this left the network at the top level with its file. The row is rolled
#    back now, so the file has to go with it. Once as a JSON body and once as multipart/form-data:
#    the two store the file in different code and create the entry in the same.
for U_KIND in json multipart; do
  psql_ndex "ALTER TABLE core.network ADD CONSTRAINT it241_no_parent CHECK (parent IS DISTINCT FROM '${U_F}') NOT VALID" >/dev/null
  U_ADDED=$(u_constraints)
  U_HTTP=$(u_upload "${U_KIND}" "${U_FILE}" "${U_F}")
  psql_ndex "ALTER TABLE core.network DROP CONSTRAINT it241_no_parent" >/dev/null
  p_expect "the constraint that keeps a network out of the folder was in place (${U_KIND})" "${U_ADDED}" 1
  p_expect "and is removed again (${U_KIND})" "$(u_constraints)" 0
  p_expect "an upload whose folder cannot be set fails (${U_KIND})" "${U_HTTP}" 500
  w_db_expect "it left no network row behind (${U_KIND})" "${U_NETS_BEFORE}" "SELECT count(*) FROM core.network"
  U_DIRS_AFTER=$(w_staged_dirs)
  p_expect "and no stored file (${U_KIND})" "${U_DIRS_AFTER}" "${U_DIRS_BEFORE}"
done

# 2. The row cannot be inserted at all, in an upload to the top level. The constraint refuses a
#    network by the size of its file. The body is not a network anyone could have stored: nothing
#    reads it, because the entry is refused before a loading task is queued.
U_BODY='[{"CXVersion":"2.0","hasFragments":false}]'
U_SIZE=${#U_BODY}
w_db_expect "no network has the file size the next constraint refuses" 0 \
  "SELECT count(*) FROM core.network WHERE cx2_file_size = ${U_SIZE}"
psql_ndex "ALTER TABLE core.network ADD CONSTRAINT it241_no_insert CHECK (cx2_file_size <> ${U_SIZE}) NOT VALID" >/dev/null
U_ADDED=$(u_constraints)
U_HTTP=$(w_send "${A_AUTH}" POST "${BASE_URL}/v3/networks" "${U_BODY}")
psql_ndex "ALTER TABLE core.network DROP CONSTRAINT it241_no_insert" >/dev/null
p_expect "the constraint that keeps the network row from being inserted was in place" "${U_ADDED}" 1
p_expect "and is removed again" "$(u_constraints)" 0
p_expect "an upload whose network row cannot be inserted fails" "${U_HTTP}" 500
w_db_expect "it left no network row behind" "${U_NETS_BEFORE}" "SELECT count(*) FROM core.network"
U_DIRS_AFTER=$(w_staged_dirs)
p_expect "and no stored file" "${U_DIRS_AFTER}" "${U_DIRS_BEFORE}"

# 3. The uploads of 1 with nothing in their way. They show that it was the constraint that failed
#    them, and that the count of stored files does go up when a file stays.
for U_KIND in json multipart; do
  U_HTTP=$(u_upload "${U_KIND}" "${U_FILE}" "${U_F}")
  p_expect "the same upload succeeds once nothing stops it (${U_KIND})" "${U_HTTP}" 201
done
w_db_expect "both networks are in the folder" 2 "SELECT count(*) FROM core.network WHERE parent='${U_F}' AND is_deleted=false"
U_DIRS_AFTER=$(w_staged_dirs)
p_expect "and each kept its stored file" "${U_DIRS_AFTER}" "$(( U_DIRS_BEFORE + 2 ))"
wait_for_task_queue_drain "the #241 uploads"

# ── moving files of any type in one request, and back to the top level (#234) ──
# Since 3.0.8 a PUT on a folder or a shortcut leaves it where it is when parent is left out or null,
# so that a rename does not move it. That had also been the only way to ask for the top level, and
# nothing replaced it. POST /v3/batch/files/move names the destination in targetFolder, where null is
# the top level, and takes networks, folders and shortcuts in one request and one transaction.
M_MOVE="${BASE_URL}/v3/batch/files/move"
m_parent() { # table uuid -> uuid of the live row's parent, or "top"
  psql_ndex "SELECT COALESCE(parent::text,'top') FROM core.$1 WHERE \\\"UUID\\\"='$2' AND is_deleted=false"
}
m_in_home() { # auth uuid... -> yes if the caller's home listing shows every one of them
  local body id
  body=$(curl -s -u "$1" "${BASE_URL}/v3/files/folders/home/list")
  shift
  for id in "$@"; do
    grep -q "${id}" <<<"${body}" || { echo no; return 0; }
  done
  echo yes
}
m_sorts_before() { # uuid uuid -> true if the first sorts before the second in java.util.UUID.compareTo
  # The route writes the files of a request in that order. It compares each half of a UUID as a
  # signed 64-bit number, and so does shell arithmetic: a half whose top bit is set is negative in
  # both, and sorts first.
  local a="${1//-/}" b="${2//-/}"
  local a_hi=$(( 16#${a:0:16} )) b_hi=$(( 16#${b:0:16} ))
  local a_lo=$(( 16#${a:16:16} )) b_lo=$(( 16#${b:16:16} ))
  if (( a_hi != b_hi )); then
    if (( a_hi < b_hi )); then return 0; else return 1; fi
  fi
  if (( a_lo < b_lo )); then return 0; else return 1; fi
}

M_BOX=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"move-234-box"}')
M_F=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" "{\"name\":\"move-234-folder\",\"parent\":\"${M_BOX}\"}")
M_INNER=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" "{\"name\":\"move-234-inner\",\"parent\":\"${M_F}\"}")
M_SC=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/shortcuts/" \
  "{\"name\":\"move-234-sc\",\"parent\":\"${M_BOX}\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}")
M_NET=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${M_BOX}\"}")
[[ -n "${M_BOX}" && -n "${M_F}" && -n "${M_INNER}" && -n "${M_SC}" && -n "${M_NET}" ]] \
  || api_fail "#234: could not create the folder, subfolder, shortcut and network to move"
M_ALL="\"${M_F}\":\"FOLDER\",\"${M_SC}\":\"SHORTCUT\",\"${M_NET}\":\"NETWORK\""

# What the issue reported, and what stays true: a PUT cannot ask for the top level.
w_expect "a PUT on a folder with a null parent is still accepted" 204 \
  "${A_AUTH}" PUT "${BASE_URL}/v3/files/folders/${M_F}" '{"parent":null}'
p_expect "and still leaves the folder where it is" "$(m_parent folder "${M_F}")" "${M_BOX}"

# The new request: three types, one request, to the top level.
w_expect "a folder, a shortcut and a network move to the top level in one request" 204 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":null,\"files\":{${M_ALL}}}"
p_expect "the folder is at the top level"   "$(m_parent folder "${M_F}")" top
p_expect "the shortcut is at the top level" "$(m_parent shortcut "${M_SC}")" top
p_expect "the network is at the top level"  "$(m_parent network "${M_NET}")" top
p_expect "the folder took what it holds with it" "$(m_parent folder "${M_INNER}")" "${M_F}"
p_expect "nothing is left in the folder they came from" "$(w_rows_in "${M_BOX}")" 0
p_expect "the owner's home listing shows all three" "$(m_in_home "${A_AUTH}" "${M_F}" "${M_SC}" "${M_NET}")" yes

# The same request moves into a folder.
w_expect "the same three move into a folder in one request" 204 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_BOX}\",\"files\":{${M_ALL}}}"
p_expect "all three are in that folder" "$(w_rows_in "${M_BOX}")" 3
w_expect "leaving targetFolder out means the top level too" 204 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"files\":{\"${M_SC}\":\"SHORTCUT\"}}"
p_expect "the shortcut is back at the top level" "$(m_parent shortcut "${M_SC}")" top

# A folder cannot go into itself or into a folder inside it.
w_expect "a folder cannot be moved into a folder inside it" 400 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_INNER}\",\"files\":{\"${M_F}\":\"FOLDER\"}}"
w_expect "a folder cannot be moved into itself" 400 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_F}\",\"files\":{\"${M_F}\":\"FOLDER\"}}"
p_expect "the refused moves left the folder where it was" "$(m_parent folder "${M_F}")" "${M_BOX}"

# All or nothing. The shortcut is the caller's and could move; the other folder is not theirs.
#
# The shortcut has to be written before the folder is refused. The route takes the files in the
# order of their UUIDs, whatever the order in the body. If the folder came first, the request would
# be refused with nothing written, and this would pass on a server that does not take a write back.
# So the two are made one after the other, and their order is checked before the request is sent.
# A later UUID usually sorts later, because these are time-based. Once in about seven minutes the
# field they are sorted on passes its top bit and the order turns over; a pair made across that
# moment is made again.
M_OWN=""
M_NOT_MINE=""
for M_TRY in 1 2; do
  M_OWN=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/shortcuts/" \
    "{\"name\":\"move-234-own-${M_TRY}\",\"target\":\"${V3_PUB_UUID}\",\"targetType\":\"NETWORK\"}")
  M_NOT_MINE=$(w_make "${D_AUTH}" "${BASE_URL}/v3/files/folders/" "{\"name\":\"move-234-not-mine-${M_TRY}\"}")
  [[ -n "${M_OWN}" && -n "${M_NOT_MINE}" ]] \
    || api_fail "#234: could not create the caller's shortcut and another user's folder"
  if m_sorts_before "${M_OWN}" "${M_NOT_MINE}"; then break; fi
done
M_ORDER=no
if m_sorts_before "${M_OWN}" "${M_NOT_MINE}"; then M_ORDER=yes; fi
p_expect "the caller's shortcut is taken before the other user's folder" "${M_ORDER}" yes
p_expect "the caller's shortcut starts at the top level" "$(m_parent shortcut "${M_OWN}")" top
w_expect "a request naming a file the caller does not own is refused" 401 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_BOX}\",\"files\":{\"${M_OWN}\":\"SHORTCUT\",\"${M_NOT_MINE}\":\"FOLDER\"}}"
p_expect "and moves none of the caller's own files either" "$(m_parent shortcut "${M_OWN}")" top
p_expect "the other user's folder is where it was" "$(m_parent folder "${M_NOT_MINE}")" top
w_expect "a file given as another type is refused the same way" 401 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_BOX}\",\"files\":{\"${M_SC}\":\"FOLDER\"}}"
p_expect "the folder holds what it held before the refused requests" "$(w_rows_in "${M_BOX}")" 2

# The destination follows the rule of #235: own it, or hold WRITE on it.
M_SHARED=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"move-234-shared"}')
[[ -n "${M_SHARED}" ]] || api_fail "#234: could not create the shared folder"
M_GRANT_HTTP=$(w_send "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/members" \
  "{\"files\":{\"${M_SHARED}\":\"FOLDER\"},\"members\":{\"${P_UID2}\":\"WRITE\",\"${P_UID3}\":\"READ\"}}")
[[ "${M_GRANT_HTTP}" =~ ^2 ]] || api_fail "#234: grant on the shared folder returned HTTP ${M_GRANT_HTTP}"
M_B_F=$(w_make "${B_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"move-234-writer"}')
M_C_F=$(w_make "${C_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"move-234-reader"}')
[[ -n "${M_B_F}" && -n "${M_C_F}" ]] || api_fail "#234: could not create the grantees' own folders"
w_expect "READ on the destination is not enough to move a folder into it" 401 \
  "${C_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_SHARED}\",\"files\":{\"${M_C_F}\":\"FOLDER\"}}"
w_expect "no grant on the destination is refused" 401 \
  "${D_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_SHARED}\",\"files\":{\"${M_NOT_MINE}\":\"FOLDER\"}}"
w_expect "WRITE on the destination is enough" 204 \
  "${B_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_SHARED}\",\"files\":{\"${M_B_F}\":\"FOLDER\"}}"
p_expect "only the WRITE grantee's folder went into the shared folder" "$(w_rows_in "${M_SHARED}")" 1
w_expect "the shared folder's owner cannot move another user's folder out of it" 401 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":null,\"files\":{\"${M_B_F}\":\"FOLDER\"}}"
w_expect "its own owner can take it back to their top level" 204 \
  "${B_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":null,\"files\":{\"${M_B_F}\":\"FOLDER\"}}"
p_expect "it is at its owner's top level" "$(m_parent folder "${M_B_F}")" top
p_expect "and in its owner's home listing" "$(m_in_home "${B_AUTH}" "${M_B_F}")" yes

# The trash, on both sides of a move.
M_TRASHED=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"move-234-trashed"}')
[[ -n "${M_TRASHED}" ]] || api_fail "#234: could not create the folder to trash"
p_expect "owner trashes a folder" "$(p_code "${A_AUTH}" DELETE "${BASE_URL}/v3/files/folders/${M_TRASHED}")" 204
w_expect "a file cannot be moved into a folder that is in the trash" 401 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_TRASHED}\",\"files\":{\"${M_SC}\":\"SHORTCUT\"}}"
w_expect "a folder that is in the trash cannot be moved" 401 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"${M_BOX}\",\"files\":{\"${M_TRASHED}\":\"FOLDER\"}}"
p_expect "the shortcut did not go into the trashed folder" "$(m_parent shortcut "${M_SC}")" top

# Requests that are refused before anything is looked up.
M_ANON_HTTP=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  -d "{\"targetFolder\":null,\"files\":{\"${M_F}\":\"FOLDER\"}}" "${M_MOVE}")
p_expect "an anonymous caller cannot move anything" "${M_ANON_HTTP}" 401
w_expect "a request that names no file is refused" 400 \
  "${A_AUTH}" POST "${M_MOVE}" '{"targetFolder":null,"files":{}}'
# An empty string is not null. The JSON reader turns it into a null UUID, which this route would
# take for the top level and move the folder out of the box.
w_expect "an empty targetFolder is refused, not read as the top level" 400 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"\",\"files\":{\"${M_F}\":\"FOLDER\"}}"
w_expect "so is one that holds only spaces" 400 \
  "${A_AUTH}" POST "${M_MOVE}" "{\"targetFolder\":\"  \",\"files\":{\"${M_F}\":\"FOLDER\"}}"
p_expect "the folder is still where the last accepted request put it" "$(m_parent folder "${M_F}")" "${M_BOX}"

# Every accepted move queued a re-index; let those finish before the server is restarted below.
wait_for_task_queue_drain "the #234 moves"

# ── a network cannot be transferred to its own owner (#281) ──
# Only the owner can transfer a network, so a request that names the caller as newOwner asks for a
# transfer to the network's current owner. It used to answer 204 and still run the rest of the
# transfer: the network went to the top level of the caller's account and a shortcut to it was left
# in the folder. It is refused now, before any network is read.
TS_F=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"transfer-to-self-281"}')
[[ -n "${TS_F}" ]] || api_fail "#281: could not create the folder"
TS_NET=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${TS_F}\"}")
[[ -n "${TS_NET}" ]] || api_fail "#281: could not copy the network to transfer"
# The copy queued an index; nothing below queues one, and the server is restarted further down.
wait_for_task_queue_drain "the #281 network"
ts_untouched() { # label -> owner | folder | shortcuts to the network | permission rows on it
  w_db_expect "$1" "${P_UID1}|${TS_F}|0|0" \
    "SELECT owneruuid || '|' || COALESCE(parent::text,'top') || '|' || (SELECT count(*) FROM core.shortcut WHERE target='${TS_NET}') || '|' || (SELECT count(*) FROM core.user_network_membership WHERE network_id='${TS_NET}') FROM core.network WHERE \\\"UUID\\\"='${TS_NET}'"
}
ts_untouched "before the request the network is its owner's, in the folder, with no shortcut to it"
w_expect "the owner transfers the network to themselves" 400 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${TS_NET}\"],\"newOwner\":\"${P_UID1}\"}"
ts_untouched "the refused transfer moved nothing and wrote no shortcut"
# newOwner is checked before the networks are, so another user who names themselves gets the same
# answer for a network that is not theirs, and not the 401 a transfer to a third user would get.
w_expect "another user names themselves as the new owner of a network that is not theirs" 400 \
  "${B_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${TS_NET}\"],\"newOwner\":\"${P_UID2}\"}"
ts_untouched "that request changed nothing either"

# ── an ownership transfer is applied as a whole or not at all (#236) ──
# The route used to commit three times for each network: the new owner, then the network's folder,
# then the old owner's shortcut on a second connection. A failure in between left a network
# transferred with no shortcut, and a request for several networks stopped after some of them. The
# whole request is now one transaction.
T_F=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/folders/" '{"name":"transfer-236"}')
[[ -n "${T_F}" ]] || api_fail "#236: could not create the folder"
T_N1=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${T_F}\"}")
T_N2=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${T_F}\"}")
T_N3=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
T_N4=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
T_N5=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
T_N6=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\",\"targetId\":\"${T_F}\"}")
T_N7=$(w_make "${A_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
T_NOT_MINE=$(w_make "${B_AUTH}" "${BASE_URL}/v3/files/copy" "{\"fileId\":\"${V3_PUB_UUID}\",\"type\":\"NETWORK\"}")
[[ -n "${T_N1}" && -n "${T_N2}" && -n "${T_N3}" && -n "${T_N4}" && -n "${T_N5}" && -n "${T_N6}" && -n "${T_N7}" && -n "${T_NOT_MINE}" ]] \
  || api_fail "#236: could not copy the networks to transfer"
wait_for_task_queue_drain "the #236 networks"
t_state() { # network uuid -> owner | folder | shortcuts to it | permission rows on it
  psql_ndex "SELECT owneruuid || '|' || COALESCE(parent::text,'top') || '|' || (SELECT count(*) FROM core.shortcut WHERE target='$1') || '|' || (SELECT count(*) FROM core.user_network_membership WHERE network_id='$1') FROM core.network WHERE \\\"UUID\\\"='$1'"
}
T_MINE="${P_UID1}|${T_F}|0|0"
T_GIVEN="${P_UID2}|top|1|1"

# 1. The caller owns the first network and not the second. The first used to be transferred and
#    committed before the second was looked at, and the request then answered 401.
w_expect "a request naming a network the caller does not own is refused" 401 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_N1}\",\"${T_NOT_MINE}\"],\"newOwner\":\"${P_UID2}\"}"
p_expect "and transfers none of the caller's own networks either" "$(t_state "${T_N1}")" "${T_MINE}"
p_expect "the other user's network is where it was" "$(t_state "${T_NOT_MINE}")" "${P_UID2}|top|0|0"

# 2. A write fails after another network of the request has been written. The failure is the one
#    #236 was filed for: the old owner's shortcut cannot be inserted. It is brought about with a
#    constraint that refuses a shortcut to one network, the one the route writes last. The route
#    writes the networks of a request in the order of java.util.UUID.compareTo.
if m_sorts_before "${T_N1}" "${T_N2}"; then T_FIRST="${T_N1}"; T_LAST="${T_N2}"; else T_FIRST="${T_N2}"; T_LAST="${T_N1}"; fi
psql_ndex "ALTER TABLE core.shortcut ADD CONSTRAINT it236_no_shortcut CHECK (target <> '${T_LAST}') NOT VALID" >/dev/null
w_db_expect "the constraint that makes one shortcut insert fail is in place" 1 \
  "SELECT count(*) FROM pg_constraint WHERE conname='it236_no_shortcut'"
w_expect "a transfer whose second shortcut cannot be written fails" 500 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_FIRST}\",\"${T_LAST}\"],\"newOwner\":\"${P_UID2}\"}"
psql_ndex "ALTER TABLE core.shortcut DROP CONSTRAINT it236_no_shortcut" >/dev/null
w_db_expect "the constraint is removed again" 0 \
  "SELECT count(*) FROM pg_constraint WHERE conname='it236_no_shortcut'"
p_expect "the network whose shortcut failed kept its owner and its folder" "$(t_state "${T_LAST}")" "${T_MINE}"
p_expect "and so did the network that had already been written" "$(t_state "${T_FIRST}")" "${T_MINE}"

# 3. The same request with nothing in its way.
w_expect "the same transfer succeeds once nothing stops the shortcut" 204 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_FIRST}\",\"${T_LAST}\"],\"newOwner\":\"${P_UID2}\"}"
p_expect "the first network is the new owner's, at their top level, with one shortcut and one grant" "$(t_state "${T_FIRST}")" "${T_GIVEN}"
p_expect "and so is the second" "$(t_state "${T_LAST}")" "${T_GIVEN}"
w_db_expect "the old owner's two shortcuts are in the folder the networks were in" 2 \
  "SELECT count(*) FROM core.shortcut WHERE parent='${T_F}' AND owneruuid='${P_UID1}' AND target IN ('${T_N1}','${T_N2}')"
w_db_expect "the old owner keeps WRITE on both" 2 \
  "SELECT count(*) FROM core.user_network_membership WHERE user_id='${P_UID1}' AND permission_type='WRITE' AND network_id IN ('${T_N1}','${T_N2}')"

# 4. newOwner must be the id of an account. It is looked up before any network is read.
w_expect "a transfer to an id that is not an account is refused" 404 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_N3}\"],\"newOwner\":\"00000000-0000-0000-0000-000000000236\"}"
p_expect "and leaves the network with its owner" "$(t_state "${T_N3}")" "${P_UID1}|top|0|0"

# 5. A network named twice is transferred once. The second mention used to answer 401, after the
#    first had been committed: by then the caller no longer owned the network.
w_expect "a request naming the same network twice is accepted" 204 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_N3}\",\"${T_N3}\"],\"newOwner\":\"${P_UID2}\"}"
p_expect "and transfers it once, leaving one shortcut" "$(t_state "${T_N3}")" "${T_GIVEN}"

# 6. The tasks that re-index the networks and the shortcuts are stored in the same transaction. They
#    used to be stored after the commit, each on a connection of its own. When the first could not
#    be stored the request answered 500 for a transfer that had been committed, the networks stayed
#    marked incomplete with nothing queued to complete them, and a retry answered 401 because the
#    caller no longer owned them. The failure is brought about the same way as in 2, on the task
#    table.
wait_for_task_queue_drain "the #236 transfers so far"
T_TASKS_BEFORE=$(psql_ndex "SELECT count(*) FROM core.task")
psql_ndex "ALTER TABLE core.task ADD CONSTRAINT it236_no_index_task CHECK (resource NOT IN ('${T_N4}','${T_N5}')) NOT VALID" >/dev/null
w_db_expect "the constraint that keeps an index task from being stored is in place" 1 \
  "SELECT count(*) FROM pg_constraint WHERE conname='it236_no_index_task'"
w_expect "a transfer whose index tasks cannot be stored fails" 500 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_N4}\",\"${T_N5}\"],\"newOwner\":\"${P_UID2}\"}"
psql_ndex "ALTER TABLE core.task DROP CONSTRAINT it236_no_index_task" >/dev/null
w_db_expect "that constraint is removed again" 0 \
  "SELECT count(*) FROM pg_constraint WHERE conname='it236_no_index_task'"
p_expect "it transferred neither network" "$(t_state "${T_N4}")$(t_state "${T_N5}")" "${P_UID1}|top|0|0${P_UID1}|top|0|0"
w_db_expect "and stored no task" "${T_TASKS_BEFORE}" "SELECT count(*) FROM core.task"
w_expect "so the same request can simply be sent again" 204 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_N4}\",\"${T_N5}\"],\"newOwner\":\"${P_UID2}\"}"
p_expect "and transfers both" "$(t_state "${T_N4}")$(t_state "${T_N5}")" "${T_GIVEN}${T_GIVEN}"
w_db_expect "storing four tasks with the transfer: two networks and two shortcuts" "$(( T_TASKS_BEFORE + 4 ))" \
  "SELECT count(*) FROM core.task"
wait_for_task_queue_drain "the #236 index tasks"
# A transfer marks the network incomplete and its index task marks it complete again, so this shows
# that the tasks stored by the transaction were handed to the queue after the commit and have run.
w_db_expect "the stored tasks ran: both networks are complete again" 2 \
  "SELECT count(*) FROM core.network WHERE \\\"UUID\\\" IN ('${T_N4}','${T_N5}') AND iscomplete"
w_db_expect "and so did the tasks of the two shortcuts" 2 \
  "SELECT count(*) FROM core.task WHERE status='COMPLETED' AND resource IN (SELECT \\\"UUID\\\"::text FROM core.shortcut WHERE target IN ('${T_N4}','${T_N5}'))"

# 7. The new owner's account is deleted while the transfer to it is running. The transfer locks the
#    account's row before anything else, and a delete of the account locks the same row before it
#    checks that the user owns no network. The new owner used to be looked up on another connection
#    before the transfer took its locks: the account could be deleted while the transfer waited for
#    a folder, both requests answered 204, and the network was left owned by a deleted account.
#
#    Here the transfer comes first. It is made to wait for the network's folder, and the delete of
#    the account is sent meanwhile. The delete must wait for the transfer and then be refused.
t_new_account() { # user name, password -> its uuid
  local body="{\"userName\":\"$1\",\"password\":\"$2\",\"emailAddress\":\"$1@ndex-integration.local\",\"firstName\":\"Transfer\",\"lastName\":\"Target\"}"
  local code
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "${BASE_URL}/v2/user" -H 'Content-Type: application/json' -d "${body}")
  [[ "${code}" == "201" ]] || api_fail "#236: creating the account $1 returned HTTP ${code}"
  curl -s -u "$1:$2" "${BASE_URL}/v2/user?username=$1" | grep -oE '"externalId":"[0-9a-f-]{36}"' | cut -d'"' -f4 || true
}
t_waiting_for_a_folder() { psql_ndex "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%from folder%for share%'"; }
T_GONE_AUTH='xfer236first:Xfer236First!'
T_GONE=$(t_new_account xfer236first 'Xfer236First!')
[[ -n "${T_GONE}" ]] || api_fail "#236: could not read the id of the account to delete"
w_hold "SELECT 1 FROM core.folder WHERE \\\"UUID\\\" = '${T_F}' FOR UPDATE"
T_BODY="{\"networks\":[\"${T_N6}\"],\"newOwner\":\"${T_GONE}\"}"
T_OUT=$(mktemp /tmp/ndex-it-236-XXXXXX)
curl -s -o /dev/null -w '%{http_code}' -X POST -u "${A_AUTH}" -H 'Content-Type: application/json' -d "${T_BODY}" \
  "${BASE_URL}/v3/files/sharing/transfer" > "${T_OUT}" &
T_PID=$!
T_WAITED=0
until [[ "$(t_waiting_for_a_folder)" == "1" ]]; do
  [[ ${T_WAITED} -ge 20 ]] && api_fail "#236: the transfer never got as far as waiting for the folder"
  sleep 1; (( T_WAITED += 1 )) || true
done
T_DEL_HTTP=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE -u "${T_GONE_AUTH}" "${BASE_URL}/v2/user/${T_GONE}")
w_released "the delete of the account waited for the transfer to it"
wait "${T_PID}" || true
T_XFER_HTTP=$(cat "${T_OUT}"); rm -f "${T_OUT}"
p_expect "the transfer to the account is accepted" "${T_XFER_HTTP}" 204
p_expect "and the delete of the account is then refused: it owns a network now" "${T_DEL_HTTP}" 500
w_db_expect "the account is still live" f "SELECT is_deleted FROM core.ndex_user WHERE \\\"UUID\\\"='${T_GONE}'"
p_expect "and owns the network" "$(t_state "${T_N6}")" "${T_GONE}|top|1|1"

# 8. The other order: the delete of the account comes first. It is stood in for by a transaction
#    that takes the lock a delete takes on the account's row, holds it, and then marks the account
#    deleted, as UserDAO.deleteUserById does. The transfer must wait for it and then find no account.
T_LATE=$(t_new_account xfer236late 'Xfer236Late!')
[[ -n "${T_LATE}" ]] || api_fail "#236: could not read the id of the account that is deleted first"
w_hold "SELECT 1 FROM core.ndex_user WHERE \\\"UUID\\\" = '${T_LATE}' FOR UPDATE" \
       "UPDATE core.ndex_user SET is_deleted = true WHERE \\\"UUID\\\" = '${T_LATE}'"
w_expect "a transfer to an account that is being deleted is refused" 404 \
  "${A_AUTH}" POST "${BASE_URL}/v3/files/sharing/transfer" "{\"networks\":[\"${T_N7}\"],\"newOwner\":\"${T_LATE}\"}"
w_released "it was refused only once the delete had committed"
p_expect "and leaves the network with its owner" "$(t_state "${T_N7}")" "${P_UID1}|top|0|0"

# Every accepted transfer queued a re-index; let those finish before the server is restarted below.
wait_for_task_queue_drain "the #236 transfers"

fi

# ── STEP: AUTHENTICATED_USER_ONLY blocks anonymous POST /v2/user ─────────────
# NOTE: this permanently flips the server to AUTHENTICATED_USER_ONLY=true (appends to
# ndex.properties + restarts Tomcat), so it must run AFTER any step that needs anonymous
# access (e.g. the F10 folder-visibility step above).

if [[ -z "${REMOTE_NDEX_URL}" ]]; then
  step "Verifying AUTHENTICATED_USER_ONLY=true blocks anonymous POST /v2/user"

  echo "  Injecting AUTHENTICATED_USER_ONLY=true into ndex.properties and restarting Tomcat..."
  docker exec "${CONTAINER_NAME}" bash -c \
    "echo 'AUTHENTICATED_USER_ONLY=true' >> /apps/ndex/config/ndex.properties"
  docker exec "${CONTAINER_NAME}" supervisorctl restart ndex

  echo "  Tomcat restart issued — waiting for NDEx to become responsive..."
  MAX_WAIT=90
  ELAPSED=0
  until curl -s -o /dev/null -w "%{http_code}" "${BASE_URL}/v2/user" \
        | grep -qE '^[2-9][0-9]{2}$|^401$|^400$'; do
    if [[ ${ELAPSED} -ge ${MAX_WAIT} ]]; then
      api_fail "NDEx did not respond within ${MAX_WAIT}s after Tomcat restart"
    fi
    echo -e "  ${CYAN}Waiting for Tomcat restart... (${ELAPSED}s)${NC}"
    sleep 5; (( ELAPSED += 5 )) || true
  done
  echo "  Tomcat is ready."

  CALL_NUM=$((CALL_NUM+1))
  echo "  API call ${CALL_NUM}: POST /v2/user (no auth, expect 401)"
  ANON_HTTP=$(curl -s -o /dev/null -w "%{http_code}" -X POST \
    -H "Content-Type: application/json" \
    -d "{\"userName\":\"${TEST_USER2}\",\"password\":\"${TEST_PASS2}\",\"emailAddress\":\"${TEST_EMAIL2}\",\"firstName\":\"NDEx\",\"lastName\":\"Test2\"}" \
    "${BASE_URL}/v2/user")
  if [[ "${ANON_HTTP}" == "401" ]]; then
    api_pass "POST /v2/user (anon) → 401 Unauthorized (AUTHENTICATED_USER_ONLY blocks anonymous user creation)"
  else
    api_fail "POST /v2/user (anon) → HTTP ${ANON_HTTP} (expected 401 with AUTHENTICATED_USER_ONLY=true)"
  fi

  CALL_NUM=$((CALL_NUM+1))
  echo "  API call ${CALL_NUM}: POST /v2/user (auth as ${TEST_USER}, expect 201 or 409)"
  AUTH_CREATE_HTTP=$(curl -s -o /dev/null -w "%{http_code}" -X POST \
    -u "${TEST_USER}:${TEST_PASS}" \
    -H "Content-Type: application/json" \
    -d "{\"userName\":\"${TEST_USER2}\",\"password\":\"${TEST_PASS2}\",\"emailAddress\":\"${TEST_EMAIL2}\",\"firstName\":\"NDEx\",\"lastName\":\"Test2\"}" \
    "${BASE_URL}/v2/user")
  if [[ "${AUTH_CREATE_HTTP}" == "201" || "${AUTH_CREATE_HTTP}" == "409" ]]; then
    api_pass "POST /v2/user (auth) → ${AUTH_CREATE_HTTP} (201=new user created, 409=user already exists; authenticated caller works with AUTHENTICATED_USER_ONLY=true)"
  else
    api_fail "POST /v2/user (auth) → HTTP ${AUTH_CREATE_HTTP} (expected 201 or 409 — endpoint must work for authenticated users)"
  fi
fi

# ── STEP: Postgres SIGKILL → crash recovery ───────────────────────────────────

if [[ -z "${REMOTE_NDEX_URL}" ]]; then
  step "PostgreSQL resilience: SIGKILL → crash recovery (Attempt 1)"

  docker kill "${CONTAINER_NAME}"
  echo "  Container sent SIGKILL — restarting..."
  docker start "${CONTAINER_NAME}"

  # Poll until NDEx HTTP endpoint responds
  PG_SIGKILL_ELAPSED=0
  until curl -s -o /dev/null -w "%{http_code}" "${BASE_URL}/v2/user" \
        | grep -qE '^[2-9][0-9]{2}$|^401$|^400$'; do
    if [[ ${PG_SIGKILL_ELAPSED} -ge 180 ]]; then
      api_fail "Container did not recover within 180s after SIGKILL"
    fi
    sleep 5; PG_SIGKILL_ELAPSED=$((PG_SIGKILL_ELAPSED + 5))
    echo -e "  ${CYAN}Waiting for NDEx to respond... (${PG_SIGKILL_ELAPSED}s)${NC}"
  done

  CORRUPTION_LOG=$(docker exec "${CONTAINER_NAME}" bash -c \
    "cat /apps/postgres/corruption.log 2>/dev/null || echo ''")
  if [[ -n "${CORRUPTION_LOG}" ]]; then
    echo "  WARN: unexpected corruption log entry after SIGKILL: ${CORRUPTION_LOG}" >&2
  else
    echo "  Corruption log is empty — crash recovery was transparent (no data corruption)"
  fi

  CALL_NUM=$((CALL_NUM+1))
  echo "  API call ${CALL_NUM}: GET /user/authenticate (after SIGKILL restart, expect 200)"
  SIGKILL_AUTH_HTTP=$(curl -s -o /dev/null -w "%{http_code}" \
    -u "${TEST_USER}:${TEST_PASS}" "${BASE_URL}/user/authenticate")
  if [[ "${SIGKILL_AUTH_HTTP}" == "200" ]]; then
    api_pass "GET /user/authenticate → 200 OK (postgres crash-recovered from SIGKILL, data intact)"
  else
    api_fail "GET /user/authenticate → HTTP ${SIGKILL_AUTH_HTTP} (expected 200 after SIGKILL crash recovery)"
  fi
fi

# ── STEP: Corrupt PGDATA + flag=false → container exits ──────────────────────
# Fixture: docker/test/fixtures/pg-corrupt-state/ — just .initialized sentinel,
# no cluster files. Simulates worst-case: PGDATA claims initialized but is
# unrecoverable. Without --config, reset_data_when_corrupt defaults to false
# → container must exit with a diagnostic message.

if [[ -z "${REMOTE_NDEX_URL}" ]]; then
  step "PostgreSQL resilience: corrupt PGDATA + reset_data_when_corrupt=false → container stops"

  TMP_PG_B=$(mktemp -d /tmp/pg-corrupt-XXXX)
  cp -r "${SCRIPT_DIR}/fixtures/pg-corrupt-state/." "${TMP_PG_B}/"

  docker run -d --name ndex-pg-corrupt-test \
    -v "${TMP_PG_B}:/apps/postgres/data" \
    ndexbio/ndex-rest --postgres

  # All three recovery attempts fail fast; container should exit within 45s
  PG_CORRUPT_ELAPSED=0
  while [[ ${PG_CORRUPT_ELAPSED} -lt 45 ]]; do
    PG_CORRUPT_RUNNING=$(docker inspect -f '{{.State.Running}}' ndex-pg-corrupt-test 2>/dev/null || echo false)
    [[ "${PG_CORRUPT_RUNNING}" == "false" ]] && break
    sleep 3; PG_CORRUPT_ELAPSED=$((PG_CORRUPT_ELAPSED + 3))
  done

  PG_CORRUPT_RUNNING=$(docker inspect -f '{{.State.Running}}' ndex-pg-corrupt-test 2>/dev/null || echo false)
  PG_CORRUPT_LOGS=$(docker logs ndex-pg-corrupt-test 2>&1 | tail -50)
  docker rm -fv ndex-pg-corrupt-test 2>/dev/null || true
  rm -rf "${TMP_PG_B}"

  if [[ "${PG_CORRUPT_RUNNING}" == "false" ]] && echo "${PG_CORRUPT_LOGS}" | grep -qi "reset_data_when_corrupt"; then
    echo -e "  ${GREEN}✓ PASS${NC}: container exited with reset_data_when_corrupt guidance (flag=false confirmed)"
  else
    api_fail "flag=false: expected container to exit within 45s. running=${PG_CORRUPT_RUNNING}. Logs missing 'reset_data_when_corrupt'."
  fi
fi

# ── STEP: Corrupt PGDATA + flag=true → wipe+reinit → postgres up ─────────────
# Same fixture, but config sets reset_data_when_corrupt = true. The wipe fires,
# init-postgres.sh reinitializes the cluster, postgres comes up.

if [[ -z "${REMOTE_NDEX_URL}" ]]; then
  step "PostgreSQL resilience: corrupt PGDATA + reset_data_when_corrupt=true → wipe+reinit"

  # The corrupt fixture goes into a Docker volume, not a host directory as in the step above. On
  # Docker Desktop a host directory is mounted through virtiofs, where file ownership is emulated.
  # The chown that start.sh does after the wipe was not always what initdb saw a moment later, and
  # initdb stopped with "data directory has wrong ownership". That failed this step about one run in
  # twelve on macOS with nothing wrong in the container. A volume has real ownership everywhere. The
  # step above can stay on a host directory: it expects the container to stop before any chown.
  docker volume rm ndex-it-pg-wipe-data >/dev/null 2>&1 || true
  docker volume create ndex-it-pg-wipe-data >/dev/null
  docker run --rm --entrypoint bash \
    -v "${SCRIPT_DIR}/fixtures/pg-corrupt-state:/fixture:ro" \
    -v ndex-it-pg-wipe-data:/data \
    ndexbio/ndex-rest -c 'cp -r /fixture/. /data/'

  TMP_RESET_TOML=$(mktemp /tmp/ndex-pg-reset-XXXX.toml)
  printf 'reset_data_when_corrupt = true\n' > "${TMP_RESET_TOML}"

  docker run -d --name ndex-pg-wipe-test \
    -v ndex-it-pg-wipe-data:/apps/postgres/data \
    -v "${TMP_RESET_TOML}:/tmp/pg-reset-config.toml:ro" \
    ndexbio/ndex-rest --postgres --config /tmp/pg-reset-config.toml

  # Wait for the container's own ready line, and only then ask PostgreSQL (wipe+initdb takes
  # ~10-20s). pg_isready alone is not enough. Reinitialising runs a temporary server
  # (init-postgres.sh), and start.sh stops it before supervisord starts the real one. A first
  # "ready" can therefore come from the temporary server, and a second check a moment later lands
  # between the two and finds nothing listening. That is what this step used to do, and it failed
  # about one run in eleven on a container that had recovered correctly. The ready line is printed
  # only once supervisord reports the real server running.
  PG_WIPE_ELAPSED=0; PG_WIPE_READY=false
  while :; do
    # Compared as a string and not piped into grep -q: under pipefail, grep leaving early can make
    # the pipeline fail on a line that is there.
    if [[ "$(docker logs ndex-pg-wipe-test 2>&1)" == *"NDEx Deploy Container Ready"* ]] \
       && docker exec ndex-pg-wipe-test pg_isready -h 127.0.0.1 -p 5432 -U postgres -q 2>/dev/null; then
      PG_WIPE_READY=true; break
    fi
    PG_WIPE_RUNNING=$(docker inspect -f '{{.State.Running}}' ndex-pg-wipe-test 2>/dev/null || echo false)
    if [[ "${PG_WIPE_RUNNING}" == "false" || ${PG_WIPE_ELAPSED} -ge 120 ]]; then break; fi
    sleep 3; PG_WIPE_ELAPSED=$((PG_WIPE_ELAPSED + 3))
  done

  PG_WIPE_CORRUPTION=$(docker exec ndex-pg-wipe-test bash -c \
    "cat /apps/postgres/corruption.log 2>/dev/null || echo ''" 2>/dev/null || echo "")
  # Kept for the failure message: the container is removed next, and its log goes with it.
  PG_WIPE_LOGS=$(docker logs ndex-pg-wipe-test 2>&1 | tail -40 || true)
  docker rm -fv ndex-pg-wipe-test 2>/dev/null || true
  docker volume rm ndex-it-pg-wipe-data >/dev/null 2>&1 || true
  rm -f "${TMP_RESET_TOML}"

  if [[ "${PG_WIPE_READY}" == "true" ]] && echo "${PG_WIPE_CORRUPTION}" | grep -qi 'DATA LOSS\|wiped'; then
    echo -e "  ${GREEN}✓ PASS${NC}: postgres up after wipe+reinit; corruption log confirms DATA LOSS"
  else
    echo "  Last 40 lines of the container log (waited ${PG_WIPE_ELAPSED}s):"
    echo "${PG_WIPE_LOGS}"
    api_fail "flag=true: pg_ready=${PG_WIPE_READY}, log='${PG_WIPE_CORRUPTION}'. Expected postgres up + DATA LOSS entry."
  fi
fi



