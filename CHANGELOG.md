# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
ndex-rest and its Helm chart (NDEx REST Helm) are versioned and released separately, each under its
own heading.

## [3.1.0] - Unreleased

This release is 3.1.0, not 3.0.10 as its development builds were labelled. It adds a feature (trash
retention) and changes how several requests answer, which under Semantic Versioning is a minor
release, not a patch. The schema migration is named to match: `schema_update_3.0.5_to_3.1.0.sql`.

### Added

- **Trash retention.** Items that have been in the trash longer than `TrashRetentionDays` (30 days
unless set in `ndex.properties`; `0` switches it off) can now be permanently deleted without their
owner asking, by `POST /v3/admin/trash/purge-expired`. It deletes expired trash of every user,
oldest first, the same way `DELETE /v3/files/trash/{uuid}` does, network files included.
  - **The server does not run it by itself.** A scheduled job has to call it, normally a nightly cron
  job running the new `purge-expired-trash.sh`. Until one is set up nothing changes: trash is kept
  until its owner empties it. See "Trash retention" in [`docker/RUNBOOK.md`](docker/RUNBOOK.md).
  - **Operators:** the first run deletes everything already older than the window. Run
  `purge-expired-trash.sh --dry-run` first to see how much that is.
  - The call needs the admin key in the `NDEx-Admin-Key` header (the base64 encoding of
  `NdexSystemUserPassword`, the key `PUT /v3/admin/user` takes) and must be made directly to the
  server from a host in `ALLOWED_ADMIN_HOSTS`. A request that came through the web proxy is refused.
  - It is a dry run unless called with `dryRun=false`, and it cannot be asked to delete anything
  younger than `TrashRetentionDays`.
- **A folder or a shortcut can be moved back to the top level again, with the new
`POST /v3/batch/files/move`.** Since 3.0.8 no request could do it. A `PUT` on a folder or a shortcut
leaves the item where it is when `parent` is left out or `null`, so that renaming does not move it
([#211](https://github.com/ndexbio/ndex-rest/issues/211)), and that had also been the only way to
ask for the top level. The `PUT` still answered `204`, so a client could not tell that nothing had
moved. [#234](https://github.com/ndexbio/ndex-rest/issues/234)
  - The body is `{"targetFolder": <uuid or null>, "files": {"<uuid>": "<type>"}}`. A `targetFolder`
  that is `null`, or left out, is the top level of the caller's account. A type is `NETWORK`,
  `FOLDER` or `SHORTCUT`, and one request can mix them. It answers `204`.
  - **An empty `targetFolder` is refused with `400`; it is not read as `null`.** The JSON reader
  turns `""` into a null UUID, and `null` here is a destination, so a client that sent an empty
  string by mistake would have moved everything it listed to the top level, and a folder moved
  there loses the access it inherited from the folder it was in. `POST /v3/batch/networks/move`
  is unchanged and still reads `""` as the top level.
  - **All or nothing.** If any file is refused, none is moved.
  - The caller must own every file (`401` otherwise), and must own the target folder or hold
  `write` on it (`401` otherwise; the top level needs no check). A folder cannot be moved into
  itself or into a folder inside it (`400`).
  - **Clients must change to use it.** Sending a `PUT` with no `parent` moved an item to the top
  level before 3.0.8 and has done nothing since. A client that offers "move to the top level" for
  a folder or a shortcut has to call this route for it. The issue names the NDEx 3 web app and
  `@js4cytoscape/ndex-client`; neither was changed or checked here.
  - **The existing routes are unchanged**, and the new route overlaps with them:
  `PUT /v3/files/folders/{folderid}` and `PUT /v3/files/shortcuts/{shortcutid}` still move an item
  into a folder, and `POST /v3/batch/networks/move` still moves networks. `null` was not given its
  old meaning back on the `PUT` routes, because a client that sends `"parent": null` with a rename
  would then move the item again.
  - The MCP `manage_folder` tool still cannot move a folder to the top level
  ([#277](https://github.com/ndexbio/ndex-rest/issues/277)). Its description of `parent` said that
  leaving it out did so on an update; it now says the folder stays where it is.

### Changed

- **`POST /v3/files/trash/restore` and `DELETE /v3/files/trash/{uuid}` accept only the caller's own
trash entries, and answer `404` for anything else.** A trash entry is an item listed by
`GET /v3/files/trash`: one its owner deleted directly. The `404` covers an id that does not exist, a
live item, an item in another user's trash, and an item that went to the trash along with a folder —
restore or delete that folder instead. A restore naming even one such id restores nothing.
  - Both endpoints previously checked only that the caller was signed in. See Fixed.
- **`DELETE /v3/files/folders/{folderid}?force=true` is refused with `403` while the folder holds a
network owned by another user**, with or without `permanent=true`, and deletes nothing. Only a
network's owner can delete it; a forced folder delete was the one way around that. The owners must
move or delete those networks first. `DELETE /v2/networkset/{networksetid}` follows the same rule.
  - Shortcuts and subfolders owned by other users do not block the delete. They go to the trash with
  the folder and come back with it.
- **A forced folder delete leaves alone what is already in the trash.** An item inside the folder that
was deleted on its own keeps its own trash entry and its own timestamp. With `permanent=true` it is
moved to its owner's home folder, where it stays in the trash, instead of being deleted with the
folder.
- **Restoring several items in one request no longer depends on their order.** An item whose original
folder is restored in the same request goes back inside that folder. It previously went to the home
folder unless the folder happened to be listed first.
- **`DELETE /v2/network/{networkid}` detaches the network from its folder.** A network deleted through
v2 is not in the trash and cannot be restored. See Fixed.
- **`GET /v2/user/{userid}/networksummary` returns networks only**: the networks the user owns, in
whichever folder, plus the networks shared directly with the user. It no longer adds the networks that
the user's root-level shortcuts point at. v2 has no concept of folders or shortcuts, so v2 callers see
neither; use `GET /v3/users/{userid}/home` and the `/v3/files` endpoints for those. See Fixed.
  - A network the user can reach only through a shortcut, or only through a folder shared with them,
  is not in this list.
  - `networkCount` from `GET /v2/user/{userid}/networkcount` is unchanged. It already counted exactly
  this list.
  - The MCP `get_user_networks` tool is built on this endpoint and changes the same way. Its
  description and the MCP manifest now say so. The manifest also states that the v2 functions for
  networks and network sets are deprecated, and the group functions removed, in favour of the v3
  file functions.
- **The Swagger descriptions of the four query endpoints say what a query returns and how to tell
that it worked.** `POST /v2/search/network/{networkId}/query` and `.../interconnectquery`, and
`POST /v3/search/networks/{networkId}/query` and `.../interconnectquery`, called their result a
"neighborhood" subnetwork and listed four responses. They pass the request to the NDEx Neighborhood
Query service, and now describe what that service does with it. Documentation only: no request is
answered differently.
  - **A query can fail part-way and still answer `200`.** The server builds the result network
  piece by piece and sends each piece as it is ready, so the status has gone out when the query
  starts. A result that failed part-way, or that passed `edgeLimit` with `errorWhenLimitIsOver` set,
  has it as well. A caller has to check the status aspect, the last element, on every result: the
  result is valid only if it says `success` true. The descriptions say so and show what the last
  element is in CX and in CX2.
  - **The interconnect query was described as a subnetwork "where all paths start and end at one of
  the query nodes", which it is not.** It returns the query nodes and every node directly connected to two or more of them,
  with every edge between two of the nodes returned, and a `searchDepth` above 2 does not reach
  further. With `searchDepth` 1 it is the direct query: the query nodes and the edges among them.
  - **Each field of the request body is described**: `nodeIds`, which comes before `searchString`,
  `searchDepth`, which this server raises to 1 when it is lower, `edgeLimit`,
  `errorWhenLimitIsOver`, `directOnly`, which asks `query` for the adjacent query and which
  `interconnectquery` does not use, and `aspects`, which has no effect.
  - **`preserveCoordinates` is described** on the v3 endpoints. A CX2 result has no node coordinates
  without it.
  - **v3 `interconnectquery` no longer documents a `201`.** It has never saved a result: `save=true`
  is refused with `Saving CX2 result is not implemented yet.` v3 `query` does not refuse it, and its
  `save` parameter now says not to use it. Making `save` work on v3 is
  [#292](https://github.com/ndexbio/ndex-rest/issues/292), and these notes go when it does.
  - **`400`, `401` and `404` are documented**, and that an error of the query service is answered
  with `500`, whatever status the service gave it.
  - The same is in `docs/specifications/SEARCH_SPECIFICATION.md`, in a new section "Queries on a
  network", which also says how to see whether a server runs a query service that has the fixes this
  server needs.
- **The Swagger descriptions of the network set and group endpoints say where the data went.** Every
legacy network set and group was migrated to a folder with the same UUID, so an id a client stored is
a valid folder id, and the descriptions now say so and point at the v3 functions that read it
(`/v3/files/folders`, `/v3/files/sharing`). Documentation only: the network set endpoints still work
as before and the group endpoints still answer `501`.
  - The two are worded differently on purpose. Network set endpoints are **deprecated**: they work.
  Group endpoints are **removed**: all 32 of them, v1 and v2, do nothing but answer `501`. Their
  summaries now end in "(REMOVED)" and they share one description that says so first, because
  Swagger can only flag them as deprecated, which reads as "still works".
  - The group text used to say only that the feature was removed, which left a caller with a stored
  group id nowhere to go.
  - The MCP manifest and the `get_folder` tool description say the same for MCP clients: a legacy
  group (or network set) UUID is a folder id, browsing it lists the group's networks as shortcuts,
  and a shortcut's `attributes.target` is the network's UUID.
- **Moving an item to the trash and restoring it no longer changes its modification time.** A
restored folder, network or shortcut reports the modification time it had before it was deleted, and
so does everything that went to the trash with a folder. See Fixed.
- **`GET /v3/files/trash` reports when an item was trashed in a new `trashedAt` field, and
`modificationTime` there is now the time the item was last modified.** It used to be the time the
item was moved to the trash. A client that shows `modificationTime` as the deletion date must read
`trashedAt` instead. `trashedAt` is also what trash retention counts from.
  - The `ndex-object-model` dependency advances 3.0.6 → 3.0.7, which is what carries the new field.
- **`GET /v3/files/sharing/list` ("shared with me") can be paged with `start` and `size`, and returns
its items in one defined order.** `start` is a zero-based row offset and `size` the page size, as on
`GET /v3/files/folders/{folderid}/list`. [#167](https://github.com/ndexbio/ndex-rest/issues/167)
  - **The default is unbounded.** A call without `size` still returns every item shared with the
  caller, so an existing caller gets the same items as before. Pass `-1`, or any non-positive value,
  to ask for all items explicitly.
  - **Behavior change: the order.** Items are now ordered by last modification time descending (nulls
  last, tie-broken by UUID and then type), which is the order of the folder listing. They used to
  come back as every folder followed by every network, each group in an order the database never
  pinned. Folders and networks are now interleaved. The items returned are unchanged.
  - **`limit` is still ignored, and is no longer documented.** The endpoint declared a `limit`
  parameter (default 100) that was never applied. It is not applied now either: at least one client
  library sends it when asked to and receives every item, and honouring it would cut those responses
  to `limit` items with no offset to reach the rest. Use `start` and `size`. A `limit` that is not a
  number used to fail the request and is now ignored like any other value.
  - A `start` beyond the last item returns `200` with an empty array. A negative `start` is rejected
  with `400`, and so is a `start` or `size` that is not a whole number. See Fixed.
  - The response is still a bare array with no total.
  - Both types are now read by one statement instead of one per type, so a page is cut from a single
  consistent view of what is shared.
- **A network can no longer be transferred to its own owner.** `POST /v3/files/sharing/transfer`
answers `400` and changes nothing when `newOwner` is the caller. Only the owner of a network can
transfer it, so such a request asks for a transfer to the network's current owner, which has nothing
to do. [#281](https://github.com/ndexbio/ndex-rest/issues/281)
  - **Behavior change: such a request used to answer `204`.** The owner stayed the same, but the rest
  of the transfer still ran: the network was moved to the top level of the caller's account, and a
  shortcut to it was left in the folder it had been in. To move a network to the top level, use
  `POST /v3/batch/files/move`.
  - **It is refused, not accepted as a request with nothing to do.** Naming yourself as the new
  owner is a mistake the client should be told about. Answering `204` would also mean checking that
  the caller owns each network first, or reporting success for networks they do not own.
  - `newOwner` is checked once, before any network is looked at, so a request that lists at least
  one network answers `400` whichever networks they are. A request that lists none is refused first,
  and still answers `500`.
- **`POST /v3/files/sharing/transfer` applies a request as a whole or not at all.** Every network in
the request is written in one database transaction: its new owner, its move to the top level of the
new owner's account, the old owner's WRITE permission and the old owner's shortcut. If any of that
cannot be done for any network in the request, nothing is changed and nothing is re-indexed. `204`
is answered once that transaction is committed; the guarantee covers a failure before the commit.
[#236](https://github.com/ndexbio/ndex-rest/issues/236)
  - **It used to be three commits for each network**, and a request for several networks committed
  them one network at a time. A failure part way kept what had been committed. A network could be
  left with its new owner and no shortcut for the old owner, and the request answered with an error,
  which read as "nothing happened".
  - **Behavior change: a request naming a network the caller does not own transfers none.** It used
  to transfer every network listed before that one and then answer `401`. It still answers `401`.
  The same holds for a network that is in the trash or does not exist.
  - **Behavior change: a network named twice in `networks` is transferred once**, and the request
  answers `204`. The second mention used to answer `401`, after the first had been committed.
  - `newOwner` is now looked up before the networks are. An id that is not an account, or an account
  that has been deleted, answers `404` as before, and now does so even when the request also names a
  network that is not the caller's.
  - Where the old owner's shortcut goes is unchanged: the folder the network was in when they can
  write to it, and the top level of their account otherwise. It is now decided in the same
  transaction as the transfer.
  - **The tasks that re-index the networks and the shortcuts are stored in that transaction too.**
  They used to be stored after the commit, each on its own connection. If one could not be stored,
  the request answered `500` for a transfer that had been committed, the networks stayed marked
  incomplete with nothing queued to complete them, and a retry answered `401`. A task that cannot be
  stored now rolls the transfer back, so nothing of it is left behind. The search index itself is
  still updated after the commit, by those tasks.
  - **The new owner's account cannot be deleted while a transfer to it is running.** The transfer
  locks the account's row before anything else, and checks there that the account is live. An
  account deleted first answers `404`.
- **Deleting an account waits for a transfer of ownership to that account.**
`DELETE /v2/user/{userid}` and `DELETE /user` lock the account's row before they check that the user
owns no network. A delete sent while a network is being transferred to the user waits for the
transfer and is then refused with "Cannot orphan networks", as any delete of a user who owns a
network is. Without the lock both requests could answer `204` and leave the network owned by a
deleted account. [#236](https://github.com/ndexbio/ndex-rest/issues/236)
- **Operators:** `schema_update_3.0.5_to_3.1.0.sql` adds a `trashed_at` column to `core.folder`,
`core.network` and `core.shortcut`, with indexes and check constraints, and fills `trashed_at` for
what is already in the trash. No existing column is changed.
  - **Container deployments:** it runs on the first start. No action is needed.
  - **WAR deployments must run it manually**, with the server stopped, before starting the new WAR:
    ```bash
    psql -h <host> -U <ndex_user> -d <db> -v ON_ERROR_STOP=1 -f schema_update_3.0.5_to_3.1.0.sql
    psql -h <host> -U <ndex_user> -d <db> \
      -c "INSERT INTO core.schema_version (version) VALUES ('3.1.0');"
    ```
  - The script and the new server go together. Without the script, 3.1.0 cannot move anything to
  the trash. Once it has run, 3.0.9 and earlier cannot either.

### Fixed

- **Any signed-in user could restore or permanently delete another user's trashed item** by passing its
id to `POST /v3/files/trash/restore` or `DELETE /v3/files/trash/{uuid}`.
- **Restoring a live item moved it to its owner's home folder**, which removed every permission it
inherited from the folder it was in. Restore did not check that the item was in the trash, or whose it
was.
- **A folder's owner could permanently delete networks that collaborators had put in it**, by
force-deleting the folder and then purging it. The collaborators' networks also disappeared with no
entry in their own trash.
- **The contents of a restored folder did not come back to search.** Trashing a folder removes the
search documents of everything in it, and restore re-indexed only the folder itself. Large networks in
it also failed node queries. Every restored item is now re-indexed.
- **Permanently deleting a folder failed when something inside it had been trashed separately.** A
subfolder or shortcut trashed on its own blocked the delete with a server error, both from the trash
and with `permanent=true`.
- **The trash overwrote modification times.** Moving an item to the trash set its modification time
to that moment, and restoring it set it again, so its real last-modified time was lost. Deleting a
folder did the same to every folder, network and shortcut inside it. A restored folder and all its
contents then showed as modified at the time of the restore and moved to the top of listings sorted
by modification time.
  - Not recoverable for items already in the trash at upgrade time: their modification time was
  overwritten when they were deleted.
- **Network files stayed on disk after a permanent delete** through `DELETE /v3/files/trash`,
`DELETE /v3/files/trash/{uuid}` or `DELETE /v3/files/folders/{folderid}?permanent=true`.
- **Emptying the trash deleted rows that were not in it**: every soft-deleted row of the caller's,
including networks deleted through the v2 API. It also failed when a trashed folder held another
user's subfolder or shortcut.
- **Restoring a folder brought back networks that had been deleted through the v2 API**, as networks
with no content. The upgrade detaches the ones it can identify.
  - Not fixed for a network that was v2-deleted inside a folder which is itself in the trash at upgrade
  time; the two cases cannot be told apart. Restoring that folder still brings the network back empty.
- **`DELETE /v3/files/trash/{uuid}` answered `500` for an id that is not in the trash.** It now
answers `404`, as documented.
- **`GET /v2/user/{userid}/networksummary` could not be paged for a user with root-level shortcuts to
networks** ([#155](https://github.com/ndexbio/ndex-rest/issues/155)). The networks those shortcuts
point at were appended after the paged query, so they ignored `offset` and `limit`, came back on every
page and were not in `networkCount`; an `offset` past the end still returned rows. They were also
returned without checking that the user could still read them. The MCP `get_user_networks` tool had
the same problem.
- **Permanently deleting a network that is in a Cytoscape Web workspace failed** with a server error.
- **`preserveCoordinates=true` had no effect on
`POST /v3/search/networks/{networkId}/interconnectquery`.** The server passed the option to the NDEx
Neighborhood Query service under a misspelled name, which that service's `interconnectquery`
endpoint did not read. Node coordinates are now kept on both v3 query endpoints, `query` and
`interconnectquery`.
  - **Operators:** this needs a Neighborhood Query service build that reads `preserveCoordinates` on both
  of its endpoints (ndexbio/ndex-neighborhood-query-java#28). Deploy the two together. With an older
  query service, `POST /v3/search/networks/{networkId}/query` stops keeping coordinates.
### Changed

- **Every route that puts an item into a folder now checks write access to that folder the same
way.** You must own the folder or hold WRITE on it, granted on the folder itself or inherited from a
folder above it. A request that names a folder you cannot write to answers `401` and writes nothing.
The top level of your own account needs no check. Two operations place an item in a folder the
request does not name, and fall back to the top level of your account instead of failing: restoring
from the trash, and the shortcut an ownership transfer leaves behind.
[#235](https://github.com/ndexbio/ndex-rest/issues/235)
  - **Shortcuts were not checked at all.** `POST /v3/files/shortcuts`,
  `PUT /v3/files/shortcuts/{shortcutid}` with a `parent`, and `POST /v3/files/copy` of a shortcut
  accepted any folder whose UUID the caller knew, including another user's. They now answer `401`
  for a folder the caller cannot write to. A folder that does not exist or is in the trash answers
  `401` as well; a `parent` that did not exist used to answer `500`.
  - **Folders accept inherited WRITE.** `POST /v3/files/folders` and
  `PUT /v3/files/folders/{folderid}` used to refuse a caller whose WRITE came from a folder above the
  parent, although the same caller could upload or move a network there.
  - **Copying a network accepts a WRITE grant.** `POST /v3/files/copy` of a network used to accept
  only the target folder's owner.
  - **Adding networks to a v2 network set follows the folder rule.** A network set is a folder, and
  `POST /v2/networkset/{networksetid}/members` creates a shortcut in it for each network. It used to
  accept only the set's owner. It now also accepts a caller who holds WRITE on the folder, the same
  as `POST /v3/files/shortcuts`; the shortcuts belong to the caller. The other
  `/v2/networkset` write routes still require the owner.
  - Uploading a network into a folder, moving networks and restoring from the trash already applied
  this rule.
  - **The check is on where an item is going, not where it is.** Items that already sit in a folder
  their owner cannot write to stay where they are, and the owner can still rename them there. A
  `PUT` that sends back the `parent` the item is already in is a rename, not a move, and is not
  checked. It writes the name only, so it cannot undo a move made by another request at the same
  moment.
  - **The folder is checked again in the transaction that writes into it.** If the folder was moved
  to the trash, or the caller's access to it withdrawn, between the first check and this one, the
  request answers `401` and leaves nothing behind. It used to succeed and leave a live item inside
  the trashed folder. From this check until the request finishes the folder cannot be moved to the
  trash. Access withdrawn after this check does not stop the request: the item is placed, as it
  would have been had the request finished a moment earlier. This applies to creating, moving and
  copying shortcuts, creating and moving folders, moving networks, copying a network, uploading
  one with `folderId`, and adding networks to a v2 network set. Deleting a folder waits for a
  request that is writing into it, and then sees the new item.
  - **Uploading a network into a folder is one transaction.** The network and its folder used to be
  written separately, so a failure in between left the network at the top level of the account.
  - **Transferring a network no longer puts a shortcut where the old owner cannot write.**
  `POST /v3/files/sharing/transfer` leaves the old owner a shortcut in the folder the network was
  in. If they can no longer write to that folder, or the folder is moved to the trash while the
  transfer runs, the shortcut is created at the top level of their account instead.

### Fixed

- **A newly built image can again start on data written by a released one.** The image left it to
  the PostgreSQL packages to create the `postgres` account, so its user id was whatever was free
  when they were installed. A packaging update changed that id from 101 to 999 with no change on our
  side, and PostgreSQL in an image built after it could not read an existing data directory: the
  container stopped at start-up and reported the data as corrupt. The `solr` account would have
  moved in the same way. Both accounts are now created with fixed ids before any package is
  installed (`postgres` 101:102, `solr` 999:999), the ids the released images have. No released
  image is affected; 3.0.9 was built before the packaging update. [#238](https://github.com/ndexbio/ndex-rest/issues/238)
- **The dev container starts again.** Its start-up script read the NDEx configuration defaults from
  a folder the image does not have, so `ndex.properties` was never created and the container exited
  on first boot. It now reads them from `/opt/defaults/ndex/config/`, where the deploy image reads
  them. It also sets `KEYCLOAK_CLIENT_ID`, which was left as an unfilled placeholder, and it no
  longer runs ahead of PostgreSQL when the container is restarted. Only the dev container
  (`.devcontainer/`) is affected; the deploy image is unchanged. [#254](https://github.com/ndexbio/ndex-rest/issues/254)
- **`POST /v3/users/signin` could not be called from Swagger UI.** The endpoint's documentation did
  not name the media type of its request body, so the OpenAPI document listed the body as `*/*`.
  Swagger UI sent that as the `Content-Type`, and the server answered `500` ("Unable to get boundary
  for multipart"). The document now lists the body as `application/json` and describes it: a JSON
  object with the ID token in a required `idToken` field. Only the documentation changed; the
  server reads the same requests as before. [#170](https://github.com/ndexbio/ndex-rest/issues/170)
- **A `start` or `size` that is not a whole number is answered with `400`, not `500`.** This is every
  endpoint that pages with these two parameters: `GET /v3/files/folders/{folderid}/list`,
  `POST /v3/search/files`, and `GET /v3/files/sharing/list`, which gains them in this release. It
  covers text (`start=abc`), a fraction (`start=1.5`) and a number that does not fit in 32 bits
  (`size=2147483648`). The server converted these values before the endpoint ran, and reported the
  failed conversion as a server error. Found in review of
  [#167](https://github.com/ndexbio/ndex-rest/issues/167).
  - The values accepted are unchanged, with one exception: an empty `start` (`?start=`) also failed
  with `500`, and now counts as the parameter left out, which is what an empty `size` always meant.
  - The Swagger description of the folder listing said such a value was answered with `404`. That
  was true of the unit tests, not of a deployed server; the text now says `400`.
- **The OpenAPI document no longer declares `minimum: 1` for `size`** on the same three endpoints.
  The descriptions of the two listings tell a caller to pass `-1`, or any non-positive value, for
  every item, and the server accepts it, but a client that validates its request against the
  document refused that request before sending it. Only the document changed. Whether `size`
  should have an upper bound is a separate question
  ([#266](https://github.com/ndexbio/ndex-rest/issues/266)).
  - **File search is the exception, and its description now says so.** On `POST /v3/search/files`
  a non-positive `size` does not return every match: the search index is asked for at most
  `DefaultMaxSearchResultRows` rows, a server setting that is 100,000 unless configured otherwise.
  The description of `size`, which the three endpoints share, said "requests every matching row"
  there too, so a caller could take a cut-off result for the complete one. The search description
  now states the limit and says how to read the rest: request a positive `size`, advance `start`
  by that `size` after each page, and stop when the next `start` reaches or exceeds `numFound`,
  the total hit count in the response. It also says that a page can hold fewer files than `size`,
  or none, without being the last: a hit whose file has been deleted is counted until the search
  index is updated, but is not returned. The shared description now ends "unless the endpoint's
  description states a limit for it".
  - What search does is unchanged. Whether it should refuse a non-positive `size` is part of #266.
  Found in review of [#167](https://github.com/ndexbio/ndex-rest/issues/167).
- **A network upload that fails with a database error no longer leaves its file on disk.**
  `POST /v3/networks` and the MCP upload URL store the uploaded file first and create the network
  afterwards. If the network could not be created (no database connection, the folder could not be
  locked, the network or its folder could not be written), the network was rolled back and the file
  stayed, with nothing referring to it. It was removed only when the folder named by `folderId`
  refused the upload. It is now removed whenever the upload fails before its commit.
  [#241](https://github.com/ndexbio/ndex-rest/issues/241)
  - **If the commit itself fails, the file is kept.** The server cannot tell then whether the
  network was written, and a file nothing refers to is recoverable where a network with no file is
  not. Copying a network already followed this rule.
  - Nothing a client sees changes. Such an upload answered `500` before and still does. The files
  left behind did not count toward the uploader's storage usage, which is kept by the network rows;
  they took up disk space on the server.
  - **Operators:** files left by failures before this release are not removed by the upgrade.
  - Not covered, each still leaves a file behind: an upload that is cut off while its file is being
  stored ([#286](https://github.com/ndexbio/ndex-rest/issues/286)), the v2 upload
  (`POST /v2/network`) when the network cannot be created
  ([#284](https://github.com/ndexbio/ndex-rest/issues/284)), and an update of an existing network
  (`PUT /v3/networks/{networkid}`) that fails before the network's files are replaced
  ([#285](https://github.com/ndexbio/ndex-rest/issues/285)).

## [3.0.9] - 2026-10-30

### Changed

- **Search and user endpoints return 503 when the search service is unreachable or does not answer in
time; retry later.** They previously returned 500, or hung for up to 10 minutes. Each search request is
now bounded by `SolrRequestTimeout` in `ndex.properties` (seconds, default 15).
- Singleton for the solr client across jvm, avoid the per-request churn creation and thread usage.

### Removed

- **The `ndex-networks` Solr core.** Nothing has read it since search moved to `ndex-nfs`; the server no
longer creates it at startup or writes to it, and `SolrIndexBuilder global-networks`, which only rebuilt
it, is gone. `all`, `all-networks-online` and `<networkUUID>` now rebuild the per-network query cores
only.
  - **Operators:** an existing server keeps the core until it is unloaded. Once on this release, run
  `curl "http://localhost:8983/solr/admin/cores?action=UNLOAD&core=ndex-networks&deleteIndex=true&deleteInstanceDir=true"`.

### Fixed

- **Search no longer stalls server-wide under bursts of requests.** Every search used to build and tear
down its own connections to Solr; the server now keeps one shared connection pool for its lifetime. [#225](https://github.com/ndexbio/ndex-rest/issues/225)

## [NDEx REST Helm 0.1.0] - Unreleased

### Added

- **The first release of the ndex-rest Helm chart**, `ndex-rest-helm`. It is published as
`oci://registry-1.docker.io/ndexbio/ndex-rest-helm:0.1.0` and as `ndex-rest-helm-0.1.0.tgz` on its
GitHub release. It installs with Helm 3.8 or later, or Helm 4, without `helm repo add`. It deploys
`ndexbio/ndex-rest:3.0.8` (its `appVersion`) as one replica on one ReadWriteOnce volume, which
`helm uninstall` keeps. Setting `storage.existingClaim=ndex-pvc` mounts the volume of an install made
with `kubectl apply`. Start with [`docker/RUNBOOK.md`](docker/RUNBOOK.md), "NDEx on Kubernetes with
Helm"; [`docker/ndex-rest-helm/README.md`](docker/ndex-rest-helm/README.md) lists every value.

### Removed

- **The static manifest `docker/k8s-ndex-deployment.yml`.** `make k8s-yml` now renders the same
deployment from the chart into `dist/k8s-ndex-deployment.yml`, for `podman kube play`. The volume is
still named `ndex-pvc`, so existing Podman installs keep their data.

## [3.0.8] - 2026-09-25

### Changed

- **The `public-nfs` and `private-nfs` Solr cores are now one core, `ndex-nfs`.** Each core computed
relevance from its own corpus statistics, so their scores were never comparable — measured in
production, the same query scored 61.12 in one and 70.92 in the other. A caller wanting both their
public and private files therefore had to search twice and sort the union of two unrelated number
ranges, which is the root of [#199](https://github.com/ndexbio/ndex-rest/issues/199).
[#209](https://github.com/ndexbio/ndex-rest/issues/209)
  - **`POST /v3/search/files` with `visibility` omitted now returns everything the caller may see**,
  ranked as one result set: public files plus, when authenticated, their own private and unlisted files
  and everything shared with them. It previously returned public files only. **Anonymous callers are
  unaffected** — public files were always the whole of their access.
  - **Files of different visibilities are now ranked against each other, on both APIs.** One query scores
  every file the caller may see against one corpus, so a private file of their own can sit between two
  public ones when that is where its relevance puts it. Public results no longer precede private ones as
  a group: relevance alone decides the order. Previously no client could produce this list — merging two
  responses could only append one to the other, and their scores came from different corpora.
  - **`visibility=PUBLIC` and `visibility=PRIVATE` return exactly what they returned before**, and
  `UNLISTED` is still rejected with `400`. What each request returns:
    - **omitted** — authenticated: every public file, everything they own, and private files shared
      with them. Anonymous: every public file.
    - **`PUBLIC`** — authenticated: every public file, plus their own unlisted ones. Anonymous: every
      public file.
    - **`PRIVATE`** — authenticated: their own private files, plus private files shared with them.
      Anonymous: rejected with `401`.
  - **A search asking for `WRITE` or `ADMIN` without credentials now returns nothing.** A permission on
  a search query asks which files the caller may change, and an anonymous caller may change none, so the
  answer is an empty result set; it previously returned every public file. **This is not a breaking
  change** — those files remain readable by anyone, and a search that omits the permission or asks for
  `READ` still returns them. Authenticated `WRITE` and `ADMIN` searches are unchanged.
  - **`POST /v2/search/network` paginates correctly for authenticated callers, and its results are now
  interleaved by relevance.** This endpoint has no `visibility` parameter and always returned everything
  the caller could see; what changes is the order and the paging. It previously concatenated a public
  page with a private one, so every public result preceded every private one and the two halves carried
  scores from different corpora. Each core was also paged independently, so a request for N rows could
  return up to 2N — N from each — and successive pages were not a partition of one result set.
  `numFound` is now the count of matching documents rather than a sum over two cores; the two agree
  except where the stranded-document defect had left the same file in both. Anonymous callers are
  unaffected, since only the public core was ever queried for them.
  - A visibility change now rewrites the indexed document in place rather than moving it between cores,
  which removes the class of defect that could strand a stale copy in the core a document had left.
  - **Operators:** the `ndex-nfs` configset must be installed on the Solr server before the upgraded
  application starts, and `SolrIndexBuilder nfs` (or `GET /v3/admin/reindex-v3`) must then populate the
  new core. `public-nfs` and `private-nfs` are left untouched as the rollback path. Containers install
  the configset automatically on start, including on an upgrade over an existing volume.

### Fixed

- **Editing a network now updates search.** Every endpoint that changes a network skipped the
re-index unless its index level was set, and that column defaults to `NONE` — so the edit reached
Postgres and never reached Solr, leaving the network findable only as it used to be. This affected
renames, visibility changes, content replacement and aspect updates alike. Index level no longer
affects whether a network is findable.
  - **Operators:** run `SolrIndexBuilder nfs` (or `GET /v3/admin/reindex-v3`) once after upgrading to
  resync anything stranded before the fix.
- **Sharing a network no longer triggers a re-index.** Search stores no permission state, so a grant
or revoke could not change the indexed document. Who may find a network is resolved on every query and
still takes effect on the grantee's next search.
- **Renaming a folder or shortcut no longer moves it to the top level.** `PUT /v3/files/folders/{folderid}`
and `PUT /v3/files/shortcuts/{shortcutid}` wrote the parent on every request, so a body that carried only
a name relocated the item out of its folder — silently revoking the access its grantees inherited from
that folder. An omitted parent now leaves the item where it is, matching how the same requests already
treat an omitted name or description.
- **`PUT /v2/network/{networkid}/summary` answers a partial body with `400` instead of `500`.** It
overwrites name, description, version, visibility and properties together, so a payload without a
visibility is a bad request rather than a server error. Use `PUT /v2/network/{networkid}/profile` to
change a subset of those fields.

## [3.0.7] - 2026-09-21

### Breaking Changes

- **`GET /v3/files/folders` and `GET /v3/files/shortcuts` have been removed.** Both listed everything
the caller owned at any depth behind a `limit` with no pagination, which is what made them worth
retiring. Use `GET /v3/files/folders/{folderid}/list` instead — it accepts the `home` literal for the
caller's top level, paginates with `start`/`size`, and enforces per-child visibility, which the removed
endpoints never did. [#163](https://github.com/ndexbio/ndex-rest/issues/163)
  - Your folders: `GET /v3/files/folders/home/list?type=folder`, keeping entries whose `type` is
  `folder` — folder-targeted shortcuts are returned alongside them by design.
  - Your shortcuts: `GET /v3/files/folders/home/list?type=shortcut` (see Fixed — this filter used to
  return nothing and now works).
  - **Behavior change:** the replacement is per-level, not flat any-depth — one call returns only the
  items directly under the folder named, so enumerating a whole tree now costs one call per folder. It
  also returns `FileItemSummary` rather than `NdexFolder`/`NdexShortcut`.
  - Unaffected: the `POST` creates on the same two paths, and the MCP `get_folder` tool's `list` mode,
  which still returns every folder the caller owns at any depth. (`browse` mode does change — see
  Changed.)
  - Client impact: the Java client is updated separately to stop calling these endpoints. The Python
  `ndex2-client` and the `ndex3` web app never called them and are unaffected.

### Added

- **`GET /v3/files/folders/{folderid}/list` accepts `start` and `size`.** `start` is a zero-based row
offset (default `0`); `size` caps the page. **This endpoint defaults to returning every item**, so an
unparameterised call behaves exactly as before — pass `-1` (or any non-positive value) to request all
items explicitly. Both also apply to the `"home"` folder literal and to key-authorized requests. The
window is applied in the database rather than after fetching every row, so a page no longer pays for
the children it does not return. [#168](https://github.com/ndexbio/ndex-rest/issues/168)
  - A `start` beyond the last item returns `200` with an empty array, not an error. A negative `start`
  is rejected with `400`.
  - The response is still a bare array with no total. Use
  `GET /v3/files/folders/{folderid}/count`, which applies the same visibility rules. Note the two are
  not directly comparable under a `type` filter, since `/list?type=network` also returns
  network-targeted shortcuts while `FileCount.network` does not count them.
  - **Behavior change:** listings are now ordered by last modification time descending (nulls last,
  tie-broken by UUID) instead of grouped folders-then-networks-then-shortcuts in an order the database
  never pinned. One consistent order is required for paging to be coherent — otherwise `size=-1` and
  `size=1000` would disagree about what the first page is. The rows returned are unchanged.
  - The same ordering change reaches the v2 network-set member list
  (`GET /v2/networkset/{networksetid}`), whose members are emitted in the order the folder listing
  produced them.
  - The MCP `get_folder` tool's `browse` mode is unaffected: it still returns every item and exposes no
  paging parameters of its own.

- **Folder entries in `GET /v3/files/folders/{folderid}/list?format=compact` now carry `creationTime`
in `attributes`.** It arrives as epoch milliseconds — a plain JSON number, not a formatted timestamp —
inside the generic `attributes` map next to `description`, because `FileItemSummary` has no
`creationTime` field of its own in any released `ndex-object-model`. Purely additive: no existing field
changed, moved or was removed. [#163](https://github.com/ndexbio/ndex-rest/issues/163)
  - **Why:** it is the one field the removed `GET /v3/files/folders` returned that the folder listing
  did not, so the endpoint now standing in for it conveys the same information.
  - **Where you will and will not see it:** folders only, and only under `format=compact` — the
  default `update` view omits it, along with `description` and `visibility` (see Fixed, below).
  Network and shortcut entries are deliberately untouched: nothing was taken away from them, and no
  endpoint returning *their* creation time was removed, so there is nothing to make up for.

### Changed

- **The MCP `get_folder` tool's `browse` mode now defaults to `format=compact`** (was `update`), so
its items carry `description`, `visibility`, folder `creationTime` and network `edgecount` — the
metadata the tool always advertised but its own default suppressed. This is an output-model change for
MCP clients: strictly more fields, none removed or renamed. An explicit `format` argument is honoured
exactly as before, and the REST endpoint's own default is unchanged.
[#163](https://github.com/ndexbio/ndex-rest/issues/163)

### Fixed

- **`?type=shortcut` on `GET /v3/files/folders/{folderid}/list` returned an empty array; it now returns
the shortcuts.** A shortcut is a pointer at a folder or a network, so it counts as a way of seeing
whatever it points at — `type=folder` returns folders plus shortcuts pointing at folders, and
`type=network` likewise. `type=shortcut` is the one value that asks for shortcuts themselves, but it
was being applied to what each shortcut *points at*, and nothing points at a shortcut, so it always
matched zero rows. Listing shortcuts no longer needs an unfiltered call and client-side filtering, and
`/list` no longer contradicts `/count`, which has always reported a shortcut count.
[#163](https://github.com/ndexbio/ndex-rest/issues/163)
  - Additive in practice: this filter previously returned nothing, so no caller can have depended on
  its results. `type=folder` and `type=network` are unchanged.

- **The `format` parameter's two views were documented backwards.** `compact` is the **fuller** view —
it adds `description` and `visibility` (plus `edgecount` for networks and `creationTime` for folders) —
while `update`, the endpoint default, omits them. The Swagger description on
`GET /v3/files/folders/{folderid}/list` and the `get_folder` tool schema both claimed the reverse.
Documentation only; `/list` behavior is unchanged and callers passing an explicit `format` see no
difference. [#163](https://github.com/ndexbio/ndex-rest/issues/163)

- **`GET /v2/user/{userid}/networksets` no longer scans nested folders.** A
network set is always created at the owner's home root, so the listing is now scoped there and the
nested folders are skipped. `networkSetCount` from
`GET /v2/user/{userid}/networkcount` is scoped the same way, so it still equals the unpaged length
of the list. [#164](https://github.com/ndexbio/ndex-rest/issues/164)
  - **Behavior change:** a folder nested inside another folder is no longer listed or counted.
  - The MCP `get_folder` tool's `list` mode is unaffected — it still returns every folder the user
  owns, at any depth. (`GET /v3/files/folders/` was also unaffected by this fix, but has since been
  removed outright — see Breaking Changes.)

## [3.0.6] - 2026-08-28

### Added

- **`GET /v3/files/folders/{folderid}/count` accepts the `"home"` folder literal.** Passing `home` in
place of a UUID returns the counts of the signed-in user's top-level networks, folders and shortcuts —
the items with no parent folder. The caller must be authenticated; an anonymous request is rejected with
a 401. This matches the `"home"` support the `/list` endpoint already had, so a client rendering a home
page no longer has to special-case the count call. [#178](https://github.com/ndexbio/ndex-rest/pull/178)

- **`isCertified` on file listings** — network entries from `GET /v3/files/folders/{folderid}/list`, `GET /v3/users/{userid}/home`, `GET /v3/files/sharing/list` ("shared with me"), `GET /v3/files/trash`, `GET /v2/user/{userid}/showcase`, the MCP `get_folder` tool, and `POST /v3/search/files` now report `isCertified` alongside the existing `doi`. Further details in [ndex-object-model/60](https://github.com/ndexbio/ndex-object-model/pull/60). [#195](https://github.com/ndexbio/ndex-rest/pull/195)
  - **How to read it — `isCertified` is only meaningful together with `doi`:**
    - `doi` **absent** → certification is **not applicable**. `isCertified` reports `false`; ignore it.
    - `doi` **present** and `isCertified` **`false`** → **pre-certified**. The network still accepts a
    reference via `PUT /v2/network/{networkid}/reference`, which certifies it.
    - `isCertified` **`true`** → **certified**. Locked; the reference can no longer be set.

    `doi` may be the sentinel `"Pending"` while a mint is in flight, so a present `doi` does not imply
    a resolvable DOI — the pre-certified test above holds for both `"Pending"` and a minted DOI.
  - The `ndex-object-model` dependency advances 3.0.3 → 3.0.6, which is what carries the new field.
  - **Why it is needed:** `doi` alone cannot distinguish a *pre-certified* network from a certified
  one. A DOI requested with `isCertified=false` leaves the network locked but still able to receive
  its reference via `PUT /v2/network/{networkid}/reference`, and a DOI may be minted before that
  happens — so a network can carry a real DOI while `certified` is still false. A client asking "can
  this network still take a reference?" previously had to fetch the full network summary for every
  row in a listing.
  - **The value is always present for `type=NETWORK`**, as `true` or `false`. It is absent only for
  `type=FOLDER` and `type=SHORTCUT`, which have no certification state, and on servers older than
  3.0.6, which do not report it at all. Absence therefore means *not applicable*, never *unknown* —
  use `doi` per the rule above to tell "not applicable" from "not yet certified".
  - `POST /v3/search/files` keeps its existing `attributes.isCertified` copy, so consumers of that
  key continue to work. It is now a deprecated alias of the top-level field and always carries the
  same value.
  - `GET /v3/files/trash` also begins reporting `doi`, which it never did before; without it the
  reading rule above could not be applied to trashed networks.
  - No database migration is required; the `certified` column already existed and was simply not
  selected.

### Fixed

- **`POST /v3/networks` no longer rejects large network uploads with HTTP 413.** Tomcat applies its
default 2 MB `maxPostSize` to `multipart/form-data` requests when the servlet declares no
`<multipart-config>`, so uploading a CX2 network above that size failed outright with *413 Payload Too
Large* before any of the service code ran. `web.xml` now declares the REST servlet's multipart limits
explicitly as unlimited (`max-file-size` and `max-request-size` of `-1`, with a 1 MB
`file-size-threshold` so larger parts spill to disk rather than being buffered in memory). Network size
is now bounded only by the account's disk quota, as intended. [#180](https://github.com/ndexbio/ndex-rest/pull/180)

- Swagger documentation for `GET`, `DELETE`, `PUT /v3/files/folders/{folderid}` and `GET /v3/files/folders/{folderid}/accesskey` now explicitly states that these endpoints do not support the `"home"` folder literal and require a valid UUID. [#176](https://github.com/ndexbio/ndex-rest/issues/176)

- Swagger documentation for `POST /v3/files/copy` now states that omitting `targetId` (or setting it to
`null`) copies the network or shortcut into the caller's home directory, and moves the "copying folders
is not supported" note into the 500 response list where that condition is actually reported. [#179](https://github.com/ndexbio/ndex-rest/pull/179)

- **Certifying a network no longer leaves it stuck at `completed:false`.** `PUT /v2/network/{networkid}/reference` queues a reindex that added the network's `name` twice — once from the summary and again from the CX `networkAttributes` aspect — which the `-nfs` cores reject because `name` is not multi-valued. The duplicate is gone, and a Solr rejection is now recorded as an index error instead of escaping the task uncaught and leaving no diagnostic. [#197](https://github.com/ndexbio/ndex-rest/issues/197)

- **`POST /v3/batch/files/setvisibility` let an owner change the visibility of a network with a DOI.** [#195](https://github.com/ndexbio/ndex-rest/pull/195)
  - `PUT /v2/network/{networkid}/systemproperty` has always refused this, but the v3 files path reaches
  the same field through a different handler that checked ownership only. ndex3 and other v3 clients use
  that path, so the restriction was effectively unenforced.
  - **Why it matters:** a DOI's target URL is registered with EZID once, at mint time, and is never
  updated. A certified network is minted PUBLIC and therefore carries no access key in that URL, so
  making it PRIVATE afterwards leaves the published DOI resolving to a network readers cannot open,
  with no way to repair it.
  - The guard keys off `hasDOI`, matching the v2 endpoint, so a network left read-only by a failed mint
  is frozen too. Cancelling the DOI request clears the DOI and releases the restriction.

- **`GET /v3/users/{userid}/home` returned different fields depending on who was asking.** [#195](https://github.com/ndexbio/ndex-rest/pull/195)
  - A signed-in user viewing **someone else's** page received network entries with no `isReadOnly`,
  `errorMessage`, `warnings`, `isCompleted`, `isValid`, `doi` or `isCertified` — strictly less than
  an **anonymous** visitor to the same page received. Client apps therefore dropped DOI badges,
  read-only indicators and validation warnings for signed-in viewers only.
  - `listNetworksSharedBySpecificUser` now selects the same status columns as the owner and anonymous
  branches, so all three return the same shape.
  - That method also read its result set **positionally**, with indices that shifted on the `compact`
  flag; it now reads by column label like its siblings.

- **A failed Solr index no longer erases the reason a network failed to load.** [#196](https://github.com/ndexbio/ndex-rest/pull/196)
  - Reindexing a network read `aspects_cx2/attributeDeclarations` after checking only that
    `aspects_cx2/networkAttributes` existed. A network whose CX2 failed validation has the first file
    and not the second — the loader throws before writing it — so the read failed with
    `FileNotFoundException`, and the handler wrote `"Failed to create Index on network. Cause: ..."`
    over the CX2 validation message that was the only record of what was actually wrong.
  - An index failure is now recorded only when the network carries no error or already carries an
    index error. The same precedence
    `SolrTaskRebuildNetworkIdx` and `NFSReIndexer` apply when clearing an index error.


## [3.0.5] - 2026-08-17

### Fixed

- network name from /v3/files/folders/{folderid}/list is now swagger doc'd as optional, further details in [ndex-object-model/55](https://github.com/ndexbio/ndex-object-model/pull/55). [#166](https://github.com/ndexbio/ndex-rest/pull/166)
  - The `ndex-object-model` dependency advances 3.0.2 → 3.0.3, which is what carries the swagger change.
  - `docker/k8s-ndex-deployment.yml` now sets `strategy: type: Recreate`. All service state lives on a
    single ReadWriteOnce PVC, and the default RollingUpdate briefly runs two pods against it. Operators
    applying that manifest should take this change with the release.
- `POST /v3/search/files` now reports `visibility` on FOLDER results. [#173](https://github.com/ndexbio/ndex-rest/pull/173)
- **Folder `read`/`write` permissions now propagate to everything nested inside the folder.** [#172](https://github.com/ndexbio/ndex-rest/pull/172)
  - Granting a user access to a folder gives them that access on the networks, subfolders and shortcuts
  it contains — including items added *after* the grant was made. 
  - **A folder's owner can now see and edit what collaborators put in it.** Propagation previously wrote
  records only for the person being granted access, never for the owner, so the person who created and
  shared a folder could not open or update the networks their collaborators had added to it. This
  affected every endpoint: folder listings, item counts, network and folder retrieval, and updates.
  - **Shortcuts resolve from their target.** A shortcut is readable exactly when the thing it points at is
  readable, per the specification's rule that permissions cannot be set on a shortcut directly. A folder
  full of shortcuts — which is what every migrated network set is — now lists and opens correctly for
  the people it is shared with. folder owner cannot widen access to content they do not own.
  - **Revoking a folder share no longer revokes unrelated network shares.** This is a separate,
  pre-existing defect hardened as part of this work. Removing someone's access to a folder used to
  cascade over the entire subtree and delete their access to *every* network beneath it. Revocation now removes only the folder grant itself; direct network grants are untouched.

### Changed

- **Folder `read`/`write` permissions now propagate to everything nested inside the folder.** [#172](https://github.com/ndexbio/ndex-rest/pull/172)
  - **Restoring from trash now agrees with what folder listings show.** Restoring an item into a folder you hold *inherited* write access on returns it to that folder. Previously the check looked only for access granted directly on that folder, so a user who was fully entitled to restore the item had it silently relocated to their home instead.
  - **The "shared" indicator reflects effective sharing.** An object exposed only through a grant on an
  ancestor folder previously displayed as *not shared*, leaving an owner with no signal that it was
  visible to others. It now displays as shared.
  - **"Shared with me" lists only folders shared with you directly.** Previously a grant created records on
  every nested folder as well, so subfolders appeared as separate top-level entries. Nested folders are
  now reached by opening the shared parent. This is an intentional change: the list is shorter and
  reflects what was actually shared.
  - **`POST /v3/networks?folderId=` and `POST /v3/batch/networks/move` now authorize the target folder.**
  a network could be placed into any folder by id — including
  one belonging to a user the caller had no relationship with. Both now require ownership or effective
  write access on the destination. A **read-only** grantee can no longer place or move networks into a
  folder shared with them. Requests are rejected before the network is created, so a refused upload
  leaves nothing behind.
  - **`POST /v3/files/sharing/members` rejects permissions other than `READ` and `WRITE`** with a 400.
  Other values were previously accepted and stored, then ignored by every access check — the grant
  appeared to succeed while conferring nothing.
  - **An unlisted file is no longer surfaced to people it was shared with.** The specification is that an
  unlisted file is searchable by its owner alone — being unlisted removes it from *results*, it does not
  restrict who may open it by id. A file the owner had deliberately unlisted would still appear in a
  collaborator's search results. It no longer does, folder grant does not surface it either. Opening an unlisted file by id does follow folder grants.
  - **A shortcut you cannot reach is no longer readable just because you can read its target.**
  `GET /v3/files/shortcuts/{id}` previously succeeded for a shortcut sitting in a folder the caller could
  not open, provided they could read whatever it pointed at — disclosing the name, target and location of
  an entry inside a private folder to anyone holding or guessing its id. A shortcut is now readable only
  when the shortcut *itself* is reachable **and** its target is.
  - **Moving a network between folders updates the search index.** `POST /v3/batch/networks/move` and
  removing a network from a network set previously left the index recording the old location, so the
  network stayed findable under the folder it had left and could not be found in the one it had joined.
  - **`SolrIndexBuilder nfs` now does what it says.** The command existed but did nothing. It now performs
  the same full rebuild of public and private indexes as `GET /v3/admin/reindex-v3`.

### Required Migrations

- **What you must run, by deployment type.**

  | Deployment | Database schema migration | One-time search reindex |
  |---|---|---|
  | **Container** | Automatic on boot — nothing to run | **Manual — required once** |
  | **WAR Deployment** | **Manual — required once** | **Manual — required once** |

  A containerized deployment automatically checks the database for schema version and latest migrations available and will run the upgrade scipt when detected is not applied yet. 

  The search reindex is **not** automatic on either deployment type. Until it has run, a user cannot
  *find* content shared with them through folder permission grants.

- Database schema migration — `schema_update_3.0.3_to_3.0.5.sql` advances the
  schema version to **3.0.5**. It:
  - adds `network_parent_idx` on `core.network (parent)`, supporting the folder-hierarchy lookups
  - creates `core.user_network_membership_archive`, a full copy of `core.user_network_membership` taken
    **before** any cleanup, so the deletion below is recoverable
  - removes the per-network access records that folder propagation had previously copied down, but only
    where the folder grant that replaces them is at least as permissive. A direct `WRITE` record sitting
    under a folder that grants only `READ` is retained, so no one's access is reduced by the migration.

- **WAR Deployments must run this db schema upgrade manually**
  ```bash
  # 3. apply this release's migration
  psql -h <host> -U <ndex_user> -d <db> -v ON_ERROR_STOP=1 -f schema_update_3.0.3_to_3.0.5.sql
  psql -h <host> -U <ndex_user> -d <db> \
    -c "INSERT INTO core.schema_version (version) VALUES ('3.0.5');"
  ```

- **WAR and Container deployments must run this one-time search reindex** Required to enable accurate search results that reflect current folder permissions. Run **one** of:

  * Option A — CLI when you have access to shell on server host refer to SolrIndexBuilder-CLI.md on how to run the cli from shell command line and you you want to do it for `nfs` command to rebuild indexes.

  * Option B — External REST endpoint (either deployment type)
  ```
  curl "http://<host>:8080/v3/admin/reindex-v3?password=<MigrationPassword>"
  ```


## [3.0.4] - 2026-07-31

### Changed

- **The `/v2/networkset` endpoints are operational again, backed entirely by v3 folders.** This reverses
  the 3.0.3 retirement below and restores the behavior the folder/shortcut specification always called
  for: *"the networkset endpoints should be deprecated in swagger, but if used the networksetid is
  equivalent to the folderid and will still continue to work."* A network set id **is** a folder id — the
  v3 migration gave every set a folder with the same UUID — so each endpoint now performs folder and
  shortcut operations internally and maps the result back onto the legacy `NetworkSet` representation.
  Existing v2 clients keep working unchanged while the storage underneath is the live v3 model. The
  frozen `network_set` / `network_set_member` tables are **never read or written**; they remain as inert
  legacy data and `NetworkSetDAO` is deleted. Endpoint status:
  - **Live (folder-backed):** `POST /v2/networkset` (creates a folder at the caller's home root),
    `PUT|DELETE /v2/networkset/{id}`, `POST|DELETE /v2/networkset/{id}/members`,
    `GET /v2/networkset/{id}`, `GET|PUT /v2/networkset/{id}/accesskey`,
    `PUT /v2/networkset/{id}/systemproperty`, and `GET /v2/user/{userid}/networksets`. All remain marked
    deprecated in Swagger, and every description now states which folder operation it performs and where
    it diverges from the legacy behavior.
  - **`networkSetCount` is restored** to `GET /v2/user/{userid}/networkcount`. It counts the user's
    folders using the same predicate the list endpoint pages over, so the number always equals the
    unpaged length of `GET /v2/user/{userid}/networksets`.
- **Behavior differences to be aware of**, all documented per-endpoint in Swagger:
  - `showcased`, `doi` and `properties` have no folder equivalent, so they are not stored or returned:
    `showcased` is always `false`, `doi` absent, `properties` empty. `PUT /{id}/systemproperty` accepts
    `showcase` and does nothing with it, and `?showcase=true` on the list endpoint is a **no-op filter**
    rather than one that returns showcased sets only.
  - `DELETE /v2/networkset/{id}` trashes the folder **and everything in it** (subfolders, shortcuts, and
    any networks parented inside), recoverable via `POST /v3/files/trash/restore`.
  - `POST /{id}/members` adds each network as a **shortcut** and now validates every posted id against
    the caller's read access **before** writing anything, so one unreadable id rejects the whole request
    and creates nothing. This makes real a rule the legacy Swagger stated but no code enforced.
  - `DELETE /{id}/members` **permanently** deletes a member shortcut (no trash entry), leaving the target
    network untouched. A network parented **directly** in the folder is instead **moved to the caller's
    home root** rather than deleted; one the caller does not own is left in place.
  - `GET /{id}/accesskey` is strictly a read — unlike releases before 3.0.3 it no longer creates or
    enables a key as a side effect of the GET.
  - **A set's access key reaches only member networks owned by the set's owner.** Legacy `network_set`
    key validation had no such condition, so a set containing another user's network used to unlock it by
    key and no longer will. This same-owner guard is deliberate (see the V3 Migration Guide): without it
    anyone could grant anonymous read to another user's private network by shortcutting it into a keyed
    folder.
  - **Folder visibility now governs reading a set.** Sets are PRIVATE by default — as is every set the
    v3 migration converted — so `GET /v2/networkset/{id}` returns **401** to an anonymous or
    non-permitted caller, where the legacy endpoint returned the set header to everyone because
    `network_set` had no visibility column. Supply an access key, or make the folder PUBLIC via
    `PUT /v3/files/folders/{folderid}`, to restore anonymous reads. The same rule applies to
    `GET /v2/user/{userid}/networksets`, which lists only the folders the caller may read. This is
    deliberate: a network set and a folder are the same row, and serving it under weaker rules on `/v2`
    than on `/v3` would let anyone holding a folder id read its name and description unauthenticated.
    Member filtering is unchanged — a readable set still exposes only the member networks the caller
    can read.
  - **A network set now has a visibility, and it is enforced.** `network_set` had no visibility column, so
    the retired archive reads returned a set's metadata to anyone. A folder is `PRIVATE` unless changed —
    as are all migrated sets — so `GET /v2/networkset/{id}` returns **401** to a caller who cannot read
    the folder. Anonymous sharing of a set is done with its access key (which bypasses visibility) or by making the folder `PUBLIC`.
  - **Members are still filtered by each member network's readability**, matching the legacy contract —
    *not* by the visibility of the shortcut that references it. Member shortcuts are created `PRIVATE`, so
    filtering on the shortcut would have returned an empty member list for every non-owner, including on a
    PUBLIC set of PUBLIC networks.
  - A soft-deleted (trashed) set returns **404** even to a holder of its access key.
  - `PUT /v2/networkset/{id}` treats an omitted (null) `description` as "leave unchanged", whereas the
    legacy endpoint **cleared** it in that case. Send an empty string to clear it.
  - `PUT /v2/networkset/{id}` distinguishes the states of the target id: it updates a set you own, creates
    one if the id is unused (the legacy upsert), returns **401** if the set exists and belongs to someone
    else, and **404** if it is in the trash.

### Fixed

- **A cascading folder delete no longer orphans its descendants' Solr documents.**
  `DELETE /v3/files/folders/{id}?force=true` removes or trashes the whole subtree at any depth, but only
  the named folder's index entry was being cleared — every descendant folder, network and shortcut kept a
  document that nothing would ever re-index over, leaving permanent phantom hits in
  `POST /v3/search/files`. `FolderDAO.deleteFolder` now reports the ids it affected and the caller clears
  all of them in one batched task. The same gap in the trash purge paths
  (`DELETE /v3/files/trash`, `DELETE /v3/files/trash/{uuid}`) is fixed the same way. A cascading
  `permanent=true` delete still bypasses the network-delete preconditions and leaves CX files on disk;
  that is tracked separately.

- Solr Reindex Builder emits warnings in logs when unable to finalize reindex writes. Reindexing was muffling errors that occurred during solr reindexing, so was not able to detect when reindexing was actually not working, as it just reports 0 reindexed counts per network. Now it will log WARN statements per network that fails to correctly rebuild solr index for a given network.  [#153](https://github.com/ndexbio/ndex-rest/pull/153)

## [3.0.3] - 2026-07-25

### Breaking Changes

- **The NDEx network set feature has been removed**, except for read-only endpoints re-enabled for backward-compatible reads of legacy data. All `/v2/networkset` *write* endpoints return **HTTP 501 Not Implemented**. New network sets can no longer be created; use folders + shortcuts + folder access keys instead — see the [V3 Migration Guide](docs/V3-Migration-Guide.md). Endpoint status:
  - **Re-enabled (read-only):** `GET /v2/networkset/{id}`, `GET /v2/networkset/{id}/accesskey`, and `GET /v2/user/{userid}/networksets` now serve the frozen, archived `network_set` / `network_set_member` tables directly — `GET /v2/networkset/{id}` returns the archived set (members filtered to networks the caller can read, a valid access key returning all); `GET /v2/networkset/{id}/accesskey` returns the archived key to the set owner; `GET /v2/user/{userid}/networksets` returns the archived sets owned by the user (members filtered to the networks the caller can read; honors `offset`/`limit`/`summary`/`showcase`). All are marked deprecated/archived in Swagger.
  - **Retired → 501:** `POST /v2/networkset`, `PUT|DELETE /v2/networkset/{id}`, `POST|DELETE /v2/networkset/{id}/members`, `PUT /v2/networkset/{id}/accesskey`, `PUT /v2/networkset/{id}/systemproperty`.
  - The `networkSetCount` field is removed from `GET /v2/user/{userid}/networkcount` response model.
  - The legacy `network_set` / `network_set_member` tables are retained as frozen/read-only; the `network_set_member → network` foreign key is dropped so the tables no longer couple to network deletion.
- **Swagger / OpenAPI** — every removed network-set endpoint is marked `deprecated` with a documented `501` response.
- **`GET /v3/networks/{networkid}/DOI` removed.** The v3 DOI-mint endpoint is deleted; it duplicated the v2 admin DOI flow (`POST /v2/admin/request` with `type=DOI`), which remains the single DOI mechanism. The endpoint existed only to serve a two-step, asynchronous DOI workflow (a DOI request emailed an admin a link — `…/DOI?key=<encrypted-network-id>&email=…` — which the admin clicked to mint). That workflow was retired in Feb 2024 ("Mint DOI immediately when user requests", UD-2788): the request handler was changed to mint synchronously in-process, and the email/link generation was commented out. Since then nothing has generated that link and nothing consumed the endpoint's `key` parameter, so the endpoint had been dead code — its removal breaks no live flow.

### Changed

- **DOI requests auto-manage network access.** `POST /v2/admin/request` with `type=DOI` no longer requires the caller to allocate an access key. A network that stays **PRIVATE** gets a network-scoped access key embedded in the minted DOI viewer URL — an access key already on the network is **reused** (enabled if it was off), otherwise one is **generated**. A **certified** request makes the network **PUBLIC** with **no** access key (and no longer leaves a stray access key enabled on it). Edge case: a PRIVATE network with no enabled access key at mint time is rejected with **400 Bad Request** (a data-integrity guard, to avoid minting an `accesskey=null` URL) — recover by issuing a `type=Cancel_DOI` request, then retry.
- **Access-key validation now follows the v3 folder hierarchy (issue #133).** A key is valid for a network when it matches the network's own access key or an enabled key on any ancestor folder (full-chain accrual); the legacy `network_set`-based validation path was removed. Access-key-authorized `GET /v3/files/folders/{id}/list` and `…/count` now return only the key-accessible children (folders + networks + shortcuts). 
- Created one-off CLI migration (`DbMigrationTool`) of shortucts, replaces by reparenting any single-folder shortcut target into the access-keyed parent folder. 


## [3.0.2] - 2026-07-07

### Added

- **OAuth register & reset URLs in admin status** — `/admin/status` (v1 & v2) now returns the OAuth register URL, reset URL, and client id so client apps (e.g. cy-ndex-2) can surface real register/reset links to users. Swagger docs added for the new fields; the register redirect points at `/swagger/index.html`. See [#97](https://github.com/ndexbio/ndex-rest/pull/97), [#99](https://github.com/ndexbio/ndex-rest/pull/99).
- **`unlist_none` reindex option** — New option to unlist public networks whose Solr index level is `NONE`. Network locking is scoped to the DB-update window (not held across the reindex op) with rollback on error. See [#96](https://github.com/ndexbio/ndex-rest/pull/96).
- **Folder/shortcut `visibility`** — `visibility` (`PUBLIC`/`PRIVATE`/`UNLISTED`) can now be set on folder and shortcut create/update requests (`POST`/`PUT /v3/files/folders` and `…/shortcuts`, and the MCP `manage_folder` tool), defaulting to `PRIVATE` when omitted, and is reported on folder/shortcut read responses. Requires `ndex-object-model` 3.0.2-SNAPSHOT. See [#129](https://github.com/ndexbio/ndex-rest/pull/129) (closes #127).

### Breaking Changes

- **The NDEx group feature has been removed.** All group endpoints now return **HTTP 501 Not Implemented**, and group-based network permissions no longer exist (a user reaches a network only by ownership or a direct user permission). Use folders + visibility + folder permission sharing instead — see the [V3 Migration Guide](docs/V3-Migration-Guide.md). Affected endpoints:
  - `POST|GET|PUT|DELETE /v2/group/{id}` and its `…/membership`, `…/permission`, and `…/permissionrequest[/{requestid}]` sub-paths → 501 (the entire `/v2/group` resource is retired).
  - The v1 `/group` resource (create/get/update/delete, `/search`, `/groups`, `/{id}/member/*`, `/{id}/network/*`, `/{id}/user/*`, `/{id}/membership/*`) → 501.
  - `GET /v2/user/{id}/membership` and `…/membershiprequest[/{requestid}]` (POST/GET/PUT/DELETE — the JoinGroup flow) → 501.
  - v1 `GET /user/{id}/group/{permission}/{start}/{size}` and `GET /user/membership/group/{groupid}` → 501.
  - `POST /v2/batch/group` (get groups by UUIDs) → 501.
  - `POST /v2/search/group` (search groups) → 501.
  - `GET /v2/network/{id}/permission` — `type=group` now returns 501; `type=user` is unchanged.
  - `DELETE /v2/network/{id}/permission` and `PUT /v2/network/{id}/permission` — supplying the `groupid` parameter now returns 501; the `userid` path is unchanged.
  - The membership/permission request accept flow no longer grants group permissions; only `UserNetworkAccess` requests are actionable (group requests can no longer be created).
- **Request parameter changes**
  - Removed the `directOnly` query parameter from `GET /v2/user/{id}/permission` (group-derived permissions no longer exist, so it had become a no-op).
  - v1 `GET /user/membership/network/{networkid}/{directonly}` → path shortened to `…/{networkid}` (the `{directonly}` path segment was removed).
- **Response / content changes**
  - `GET /v2/network/{id}/permission?type=user` no longer includes any group entries (the response schema is unchanged; group rows simply never appear).
  - Admin status (`/admin/status`, v1 & v2) `groupCount` is now always `0`.
- **Swagger / OpenAPI** — all removed group endpoints are marked `deprecated`; the mixed network-permission endpoints have updated descriptions noting that group access is no longer supported.
- [#112](https://github.com/ndexbio/ndex-rest/pull/112)

### Fixed

- **Edgeless-network search ranking** — Networks with zero edges are now pushed to the bottom of Solr search results instead of ranking equally with content-bearing networks. See [#123](https://github.com/ndexbio/ndex-rest/pull/123) (closes #116/#114).
- **Invalid UUID handling on v3 search** — v3 search endpoints that take a UUID path parameter now return **400 Bad Request** for a malformed UUID instead of a generic 500. See [#106](https://github.com/ndexbio/ndex-rest/pull/106).
- **Shortcuts in network search** — Added an explicit `includeShortcuts` flag and removed redundant logging and network lookups that treated shortcuts as networks. See [#105](https://github.com/ndexbio/ndex-rest/pull/105) (relates to #101).
- **Reindex healing of networks stuck in error state** — `SolrIndexBuilder` now clears a network's `error` flag after a successful reindex, so batch reindex can heal networks that were stamped with an error while Solr was unreachable. See [#93](https://github.com/ndexbio/ndex-rest/pull/93).

## [3.0.1] - 2026-06-18

### Fixed

- **Out-of-memory (OOM) fix** — Addressed a memory issue that could lead to OOM conditions in production workloads. See [#103](https://github.com/ndexbio/ndex-rest/pull/103).


## [3.0.0] - 2026-05-27

First GA release of NDEx REST 3.0 — a major architectural upgrade from the 2.x release line, introducing a new `/v3` API surface, a hierarchical file system model, containerized deployment, and an embedded MCP server. For the full commit history of this release, refer to the [`ndex3develop`](https://github.com/ndexbio/ndex-rest/tree/ndex3develop) branch.

### Added

- **New `/v3` REST API** — Complete rewrite of all major endpoints under the `/v3` path, including `NetworkServiceV3`, `UserServicesV3`, `SearchServiceV3`, `AdminServiceV3`, `BatchService`, and `CyWebWorkspaceServices`. The v2 API remains available for backwards compatibility while v3 becomes the primary interface.

- **Folders & Shortcuts (NDEx File System)** — Hierarchical file system for organizing networks and other content. Introduces `NdexFolder` and `NdexShortcut` entities with full CRUD, visibility controls (public/unlisted/private), permission sharing, access-key-based sharing, transfer ownership, and copy operations via `FolderServiceV3`, `ShortcutServiceV3`, and `FileServiceV3`.

- **Docker Containerization** — Production-ready containerization with multi-stage Dockerfile, CI/CD release pipeline, and multi-architecture manifest publishing supporting both `arm64` and `amd64` platforms.

- **Embedded MCP Server at `/mcp`** — Model Context Protocol server embedded directly in the REST service, exposing tools (`GetFolderTool`, `ManageFolderTool`, `UpdateNetworkProfileTool`) for LLM-driven network and folder management. Includes per-request transaction logging on all MCP invocation paths.

- **Solr Search Overhaul** — Fully reworked Solr-backed full-text search with a new abstract index-manager framework providing per-entity-type indexing for networks, folders, and shortcuts. Supports visibility tiers (public, unlisted, private), inherited permissions through folder hierarchy, and a utility class for full Solr re-index from Postgres state.

- **v2-to-v3 Data Migration Framework** — New migrator service for converting existing v2 data (network sets, groups, networks, shortcuts) to the v3 schema, with configurable migration credentials, per-type batch commit frequency, and local Solr re-indexing after migration.

- **Trash Lifecycle Management** — Full trash workflow for all file types: move to trash, restore from trash, permanent delete, and clear-all-trash operations. Trash state is tracked via `show_in_trash` flag; Solr index is updated on each trash/restore event.

- **Keycloak-Gated Auth & Revised User/Group Model** — User creation is now gated on authenticated requests. Group permission APIs are deprecated in favor of folder-based sharing. `WWW-Authenticate: Basic` headers are added to all v2 API 401 responses. Multi-admin group logic is improved with priority-user selection.
