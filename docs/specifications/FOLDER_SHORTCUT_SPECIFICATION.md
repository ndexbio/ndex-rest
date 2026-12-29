# NDEx API Update for Version 3.0


# Folder and shortcut API

## Some key concepts and specs:

Here's a concise edit using a more scientific writing style:

Networks and folders are, by default, created in the owner's Home directory, which is inherently non-shareable. When a user publishes their account, their networks, shortcuts, and folders become visible on their account page based on set permissions. Anonymous users can view only public items on the account page. Authenticated users can see public items and any items for which they have been granted at least read permission.

### Definitions:

* **Files**  
  * Can be of type Folder, Shortcut, or Network  
  * Has only one owner  
  * Has a pointer to parent object  
  *   
* **Folder**  
  * Other objects can set a Folder as their parent object  
  * Home Folder  
    * Special Folder object denoting base/root folder for each owner  
    * It is the “Channel” Folder for the owner  
* **Shortcut**  
  * An object that targets a single other Folder or Network File  
  * Inherits permission of what the Shortcut targets and any permission applied to Shortcut is actually applied to what it targets  
  * It is possible for target of a Shortcut to be removed resulting in a dangling Shortcut  
* **Network**  
  * An object that represents a graph.  
  


### Definitions of Visibility:

* **PUBLIC**  
  * Means any user can view. Applies to Network and Folder.   
  * Files that are public are searchable.  
* **UNLISTED**  
  * Any user with the  link can view. Applies to Network and Folder.  
  * Files are only searchable by the owner.  
* **PRIVATE**   
  * Means only the owner can view/access/write Network or Folder Files.  
    * For others  
      * Access key can be given/assigned to a specific Network File giving whoever has the key and knows the Network File `read` access  
      * Owner has explicitly given `read` or `write` access to Network or Folder Files.  
        

### Definition of permissions: 

* `read` (can be applied to private visibility Files)
  * For `PUBLIC`/`UNLISTED` visibility Files, read is automatically applied  
    * What does mean for these entities:  
      * **Folder**  
        * Ability to see all Folders & Network Files that have `read` or `write` access  
          * Shortcut File visibility depends on read/write permission of Shortcut target  
      * **Shortcut**  
        * Inherits whatever the Shortcut targets  
      * **Network**  
        * Ability to see network from Shortcut and within Folder Files  
  * `write`  
    * What does mean for these entities:  
      * **Folder**  
        * All read permissions \+  
          * Can rename Folders and Shortcuts  
            * Can add new Networks, Shortcuts and Folders. See [Putting an item into a folder](#putting-an-item-into-a-folder)  
      * **Shortcut**  
        * It is not possible to set permission on Shortcuts. They inherit target permissions  
      * **Network**  
        * All read permissions \+  
          * Can edit, but not delete network completely  
          * Can rename
    
* Youtube  model for permissions:  
  [https://support.google.com/youtube/answer/157177?sjid=8700513507205805673-NC](https://support.google.com/youtube/answer/157177?sjid=8700513507205805673-NC)  
  

### Limits:

Folder-item limit: Each folder has a limit of `100,000` items. Folders, Networks and Shortcuts are counted toward this limit.

Folder-depth limit: A folder can’t contain more than `20` levels of nested folders.

### Listing a folder's contents:

`GET /v3/files/folders/{folderid}/list` takes `start` (zero-based row offset, default `0`) and `size`
(page size). Because a folder-item limit of 100,000 is far more than any client wants in one response,
these let a caller walk a large folder a page at a time.

* **The default is unbounded.** Omitting `size` returns every item, so a call written before pagination
existed behaves exactly as it did. Pass `-1`, or any non-positive value, to ask for all items
explicitly.
* Items are ordered by last modification time descending, nulls last, tie-broken by UUID. That order is
total and stable, so concatenating consecutive pages reproduces one unbounded listing — without the
tiebreaker, rows sharing a modification time could repeat or vanish between pages.
* A `start` past the last item is an empty array with `200`, not an error. A negative `start` is `400`,
and so is a `start` or `size` that is not a whole number.
* The response is a bare array and carries no total. `GET /v3/files/folders/{folderid}/count` gives the
counts under the same visibility rules. The two are not directly comparable under a `type` filter,
since `/list?type=network` also returns network-targeted shortcuts while `FileCount.network` does not
count them.

### Sharing:

* Only the owner can share their folders.   
* Only the owner of a Network can transfer it, and only to another user. A transfer to the Network's current owner is refused; see `POST /v3/files/sharing/transfer` below.
* The owner’s channel for exposing Networks and Folders is the owner’s Home Folder. The Home folder permissions cannot be changed.  
* Default folder permission propagation rules (endpoints need parameters to alter)  
  * Permission lists for a folder propagate downward. Networks and Folders inherit permissions from the parent.   
  * Whenever permissions of a Folder are changed, the new permission propagates recursively through all nested Folders and Networks.   
    * For example, if a Network exists in a Folder and that Folder is then moved within another Folder, the permissions on the moved Folder propagate to the Network. If the moved Folder grants the user the Network a new permission, such as `write`, it overrides their old permission.   
    * Conversely, if a Network inherits `write` from a Folder, and is moved to another Folder that provides a read permission, the Network now inherits `read permission`.

### Putting an item into a folder

One rule covers every request that places a Folder, Shortcut or Network in a Folder, whether the
request creates the item there, moves it there or copies it there.

* The caller must own the destination Folder or hold `write` on it. `write` counts whether it was
  granted on the Folder itself or inherited from a Folder above it.
* The Home folder is the caller's own and needs no check. A request that names no destination
  places the item there.
* A request that names a destination the caller cannot write to answers `401` and writes nothing.
  A destination that does not exist, or is in the trash, answers `401` as well, so the answer does
  not reveal whether a UUID is in use.
* Two operations place an item in a Folder the request does not name: restoring from the trash, and
  the Shortcut an ownership transfer leaves behind. When the rule fails for them they place the
  item in the caller's Home folder instead of failing.
* The rule is about the destination only. Taking an item out of the Folder it is in needs ownership
  of the item, and each route checks that separately.

These are the requests the rule applies to, with the field that names the destination:

| Request | Destination |
| :---- | :---- |
| `POST /v3/files/folders` | `parent` |
| `PUT /v3/files/folders/{folderid}` | `parent`, when it differs from the Folder's current parent |
| `POST /v3/files/shortcuts` | `parent` |
| `PUT /v3/files/shortcuts/{shortcutid}` | `parent`, when it differs from the Shortcut's current parent |
| `POST /v3/files/copy` (Network or Shortcut) | `targetId` |
| `POST /v3/batch/networks/move` | `targetFolder` |
| `POST /v3/batch/files/move` | `targetFolder` |
| `POST /v3/networks` | `folderId` query parameter |
| `POST /v2/networkset/{networksetid}/members` | the network set, which is a Folder: `networksetid` is its UUID, and each member is added as a Shortcut in it |
| `POST /v3/files/trash/restore` | the Folder the item was in. If the caller cannot write to it, the item is restored to their Home folder instead of being refused. |

The requests in the table check the rule up front with `FolderWriteGuard`
(`org.ndexbio.rest.services.v3.files.FolderWriteGuard`). The trash restore is the exception: it
applies the rule in `PostgresTrashDAO.canRestoreInto`, so that it can fall back to the Home folder
instead of refusing. `FolderPlacementLock` applies the rule again in the transaction that writes the
parent (see below).

Any new route that sets a parent Folder must do both: call `FolderWriteGuard`, and call
`lockFolderIfWritable` as the first statement of the transaction that writes the parent. The
database does not enforce the rule. A trashed Folder keeps its row, so the foreign key on `parent`
accepts a child that points at it.

**Items stay where they are.** Withdrawing a user's `write` on a Folder does not move the items
they put in it, and they can still rename those items there. A `PUT` can carry a rename two ways:
with `parent` left out, or with the `parent` the item is already in sent back unchanged. Neither is
a placement and neither is checked. In both forms the parent is not written: writing back the value
the request read would undo a move that another request committed in between. A `parent` that
differs from the stored one is a move, and is checked.

**v2 network sets.** A network set is a Folder and its id is the Folder's UUID, so
`POST /v2/networkset/{networksetid}/members` is treated as what it does: it creates a Shortcut in
that Folder for each posted network, and follows this rule like `POST /v3/files/shortcuts`. It used
to accept only the set's owner. A user who holds `write` on the Folder can now add members too, and
the Shortcuts belong to that user. A set that is in the trash answers `401`. The other
`/v2/networkset` write routes (update, delete, remove members, access key) change the set itself
or take items out of it, which this rule does not cover, and still require the owner.

**Uploading a network.** `POST /v3/networks?folderId=` writes the Network and its parent in one
transaction, after locking the Folder. They used to be two commits, so a failure between them left
the Network in the caller's Home folder. A refused upload leaves no Network and no stored file.

The file is stored before that transaction starts, so the transaction owns its removal. Whenever it
fails before its commit, for a refusal or for any other reason (no database connection, a lock that
cannot be taken, a statement that fails), the Network is rolled back and the stored file is removed
with it. The file used to be removed only on a refusal, and every other failure left it on disk
with no Network referring to it ([#241](https://github.com/ndexbio/ndex-rest/issues/241)). If the
commit itself fails the file is kept: it is then not known whether the Network was written, and a
file nothing refers to is recoverable where a Network with no file is not. Copying a Network
follows the same rule for the files it copies. This holds with or without `folderId`, and for an
upload through the MCP upload URL.

The removal belongs to the transaction that creates the Network, so it does not reach a file left
for another reason. Three such cases were confirmed on a running server and are not covered here:
an upload cut off while its file is being stored leaves the part that arrived
([#286](https://github.com/ndexbio/ndex-rest/issues/286)); the v2 upload (`POST /v2/network`) does
not remove its file when the Network cannot be created
([#284](https://github.com/ndexbio/ndex-rest/issues/284)); and an update of an existing Network
(`PUT /v3/networks/{networkid}`) whose database write fails before the Network's files are touched
leaves the file it stored for the update. The Network is unchanged in that case
([#285](https://github.com/ndexbio/ndex-rest/issues/285)).

An update that fails later than that is not left unchanged. The update deletes the Network's own
directory and moves the new file into its place before it commits. If the commit then fails, the
changes to the row are rolled back and the Network is unlocked, but the old files are not brought
back: the row describes the old content while the directory holds the new file, which nothing has
validated or loaded. The summary then shows the old Network, `GET /v3/networks/{networkid}`
returns the new file, and reading an aspect fails. Sending the update again repairs it. This was
confirmed on a running server for a failed commit; a failure of the delete or of the move was read
from the code only ([#290](https://github.com/ndexbio/ndex-rest/issues/290)).

A failure after the commit is a different case, and the file is rightly kept then, because the
Network exists. The task that loads the Network is stored after the commit, in a transaction of its
own. If it cannot be stored the upload answers `500` and the Network stays locked, with nothing
queued to load it ([#287](https://github.com/ndexbio/ndex-rest/issues/287)). An update of an
existing Network stores its loading task the same way, and the same failure there leaves that
Network locked with its previous content removed
([#288](https://github.com/ndexbio/ndex-rest/issues/288)).

**Transferring a network.** `POST /v3/files/sharing/transfer` moves the Network to the new owner's
Home folder and leaves the old owner a Shortcut to it. The Shortcut is a new item. It is created in
the Folder the Network was in if the old owner can write to that Folder, and in the old owner's
Home folder otherwise. A Folder trashed while the transfer runs means the Home folder, not a failed
transfer.

The whole request is one transaction ([#236](https://github.com/ndexbio/ndex-rest/issues/236)). For
every Network in it, the new owner, the move to the new owner's Home folder, the old owner's `write`
permission, the old owner's Shortcut and the tasks that re-index the Network and the Shortcut are
written on one connection and committed once. A request that cannot be applied to every Network it
names changes nothing. It runs in these steps:

1. It locks the new owner's account and checks that it is live (`NetworkDAO.lockLiveUser`). An id
   that is not an account, or an account that has been deleted, ends the request with `404`.
2. It checks that the caller owns every Network. This is the early answer, before any Folder is
   locked.
3. It locks the Folder each Network is in, under the lock described below, and learns from that
   whether the old owner's Shortcut may go there. All the Folders are locked before the first write.
4. It writes each Network (`NetworkDAO.transferNetwork`). Ownership and "not in the trash" are
   conditions of the write itself, so a Network that changes hands or is trashed after step 2 ends
   the request with `401`, and what the request had written by then is rolled back.
5. It stores the index tasks (`NetworkDAO.storeTask`), commits, and only then hands the tasks to the
   queue.

**The new owner's account.** The account is locked in the transfer's own transaction, as its first
statement, and not looked up beforehand on another connection. Step 3 can wait for a Folder, and an
account looked up before that wait could be deleted during it: both requests then succeeded and the
Network was left owned by a deleted account. Deleting an account (`UserDAO.deleteUserById`) locks the
same row before it checks that the user owns no Network. Whichever request comes second waits for
the first. A delete that comes second finds the Network and is refused; a transfer that comes second
finds no live account. The transfer's lock is `FOR KEY SHARE` and the delete's is `FOR UPDATE`. The
weaker lock is used on purpose: it conflicts with the delete and with nothing else, so the storage
triggers on `network`, which update the owner's row in `ndex_user`, do not wait for a transfer to
that user.

**The index tasks.** The search index is outside the transaction, but the record of what is owed to
it is not. The tasks are stored with the transfer, so a transfer that is committed has its
re-indexing on record, and a transfer whose tasks cannot be stored is rolled back, with nothing of
it left behind. `204` is answered once the transaction is committed; the index is updated
afterwards, by the tasks. Before this the tasks were stored after the commit, each on a connection of its own. A
failure there answered `500` for a transfer that had been committed, left the Networks marked
incomplete with nothing queued to complete them, skipped the tasks after it, and made a retry answer
`401`, because the caller no longer owned the Networks.

Before 3.1.0 the route committed three times for each Network: the new owner, then the Network's
Folder, then the Shortcut on a second connection. A failure in between left a Network transferred
with no Shortcut for the old owner, and a request for several Networks stopped after some of them.

**A destination can change while a request is running.** A request checks the destination when it
starts. The Folder can be moved to the trash, or the caller's access withdrawn, before the request
writes the parent, and a trashed Folder's row is still there for the write to refer to. Two things
deal with that:

* Every request checks again in the transaction that writes the parent. It locks the destination's
  row (`FOR SHARE`, live rows only) and resolves the caller's permission once more. If either
  fails, the request answers `401`, its transaction is rolled back, and any files it stored or
  copied are removed. The lock and the check are in `FolderPlacementLock`
  (`org.ndexbio.common.models.dao.postgresql.FolderPlacementLock`), reached through
  `lockFolderIfWritable` on the Network, Shortcut and Folder DAOs. The lock keeps the Folder live
  until the request commits. The permission is the one read at that point and is not held; see
  "Not covered" below.
* Deleting a Folder locks every Folder the delete covers (`FOR UPDATE`; the whole live subtree when
  `force=true`) before it reads what they hold. With `force=true` the lock is repeated until it
  finds no new Folder, because a subfolder can be committed into the subtree while the first pass
  is waiting for its locks. "No new Folder" means none that an earlier pass had not locked. The
  number of Folders found is not enough to tell: one Folder can be moved out of the subtree while
  another is added, and the passes then find the same number but not the same Folders.

Whichever request comes second waits for the first and then acts on what it committed. A placement
that loses to a delete is refused. A delete that loses to a placement sees the new item: without
`force` it is refused because the Folder is not empty, and with `force` the item goes to the trash
with the Folder.

**Lock order.** A request that puts an item into a Folder locks the Folder first, before its first
write. A forced delete locks Folders first and the rows of what they hold afterwards, and through
the storage triggers on `network` that includes the row of each Network owner in `ndex_user`.
Inserting a Network locks its owner's row through the same triggers. A request that inserted first
and locked the Folder second would take those two locks in the opposite order to a delete, and
PostgreSQL would abort one of the two as a deadlock. Copying a Network and uploading one therefore
lock the destination before they insert the Network. One consequence is that the destination stays
locked while a copy regenerates the Network's files, so renaming or deleting that Folder waits for
the copy.

A transfer of ownership locks the Folders of all its Networks before its first write, for the same
reason. It takes them in the order PostgreSQL sorts `uuid` values in, which is the order a forced
delete locks the Folders it covers in, so the two take the same Folders in the same order. That is
not the order of `java.util.UUID.compareTo`, which compares each half of a UUID as a signed number.
The Networks themselves are written in `compareTo` order, as `POST /v3/batch/files/move` writes its
files, so two requests naming the same Networks write their rows in the same order.
Before the Folders it locks the new owner's row in `ndex_user`, `FOR KEY SHARE`. That lock conflicts
only with the `FOR UPDATE` a delete of that account takes, which is the first lock a delete of an
account takes, so neither request holds anything the other needs while it waits.

Not covered:

* Access withdrawn after the second check does not stop a request. The second check reads the
  caller's permission when the writing transaction starts. If `write` is removed or lowered after
  that, or a Folder above the destination is moved out from under the grant, the request still
  places its item. For most routes that is a matter of a few statements; a Network copy regenerates
  the Network's files in between, which can take much longer. This is deliberate. The result is the
  one the request would have left by finishing just before the change, and "Items stay where they
  are" above already allows it, so it is not a state that could not arise otherwise. A live item
  in a trashed Folder is such a state, which is why the Folder itself is locked. Holding the
  permission as well would mean locking the grant and every Folder above the destination for the
  length of the request, so that renaming any of them waits for a running copy, or making each
  change of permission wait for every request writing below the Folder.
* An upload through the MCP upload URL (`/mcp/upload`, issued by the `request_network_upload` tool)
  goes through the same code as `POST /v3/networks`, so the rule is applied and a refused upload
  stores nothing. The Folder is checked when the file is posted, not when the URL is issued, and
  that servlet reports every failure as `500`, so a refused Folder answers `500` there and not `401`.
* A transfer reads the Folder each Network is in before it locks that Folder. If the Network's owner
  moves it in between, the old owner's Shortcut is created in the Folder the Network was read in, when
  the old owner can write to it, and not in the Folder it was moved to. The Network still ends in
  the new owner's Home folder.
* A transfer's index tasks are committed with it, but running them is not part of the request. If
  the server stops after the commit and before the tasks are handed to the queue, or before they
  have run, their rows stay in the task table as `QUEUED`. At start-up the server puts queued tasks
  back on the queue, but it cannot rebuild a file index task from its row, which records only the
  file's id, and skips it. The Networks then stay marked incomplete until they are indexed again.
  This is so for every request that queues a file index task, not only a transfer.
* A failure after a transfer's commit, such as the database connection failing as it is returned,
  can still answer with an error for a transfer that was committed. Nothing lets a caller establish
  afterwards which it was. A request carries nothing that identifies it, so the server cannot say
  whether an earlier request was committed, and cannot tell a request that is sent again from a new
  transfer. The Network's owner, read afterwards, does not settle it either. If the transfer was
  committed and the new owner has transferred the Network back since, the caller owns it again, as
  they would after a rollback; sending the request again then transfers the Network a second time
  and leaves the caller a second Shortcut. Only an answer that comes from a check of the request
  (`400`, `401`, `404`) establishes that nothing was transferred. After a `500`, sending the request
  again is a new transfer, to be sent only if the caller still wants the Networks transferred.
* Moving a Folder locks its new parent and then the Folder itself. A forced delete that covers both
  locks them in UUID order, so the two can still deadlock; PostgreSQL aborts one of them and nothing
  is left half written.

### Access key propagation through folders

Access keys are a separate mechanism from per-user `read`/`write` permissions: an access key is an
anonymous, **binary READ grant** (there is no write-granting access key), issued via
`POST /v3/sharing/share`. Access keys follow the **same downward propagation as folder permissions**:

* A folder's access key grants anonymous `read` to **every Network and Folder nested beneath it**,
  through the entire subtree.
* Validity accrues over the whole ancestor chain (**OR semantics**): a key is valid for a Network or
  Folder if it matches the enabled key of that item's own record (for a Network, its own access key)
  or of **any** ancestor Folder, walking `parent` up to the root. There is no "nearest parent
  overrides" rule — because a key is only ever `read`, there is nothing to override.
* **Shortcut traversal (same-owner NETWORK carve-out):** in general an access key does **not**
  propagate through a Shortcut to the Shortcut's target — matching how permissions treat Shortcuts (a
  Shortcut inherits its *target's* permission, not its container's) and the Google Drive model, where
  folder sharing does not flow through a shortcut to a file elsewhere. **Exception (backwards
  compatibility, issue #133/#137):** for a **Network** target, a key **is** valid when a *same-owner*
  (Shortcut owner = target Network owner) live `NETWORK` Shortcut pointing at it resides in a Folder whose
  ancestry carries the matching enabled key. This restores access keys stranded by the v3 networkset
  migration, which converted keyed networksets into keyed Folders full of Shortcuts to member Networks
  that stayed in their owner's Home folder. The same-owner guard prevents a keyed Folder from granting
  anonymous read to a Network its owner does not own. `FOLDER`-target Shortcuts are still not traversed.
* Consistent with the above, `GET /v3/files/folders/{folderid}/list` and `/count`, when a request
  **presents a valid access key**, return the key-accessible children — folders, networks, and
  **same-owner `NETWORK` Shortcuts** whose target networks the key now unlocks (other Shortcut children
  are excluded). When a request provides a valid access key, this key-accessible result is returned
  regardless of the caller's identity; when no valid key is provided, the caller gets their
  identity-based view (owners and users with direct `read`/`write` see the full listing, including all
  Shortcuts).

This behavior is implemented once in `AccessKeyResolver`
(`org.ndexbio.common.models.dao.AccessKeyResolver`), shared by the network and folder DAOs.

### Migration rules

* **Network Sets**  
  * Every network set will be converted to a Folder object with read permission and a shortcut pointing to each Network added  
* **Remove the users search page from UI and service?**  
  * User has to opt-in to be searchable in his profile.  
* **Networks**  
  * All Networks stay in Home folder, permissions map from old values to new values  
  * Access keys also get migrated   
* **Groups**  
  * Permissions are delegated onto Networks for each owner.  
  * Group is turned into Folder for Owner of Group.   
  * Shortcuts to Networks are put in Group.  
* **Showcase**  
  * Is ignored, has no relevance

### These are new functions we are going to add:

## New functions for Folders and shortcuts

In the API, we will add a new **files** endpoint in NDEx to handle folders and shortcuts. In the future we can extend this endpoint to handle other file types if needed.

* Move Networks `POST /v3/batch/networks/move`

  Body: 

  ```
  {  
     “target\_folder”: <uuid>,  
      “networks”: [ <uuids>]

  }
  ```  

  The caller must own every network, and must own the target folder or have `write` on it; see
  [Putting an item into a folder](#putting-an-item-into-a-folder).

* Move files of any type `POST /v3/batch/files/move`

  Body:

  ```
  {
     "targetFolder": <uuid> or null,   // null, or left out: the Home folder
     "files": { <uuid>: <type>, ... }  // type is NETWORK, FOLDER or SHORTCUT
  }
  ```

  Response: 204 No Content

  Moves Networks, Folders and Shortcuts, in any mix, into one Folder or to the caller's Home
  folder. **This is the request that moves a Folder or a Shortcut back to the Home folder.**

  * The caller must own every file listed. A file that is not theirs, is in the trash, does not
    exist, or is not of the type given answers `401`, without saying which of these it is.
  * The destination follows [Putting an item into a folder](#putting-an-item-into-a-folder). The
    Home folder needs no check.
  * A Folder cannot be moved into itself or into a Folder inside it. That answers `400`.
  * All or nothing. Every file is written in one transaction. If one is refused, none is moved.
  * `files` must name at least one file, and every file must have a type; otherwise `400`.
  * A `targetFolder` that is an empty string, or holds only white space, answers `400`. It is not
    read as `null`. The JSON reader turns an empty string into a null UUID, and in this request
    `null` is a destination, so a client that sent `""` by mistake would move every file it listed
    to the Home folder, and a Folder moved there loses the access it inherited from the Folder it
    was in. `MoveFilesRequest` therefore takes the value as a string, reports an empty one to the
    route, and hands any other to the UUID reader a UUID field uses, so nothing changes for a value
    that is a UUID or for one that is not.
  * A moved Folder or Shortcut gets a new modification time and a moved Network does not. That is
    what the `PUT` routes and `POST /v3/batch/networks/move` do, so an item is left the same
    whichever route moved it.

  **Why it is a route of its own**
  ([#234](https://github.com/ndexbio/ndex-rest/issues/234)). Before 3.0.8 a `PUT` on a Folder or a
  Shortcut wrote `parent` on every request, so a request without one moved the item to the Home
  folder. That also made every rename a move
  ([#211](https://github.com/ndexbio/ndex-rest/issues/211)), and 3.0.8 changed `PUT` to leave the
  item where it is when `parent` is left out or `null`. From then on no request could ask for the
  Home folder, and the `PUT` still answered `204`. Three ways to bring it back were weighed:

  * Tell `"parent": null` apart from a `parent` that is left out. This would move the item again
    for every client that sends `"parent": null` with a rename, which is the defect 3.0.8 fixed.
  * Accept the literal `home` as `parent`. `parent` is a UUID in `FolderRequest` and
    `ShortcutRequest`, so this needs a change to ndex-object-model, or a body those classes
    cannot express.
  * A route where `targetFolder` names the destination, so that `null` can mean nothing but the
    Home folder, as it already does in `POST /v3/batch/networks/move`. This is the one chosen.

  **It overlaps with three other routes.** `PUT /v3/files/folders/<UUID>` and
  `PUT /v3/files/shortcuts/<UUID>` still move an item into a Folder, and
  `POST /v3/batch/networks/move` still moves Networks. They are unchanged because clients use
  them. What only this route does is the Home folder for Folders and Shortcuts, and several types
  in one request. A change to the rules for moving has to be made in all four.

  Not covered:

  * The number of files in one request is not limited, as in `POST /v3/batch/networks/move` and
    `POST /v3/batch/files/setvisibility`.
  * The request class, `MoveFilesRequest`, is in ndex-rest and not in ndex-object-model with the
    other request bodies, so that the route did not have to wait for a release of the model.
  * The MCP `manage_folder` tool cannot move a Folder to the Home folder
    ([#277](https://github.com/ndexbio/ndex-rest/issues/277)).
  * `POST /v3/batch/networks/move` still reads an empty `targetFolder` as the Home folder. Its
    body is `MoveNetworksRequest` in ndex-object-model, and the route is in use, so it was left as
    it is. The two routes differ here until that one is changed.
  * Two requests that move Folders at the same time can each pass the check that a Folder does
    not go into its own subtree, and leave the Folders in a cycle. The row of the destination is
    locked, and the Folders above it are not. `PUT /v3/files/folders/<UUID>` has the same gap.
    This route did not close it, and leaves more time between the check and the commit, because
    the rest of the request is written in between
    ([#275](https://github.com/ndexbio/ndex-rest/issues/275)).
  * A moved Folder or Shortcut is re-indexed with the visibility it had when it was moved. If
    another request changes the visibility and queues its own re-index first, the index keeps the
    old value, and a Folder made private stays in public search until it is indexed again. The
    task that writes the index does this for every route that queues it. This route leaves the
    most time, because it queues after the whole request has committed
    ([#276](https://github.com/ndexbio/ndex-rest/issues/276)).
  * The re-index of the moved files is recorded after the move has committed, one task for each
    file. If the server stops in between, or a task cannot be recorded, the files stay moved and
    no re-index is waiting for them
    ([#280](https://github.com/ndexbio/ndex-rest/issues/280)). A re-index that is recorded and
    still queued when the server restarts is not run either
    ([#279](https://github.com/ndexbio/ndex-rest/issues/279)). Every route that queues a re-index
    shares both.
    
* Set visibility on file `POST /v3/batch/files/setvisibility`

  Body:

  ```  
		{  visibility: <Public|Private|Unlisted>,  
			[ {uuid: x,  
			   type: <network|folder|shortcut>  
			}, {...}]  
		}
   ```
  
* Create a Folder `POST /v3/files/folders`
  
  Request Body fields: 


  | name | string Name of the folder. |
  | :---- | :---- |
  | parent | string The UUID of the parent folder that contains this folder. If the value is missing or null, the object will be created in user’s home directory. The caller must own the parent folder or have `write` on it; see [Putting an item into a folder](#putting-an-item-into-a-folder). |

  Response:

  Header attribute location should have the url of the folder. 

  Return code 201

  Body:

    ```
    { uuid: <uuid>,
       lastModified: long //creation time
    }
	```

* Create a shortcut  `POST /v3/files/shortcuts`

  //renamed from create_shortcut  
  Request Body fields: 

  | name | string Name of the folder or shortcut. |
  | :---- | :---- |
  | parent | string The ID of the parent folder that contains this object. If the value is missing or null, the object will be created in user’s home folder. The caller must own the parent folder or have `write` on it; see [Putting an item into a folder](#putting-an-item-into-a-folder). |
  | target | String UUID of the target. The target can be either a network, folder, or a shortcut.  |

  Response:

  Header attribute `location` should have the url of the folder. 

  Return code 201

  Response Body:

  ```
  { uuid: <uuid>,

    lastModified: long //creation time

  }
  ```


* Delete a folder `DELETE /v3/files/folders/<UUID>?permanent=<true|false>&force=<true|false>`
  
  Default value for permanent is false which means logical delete  
  Default value for force is false, which means the folder can only be deleted if it is empty. When force is true all networks, shortcuts and
  subfolders in the folder will be deleted.   
  Response: 204 No Content   

  With force=true the delete is refused with `403 Forbidden`, and nothing is deleted, while the
  folder tree holds a network owned by another user, or a network that is read-only or locked.
  Shortcuts and subfolders owned by other users do not block the delete. See [Trash bin](#trash-bin).
    
* Delete a shortcut `DELETE /v3/files/shortcuts/<UUID>?permanent=<true|false>`
  
  Default value for permanent is false which means logical delete  
  Response: 204 No Content   
    
* Restore objects  `POST /v3/files/trash/restore`

  Every id must be an object listed by `GET /v3/files/trash` for the caller. If any id is not, the
  response is `404 Not Found` and nothing is restored. See [Trash bin](#trash-bin).
  
  Body:

  ```
    {  
        “networks” : [ network_uuids ]  
        “folders”: [folder_uuids]  
        “shortcuts” : [shortcut_uuids] 

    }
  ```

* Permanently delete one object in the trash `DELETE /v3/files/trash/<UUID>`

  The object must be listed by `GET /v3/files/trash` for the caller; otherwise `404 Not Found`.  
  Response: 204 No Content

* Empty the trash `DELETE /v3/files/trash`

  Response: 204 No Content

* Move or rename a folder `PUT /v3/files/folders/<UUID>`
	  
  Body:

  ```
  {  
		“name”: <string> // new name  
		“parent”: <uuid>  //UUID of the parent directory
  }
  ```

  Each field is optional. A request that leaves one out does not change it. Moving follows
  [Putting an item into a folder](#putting-an-item-into-a-folder), and a request that sends the
  `parent` the folder is already in is a rename, not a move.

  This request cannot move a folder to the Home folder: a `parent` that is left out or `null` is
  not a move. Use `POST /v3/batch/files/move` with `targetFolder` `null`.

* Copy a network or folder `POST /v3/files/copy`

  Body:

  ```
  {  
     “from_uuid” : <uuid>  
     “type” : <network|folder>   
     “to_path” : <uuid>  // copy to users home directory if this attribute is missing  
  }
  ```

  The caller must own the destination folder or have `write` on it, and this is checked again
  when the copy is written; see [Putting an item into a folder](#putting-an-item-into-a-folder).

* Move or rename a shortcut `PUT /v3/files/shortcuts/<UUID>`  

  Body:

  ```
  {  
	 “name”: <string> // new name  
	 “parent”: <uuid>  // UUID of the folder to move the shortcut into
  }
  ```

  Each field is optional. A request that leaves one out does not change it. Moving follows
  [Putting an item into a folder](#putting-an-item-into-a-folder).

  This request cannot move a shortcut to the Home folder: a `parent` that is left out or `null`
  is not a move. Use `POST /v3/batch/files/move` with `targetFolder` `null`.

* Get a folder object `GET /v3/files/folders/<uuid>`
    
  Body:

  ```   
  {   
     “name”: <string>
     “uuid”: <uuid>
     “parent” : <uuid>
     “creationTime” : <long>
     “lastModificationTime” : <long>  
     “is_deleted” : <boolean>  
  }
  ```

*  Get a shortcut object `GET /v3/files/shortcuts/<uuid>`
  
   Body:

   ```   
   {   
       “name”: <string>
       “uuid”: <uuid>  
       “parent” : <uuid>  
       “target” : <uuid>  
       “creationTime” : <long>   
       “lastModificationTime” : <long>  
       “Is_deleted” : <boolean>  
   }
   ```

* List objects in a folder `GET /v3/files/folders/<uuid>/list?format=<update|compact>`

  Accepts the literal `home` in place of a uuid for the caller's top level, and `start`/`size`
  for paging. Despite the names, `compact` is the **fuller** view — it adds description,
  visibility, folder creationTime and network edgecount — while `update` (the default) omits them.

  `type` is `folder`, `network` or `shortcut`; omit it for everything. A shortcut is a pointer at a
  folder or a network, so it counts as a way of seeing whatever it points at: `folder` returns folders
  plus shortcuts pointing at folders, `network` returns networks plus shortcuts pointing at networks,
  and `shortcut` returns shortcuts only.

  Response:

  ```  
  [  
    {  
		“uuid” : <uuid>  
        “type” : <folder|network|shortcut>  
        “name” : <string>   
    }  
		…
  ]
  ```	

* Get the object count in a folder `GET /v3/files/folders/<uuid>/count`

  Response:

  ```
  {  
      “network : <integer>  
      “folders” : <integer>  
      “shortcuts” : <integer>	  
  }
  ```

* Adds/Update/Deletes permission  `POST /v3/sharing/members`
   
  Body:  
  ```     
  {  
     “files” : <uuid>, <network|folder>  
     “member”: {   
                  <user_uuid>: <WRITE|READ> or null  
                  …        
               }  
  }
  ```

  Member attribute contains the members whose access are changed.

* Share an object `POST /v3/sharing/share  `

  Creates an access key that can be used to generate a shareable URL, which grants READ permission to anonymous users.
  For Shortcuts only works for Shortcuts pointing to things the owner owns.   
  
  Body:
  ```
       {  
         “uuid” : <uuid>  
         “type” :  <network|folder>	  
        }
  ```
  
  Response: accessKey

           

* unshare an object `POST /v3/sharing/unshare`
  
  Body:
  ``` 
       {  
         “uuid” : <uuid>  
         “type” :  <network|folder>	  
        }
  ```
   
  Response: return code 204

* transfer Networks to another user `POST /v3/files/sharing/transfer`
  
  Body:
  ```
       {  
         “networks” : [<uuid>, …],
         “newOwner”: <user_uuid>
        }
  ``` 
          
  Response: return code 204  

  The old owner is left a shortcut to each transferred network. Where that shortcut is created is
  described in [Putting an item into a folder](#putting-an-item-into-a-folder).

  The request is applied as a whole or not at all
  ([#236](https://github.com/ndexbio/ndex-rest/issues/236)). If any Network in it is not the caller's,
  is in the trash or does not exist, the request answers `401` and no Network is transferred. A
  Network named more than once is transferred once.

  `204` is answered once the request's transaction is committed, and every Network in the request
  has then been transferred. `400`, `401` and `404` come from checks made before the commit, and
  nothing has been transferred. A failure while the transfer is being written is rolled back as
  well, and answers `500`. That is as far as the guarantee goes: an error can still be raised after
  the commit, also as `500`, and the transfer then stands. A `500` does not say which of the two it
  was, and neither does the Network's owner read afterwards, because the new owner may have
  transferred the Network back. Sending the request again after a `500` is a new transfer. See
  "Transferring a network" and "Not covered" under
  [Putting an item into a folder](#putting-an-item-into-a-folder).

  `newOwner` must be the id of a live account. An id that is not an account, or an account that has
  been deleted, answers `404`. The account cannot be deleted while a transfer to it is running: a
  request to delete it waits for the transfer, and is then refused because the user owns a Network.

  The tasks that re-index the Networks and the Shortcuts are stored in the same transaction, so a
  task that cannot be stored is a failure before the commit like any other. The search index is
  updated after `204`, by those tasks.

  Only the owner of a Network can transfer it, and only to another user. A request whose `newOwner`
  is the caller answers `400` and changes nothing
  ([#281](https://github.com/ndexbio/ndex-rest/issues/281)).

  * Because only the owner can transfer a Network, naming the caller always asks for a transfer to
    the Network's current owner, which has nothing to do. `newOwner` is one value for the whole
    request, so it is checked once, before any Network is read, and a request that lists at least
    one Network answers `400` whichever Networks they are. A request that lists none is refused
    first, and still answers `500`.
  * The request is refused, not answered `204` as one with nothing to do. Naming yourself is a
    mistake the client should be told about. A silent `204` would also have to check that the caller
    owns each Network first, or it would report success for Networks the caller does not own. And it
    would not make the request safe to repeat: repeating a transfer that worked answers `401`,
    because the caller is no longer the owner.
  * Before 3.1.0 such a request answered `204`, moved the Network to the caller's Home folder and
    left the caller a Shortcut to it in the Folder it had been in.
    
* Get my object count `GET /v3/files/count`
    
  Response:

  ```  
  {  
      “network”:  <long>  //my network count  
      “folder”:    <long>   
      “shortcut” : <long>  
  }
  ```

* List all shared objects  `GET /v3/files/sharing/list`

  Where shared objects are folders and networks that the current user has READ or WRITE permission on, they should not be owned by current user

  The route takes `start` (zero-based row offset, default `0`) and `size` (page size). They work as
  they do on [the folder listing](#listing-a-folders-contents):

  * **The default is unbounded.** Omitting `size` returns every shared item, so a call written before
    paging existed gets the same items it always did. Pass `-1`, or any non-positive value, to ask for
    all items explicitly.
  * Items are ordered by last modification time descending, nulls last, tie-broken by UUID and then
    type. Folders and networks are interleaved in that one order. Through 3.0.9 every folder came
    first and every network after, each group in no defined order.
  * A `start` past the last item is an empty array with `200`. A negative `start` is `400`, and so
    is a `start` or `size` that is not a whole number.
  * The response is a bare array and carries no total.

  Design decisions:

  * **There is no `limit` parameter.** Earlier versions of this document gave the route as
    `POST /v3/sharing/list?limit=100`. The server declared `limit` (default 100) and never applied
    it, so a request that sent it received every item. It is still ignored rather than honoured: a
    client that already sends it would have its response cut to `limit` items, with no offset to
    reach the rest. A caller that wants a page asks for one with `start` and `size`.
  * **The same order as the folder listing.** These two listings can be read the same way. The
    alternative, keeping folders ahead of networks, would have preserved the old grouping at the
    cost of a second ordering rule. The order is not a property of every v3 listing: the trash
    (`GET /v3/files/trash`) and another user's home (`GET /v3/users/{userid}/home`) still append
    their results type by type ([#264](https://github.com/ndexbio/ndex-rest/issues/264),
    [#265](https://github.com/ndexbio/ndex-rest/issues/265)).
  * **Both types are read by one ordered statement.** Listing folders and networks separately and
    appending the results leaves no overall order, so there is nothing to cut a page from. One
    statement also means a page is cut from a single consistent view of what is shared.
    
  Response:

  ```  
  [  
  	{	  
  	   “uuid”: <uuid>  
       “type”: <network|folder>  
  	   “owner”: string  
  	   “owneruuid”: <uuid>  
       “object” : <FileItemSummary>  	  
     }

  ]
  ```  
    
*Removed in 3.0.7 (issue #163): `GET /v3/files/folders` and `GET /v3/files/shortcuts`.* Both listed
everything the caller owned at any depth with a `limit` but no pagination. Use the folder listing
above instead, starting at the `home` literal and recursing per folder for depth:

* Your folders: `GET /v3/files/folders/home/list?type=folder`, keeping items whose `type` is `folder`
  — folder-targeted shortcuts are returned alongside them.
* Your shortcuts: `GET /v3/files/folders/home/list?type=shortcut`.

## New and updated API functions for network 

**V3**  

**POST** `/v3/networks`  
Add query parameter named `folderId` which denotes parent folder for network. The caller must own
that folder or have `write` on it, and the network and its folder are written in one transaction;
see [Putting an item into a folder](#putting-an-item-into-a-folder).

**GET** `/v3/networks/{networkid}/summary`  
Returned json should include `folderid in result and showintrash`

**GET** `/v3/users/{userid}/home`  
For anonymous use this gets all folders, networks, shortcuts that are public for the given user in their home folder. If the user is signed, then this should include all the folders, networks, shortcuts shared with the signed in user. If a user is signed in and the userid matches the user, then show everything for that user as done with the endpoint ???

**POST** `/v3/search/files`  
Returns folders, networks, and shortcuts that match the query

**V2**  

**POST** `/v2/search/network`  
Returned json should include folderid in result and showintrash

**POST** `/v2/search/network/genes`  
Returned json should include folderid in result and showintrash

**POST** `/v2/batch/network/summary`  
Returned json should include folderid in result and showintrash

**GET** `/v2/user/{userid}/networksummary`  
Returned json should include folderid in result and showintrash

**GET** `/v2/user/{userid}/showcase`  
Returned json should include folderid in result and showintrash  
Should only return networks that are in home folder and public. Also deprecate this call

**PUT** `/v2/network/{networkid}/systemproperty`  
Showcase should be a noop and note it in the documentation

**POST** `/v2/search/group`  
Returns folder  
`/v2/request`   
Mark endpoints as deprecated in code and in swagger documentation

**GET** `/v2/user/{userid}/showcase`  
List as deprecated in code and in swagger, but return same thing as **GET** `/v3/folders/{userid}/home`

**GET** `/v2/user/{userid}/networksummary`  
List as deprecated in code and in swagger. Returns **networks only**: the networks the user owns (in
whichever folder) plus the networks shared directly with the user, with `offset`/`limit` applied to the
whole list. It does not read the shortcut or folder tables, so it never returns a folder or a shortcut
and does not follow a shortcut to its target. **GET** `/v2/user/{userid}/networkcount` counts the same
list.

> Decision (3.1.0, [#155](https://github.com/ndexbio/ndex-rest/issues/155)): this replaces the earlier
> intent to return the same thing as **GET** `/v3/users/{userid}/home`. v2 has no concept of folders or
> shortcuts, so v2 callers see neither. The 3.0.x implementation appended the targets of the user's
> root-level shortcuts after the paged query; those rows fell outside `offset`/`limit` and outside
> `networkCount`, which made paging unreliable.

**POST** `/v2/search/network`
**POST** `/v2/search/network/genes`  
Returned json should include folderid in result and showintrash

Networksets endpoints should be deprecated in code and in swagger — but kept working, folder-backed. See
[Networkset](#networkset) under Migration path for the implemented behavior.

**POST** `/v2/batch/group`  
Return information about folders posted

|  |  |
| :---- | :---- |
|  |  |

# Migration path

## Group

Each group should be turned into a folder and the owner of the folder is the owner of the group with any networks added as shortcuts into that folder. Permissions on networks must be propagated over to the new folder and the networks if not already containing the permission.

## Networkset

Each networkset is converted into a folder owned by the networkset owner and networks are placed as shortcuts in that folder. The networkset id should be used as the folder id.   
The networkset endpoints should be deprecated in swagger, but if used the networksetid is equivalent to the folderid and will still continue to work.

**Status: implemented.** All `/v2/networkset` endpoints (plus `GET /v2/user/{userid}/networksets` and the
`networkSetCount` field of `GET /v2/user/{userid}/networkcount`) operate on folders and shortcuts and map
the result back onto the legacy `NetworkSet` representation; the `network_set` tables are never read or
written. Three legacy fields have no folder equivalent and are not round-tripped — `showcased`, `doi`
and `properties` — so `PUT /{networksetid}/systemproperty` accepts `showcase` as a documented no-op,
matching the ruling for `PUT /v2/network/{networkid}/systemproperty` above. See the
[V3 Migration Guide](../V3-Migration-Guide.md) §3 for the full per-endpoint mapping and the two places
where behavior is deliberately narrower (access keys reach only same-owner member networks; adding
members validates read access on every posted id). Adding members is creating Shortcuts in the set's
Folder, so it needs ownership of that Folder or `write` on it; see
[Putting an item into a folder](#putting-an-item-into-a-folder).

# Other Changes

V3 endpoints that returns cx2 data should have content type json+cx2

Hide v2/network provenance, samples from swagger and in case add deprecated to swagger docs

### Trash bin

Logically deleted folders, networks and shortcuts go to the trash bin. Their owner can restore
them or delete them permanently. Logically deleted objects still count towards the user's storage
limit. Passing `permanent=true` on a delete endpoint bypasses the bin and deletes immediately.

Trash bin is located in this resource category: `files/trash`

#### Roots and members

Two flags on each folder, network and shortcut row describe its place in the trash:

| `is_deleted` | `show_in_trash` | Meaning |
| :---- | :---- | :---- |
| false | false | Live. |
| true | true | A **trash root**: the object its owner deleted. This is what the bin lists. |
| true | false | A **member**: sent to the trash by the forced delete of a folder above it. |

A root and its members form one group, and the group is the unit of every trash operation: it is
listed as one entry, restored as one entry and permanently deleted as one entry. Which root a
member belongs to is not stored. It is found by walking `parent` links down from the root through
member folders. The walk stops at any folder that is itself a root.

That last rule is what preserves the user's intent. If a user trashes network `N` inside folder `F`
on Monday and trashes `F` on Tuesday, both are in the bin and `N` is still parented in `F`. `N` is
a root, not a member of `F`, so restoring `F` leaves `N` in the bin, where it can be restored
separately.

**Why the root is not stored.** A column naming each member's root (`trash_root_id`) was
considered and not adopted. `parent` links alone cannot say which of two nested deletions an object
belongs to, which is the Monday and Tuesday case above. Two rules settle it without a column: a
forced delete claims only what is still live, and the walk stops at a root. With those the group
can always be derived from the flags and the `parent` links, so a stored root id would be a second
copy of the same fact. It would need a backfill for everything already in the trash, and it could
disagree with the `parent` links it was copied from.

A CHECK constraint on each table enforces that only a deleted row can be a trash root.

#### Trash time

A trash root records when it was trashed in **`trashed_at`**. The column is set when the object
becomes a root and cleared when it is restored. Nothing else writes it, and members never have
one: a member is listed, restored, deleted and expired through its root. A CHECK constraint on
each table enforces that a row has a `trashed_at` exactly when it is a trash root.

`trashed_at` is what the bin shows as an entry's deletion date, reported as `trashedAt`, and what
[retention](#retention) counts from.

**Trashing and restoring do not change `modification_time`**, on the root or on any member.
Neither changes an object's content, so an object that has been through the trash still reports
when it was last modified.

**Why a separate column.** Through 3.0.9 the trash kept its time in `modification_time`: trashing
stamped it on the root and on every member, and restoring stamped it again. That lost the real
last-modified time of everything that passed through the trash. Restoring a folder marked the
folder and all its contents as modified at that moment, which also moved them to the top of every
listing sorted by modification time. One column cannot hold both "when the content last changed"
and "when this went to the trash", so the trash time has its own.

Trash roots that were already in the bin at the 3.1.0 upgrade get `trashed_at` from their
`modification_time`, which is where their trash time was written. Their earlier last-modified
time was already overwritten and cannot be recovered.

#### Deleting

| Operation | Effect |
| :---- | :---- |
| `DELETE /v3/networks/{id}` | The network becomes a root. |
| `DELETE /v3/files/shortcuts/{id}` | The shortcut becomes a root. |
| `DELETE /v3/files/folders/{id}` | The folder must have no live children. It becomes a root. |
| `DELETE /v3/files/folders/{id}?force=true` | The folder becomes a root. Every live folder, network and shortcut beneath it, at any depth, becomes a member. |

Each of these sets `trashed_at` on the root. Members get no timestamp, and no row's
`modification_time` is written.

A forced delete claims only what is still live. An object inside the folder that is already in the
trash was deleted on its own: it is left exactly as it is and keeps its own entry in the bin.

**Other people's networks.** Only a network's owner can delete it, and a forced folder delete is
no exception. A user with `write` on a folder can put their own networks in it; while the folder
tree holds a live network owned by someone other than the folder's owner, `force=true` is refused
with `403 Forbidden` and nothing is deleted. This applies to `permanent=true` as well. The owners
have to move or delete those networks first.

Shortcuts and subfolders owned by other users do not block the delete. A shortcut is a pointer
and a subfolder holds nothing of its own, so removing them destroys nobody's network. They become
members of the group and are restored or permanently deleted with the folder. They are not listed
in their own owner's bin.

**Read-only and locked networks.** These cannot be deleted directly, and a network with a DOI is
read-only for good. While the folder tree holds a live one, `force=true` is refused with
`403 Forbidden` and nothing is deleted, with `permanent=true` as well. The message names the
networks that block the delete.

**The v2 delete is not the trash.** `DELETE /v2/network/{id}` soft-deletes the row, removes the
network's files, and cannot be undone. The row is left with the same flags as a member, so the
delete also clears its `parent`. Detached from every folder, it can never be reached by the walk
down from a trashed folder, and so is never restored or permanently deleted with one.

#### Listing

**GET** `/v3/files/trash` returns the caller's trash roots. Members are not listed.

Each entry carries two times:

| Field | Meaning |
| :---- | :---- |
| `modificationTime` | When the object's content was last modified, as in every other listing. |
| `trashedAt` | When the object was moved to the trash (`trashed_at`). The date a bin shows, and what the retention period counts from. |

`trashedAt` is a field of `FileItemSummary` (`ndex-object-model` 3.0.7). It is set only in this
listing and is absent from every other response.

Through 3.0.9 this listing reported the trash time in `modificationTime`, because trashing
overwrote the modification time and there was no other field. A client that showed that value as
the deletion date has to read `trashedAt` instead.

#### Restore

**POST** `/v3/files/trash/restore` takes the ids of trash roots owned by the caller.

1. Every id is checked before anything is changed. If any id is not a trash root owned by the
   caller, the response is `404 Not Found` and nothing is restored. The same answer covers an id
   that does not exist, a live object, an object in another user's trash, and a member of a group.
   One answer for all four means the response does not tell a caller whether an id they do not own
   exists. To get a member back, restore its root.
2. Each root and all its members become live again, where they are. The root's `trashed_at` is
   cleared. No `modification_time` is written.
3. Each root is then placed. It stays in its original folder when that folder exists, is live, and
   the caller has effective `write` on it. Otherwise it moves to the caller's home. Placement is
   decided after step 2 for the whole request, so the result does not depend on the order of the
   ids: a root whose original folder is another root in the same request goes back inside it.
4. Every restored object, members included, is re-indexed for search, each as its own owner.

Restore does nothing to permissions. Grants live on `folder_permission` and
`user_network_membership` rows, which stay in place while an object is in the trash, and inherited
permissions are resolved from the folder chain on every request. Sharing therefore comes back with
the folder. An object relocated to home loses what it inherited from its original folder.

#### Permanent delete

**DELETE** `/v3/files/trash/{id}` deletes one trash root owned by the caller, with its members.
Any other id is `404 Not Found`. **DELETE** `/v3/files/trash` deletes every trash root owned by
the caller. Both run the same routine for each root:

1. **Move out what is not a member.** Anything parented in the group that does not belong to it is
   moved to its owner's home first. This is chiefly an object that was trashed on its own before
   the folder was: it is a root in its own right and stays in the bin.
2. **Hand back other people's networks.** A member network owned by someone other than the root's
   owner returns to its owner's home as a live network, with its `modification_time` unchanged.
   The forced delete now refuses such folders, so only folders trashed before that rule existed
   can contain any.
3. **Delete the members and the root**, together with the rows that reference them:
   `user_network_membership` and `cyweb_workspace_network` for networks, `folder_permission` for
   folders.
4. Commit, then clear the search documents of everything deleted and remove the data directory of
   each deleted network.

The database is committed before files are removed. A failure in between leaves files that
nothing refers to, rather than a row whose data is gone.

Emptying the trash deletes trash roots and their members only. Rows that are soft-deleted without
being in the bin, such as networks deleted through the v2 API, are left alone.

`DELETE /v3/files/folders/{id}?permanent=true` follows the same rules for a folder that is not in
the trash: the live tree is deleted with its network files, and anything in it that is already in
the trash is moved to its owner's home, where it stays trashed.

#### Search index

* A logical delete removes the search document of every object it sends to the trash, and drops
  the per-network query index of each network.
* A restore rebuilds the document of every object it brings back, and the per-network query index
  of each large network.
* A permanent delete removes the documents of everything it deletes.

#### Retention

An object stays in the trash for `TrashRetentionDays` days (`ndex.properties`; 30 when absent).
After that it can be permanently deleted without its owner asking. `0` or a negative number
switches retention off. A value that is not a whole number is an error, and every sweep fails
until it is corrected: the server does not guess how long users were promised.

The server does not delete expired trash by itself. There is no timer inside it: deleting users'
data is not something that should happen merely because the server is running, at a moment nobody
chose, with no way to look first or to skip a night. A scheduled job outside the server asks for
each sweep, normally cron running `purge-expired-trash.sh` once a night. The job only makes the
call. The server does the work, because it alone knows what belongs to each trashed folder and can
clear the database, the search index and the network files in the right order.

Setting it up on a server (the window, the cron line, a dry run before the first sweep) is described
in the repository `README.md`, "Admin: Trash Retention", and in `docker/RUNBOOK.md`, "Trash retention".

**POST** `/v3/admin/trash/purge-expired`

| Parameter | Meaning |
| :---- | :---- |
| `dryRun` | Defaults to `true`. Nothing is deleted unless this is exactly `false`. Any other value is `400`, so a misspelling cannot start a real run. |
| `olderThanDays` | Overrides the window for this call. It may be longer than `TrashRetentionDays`, never shorter (`400`). |
| `limit` | The most trash roots to delete in this call (default 500). |

**Who may call it.** The call needs the admin key in the `NDEx-Admin-Key` header. The key is
`NdexSystemUserPassword` from `ndex.properties`, base64 encoded: the key `PUT /v3/admin/user`
already takes. Without it the answer is `401`. No user sign-in is involved; the "system user" in
`ndex.properties` is configuration, not an account. The call must also be made directly to the
server from a host in `ALLOWED_ADMIN_HOSTS`, otherwise `403`. A request that carries
`X-Forwarded-For` was passed on by the web proxy and is refused whatever address it arrives from:
behind a proxy on the same machine, every request from the internet arrives from the loopback
address.

**What a sweep does.**

1. It takes a database advisory lock. A second sweep started meanwhile gets `409 Conflict`.
2. It selects the trash roots, of every owner, whose `trashed_at` is older than the window,
   oldest first, up to `limit`. Members are not selected: a member goes when its root goes.
3. For each root, in a transaction of its own: lock the root row and check again that it is still
   a trash root older than the window, then delete it with the routine described under
   [Permanent delete](#permanent-delete). A root its owner restored or deleted in the meantime no
   longer passes the check and is skipped. A restore that arrives while the root is locked fails
   with `404` instead of bringing back an empty folder.
4. A root that fails is logged and skipped; the sweep carries on with the rest.

The response reports what was deleted, skipped and failed, and how many expired roots remain. It is
`200` when no root failed and `500` when at least one did, so the job that made the call notices.

| Response field | Meaning |
| :---- | :---- |
| `enabled` | `false` when `TrashRetentionDays` switches retention off. The response then carries only this, `dryRun` and a `message`. |
| `dryRun` | Whether this call was a dry run. |
| `retentionDays`, `trashedBefore` | The window this call used, and the time it works out to. Roots trashed before that time are expired. |
| `expiredRoots` | Every expired root there was when the sweep started, whatever the `limit`. |
| `wouldPurgeRoots` | Dry run only: how many of them a real run with this `limit` would delete. |
| `purgedRoots` | Roots deleted by this call. |
| `purgedFolders`, `purgedNetworks`, `purgedShortcuts` | What those roots held, in total. |
| `releasedNetworks` | Member networks handed back to another owner instead of being deleted. |
| `skippedRoots` | Roots their owner restored or deleted while the sweep was running. |
| `failedRoots` | Roots that could not be deleted. The next sweep tries them again. |
| `remainingExpiredRoots` | Expired roots still in the trash when the call ended. |

A root's age is the time since its `trashed_at`. That column is written only when the object is
trashed and when it is restored, so nothing that happens to an object while it is in the bin can
make it expire early or late. An object that is restored and trashed again starts a new window.

#### Known limitation

A network deleted through the v2 API before the 3.1.0 upgrade, whose folder was already in the
trash at upgrade time, cannot be told apart from a member of that folder. Restoring the folder
brings it back as a network with no content. Only folders in the trash at upgrade time are
affected.

#### API functions

List the caller's trash roots:

**GET** `/v3/files/trash`

Restore trash roots, each with its members:

**POST** `/v3/files/trash/restore`

Permanently delete one trash root with its members:

**DELETE** `/v3/files/trash/<UUID>`

Permanently delete every trash root the caller owns:

**DELETE** `/v3/files/trash`

Permanently delete every expired trash root of every user (admin key, scheduled job):

**POST** `/v3/admin/trash/purge-expired`

Delete a network in v3:

**DELETE** `/v3/networks/<UUID>?permanent=<false|true>`

Parameter `permanent` defaults to false, which means a logical delete.

     
Notes:  
	Google allows dangling shortcuts. This is the UI:  
![][image1]  
We will support it.  
            If a folder is not readable, but the network is visible, can users see the network?  
	In Google Drive, users can share a file under a private folder and make it editable to anyone who has the link. Similarly, a network can be editable to other users in a private folder.  
           

## Database updates for 3.0

A few new tables for folders and shortcuts. Folder objects and shortcut objects will be stored in corresponding tables:

Changes are available on dev1 server now.

```
CREATE TABLE core.folder  
(  
    "UUID" uuid NOT NULL,  
    creation_time timestamp without time zone NOT NULL,  
    modification_time timestamp without time zone NOT NULL,  
    is_deleted boolean NOT NULL,  
    name character varying(300) NOT NULL,  
    visibility character varying(100) NOT NULL,  
    owneruuid uuid NOT NULL,  
    access_key character varying(500),  
    access_key_is_on boolean NOT NULL,  
    updated_by uuid,  
    solr_indexed boolean,  
    show_in_trash boolean DEFAULT False,  
    parent uuid,  
    description character varying,  
    PRIMARY KEY ("UUID"),  
    FOREIGN KEY (owneruuid)  
        REFERENCES core.ndex_user ("UUID") MATCH SIMPLE  
        ON UPDATE NO ACTION  
        ON DELETE NO ACTION  
        NOT VALID,  
    FOREIGN KEY (updated_by)  
        REFERENCES core.ndex_user ("UUID") MATCH SIMPLE  
        ON UPDATE NO ACTION  
        ON DELETE NO ACTION  
        NOT VALID  
);

ALTER TABLE IF EXISTS core.network  
    ADD COLUMN IF NOT EXISTS parent uuid;

ALTER TABLE IF EXISTS core.network  
    ADD COLUMN show_in_trash boolean DEFAULT False;

COMMENT ON COLUMN core.network.show_in_trash  
    IS 'Indicates whether the object should appear in the trash bin.';

ALTER TABLE IF EXISTS core.network  
    ADD FOREIGN KEY (parent)  
    REFERENCES core.folder ("UUID") MATCH SIMPLE  
    ON UPDATE NO ACTION  
    ON DELETE NO ACTION  
    NOT VALID;

CREATE TABLE IF NOT EXISTS core.shortcut  
(  
    "UUID" uuid NOT NULL,  
    creation_time timestamp without time zone NOT NULL,  
    modification_time timestamp without time zone NOT NULL,  
    is_deleted boolean NOT NULL,  
    name character varying(300) COLLATE pg_catalog."default" NOT NULL,  
    target_type character varying(100) COLLATE pg_catalog."default",  
    target uuid,  
    visibility character varying(100) COLLATE pg_catalog."default",  
    owneruuid uuid,  
    updated\_by uuid,  
    solr_indexed boolean,  
    show_in_trash boolean DEFAULT false,  
    parent uuid,  
    CONSTRAINT shortcut_pkey PRIMARY KEY ("UUID"),  
    CONSTRAINT shortcut_owneruuid_fkey FOREIGN KEY (owneruuid)  
        REFERENCES core.ndex_user ("UUID") MATCH SIMPLE  
        ON UPDATE NO ACTION  
        ON DELETE NO ACTION,  
    CONSTRAINT shortcut_parent_fkey FOREIGN KEY (parent)  
        REFERENCES core.folder ("UUID") MATCH SIMPLE  
        ON UPDATE NO ACTION  
        ON DELETE NO ACTION  
)

CREATE TABLE core.folder_permission  
(  
    folder_id uuid NOT NULL,  
    user_id uuid NOT NULL,  
    permission character varying(100),  
    PRIMARY KEY (folder_id, user_id),  
    FOREIGN KEY (folder_id)  
        REFERENCES core.folder ("UUID") MATCH SIMPLE  
        ON UPDATE NO ACTION  
        ON DELETE NO ACTION  
        NOT VALID,  
    FOREIGN KEY (user_id)  
        REFERENCES core.ndex_user ("UUID") MATCH SIMPLE  
        ON UPDATE NO ACTION  
        ON DELETE NO ACTION  
        NOT VALID  
);

ALTER TABLE IF EXISTS core.folder_permission  
    OWNER to ndexserver;

CREATE INDEX idx_network_owneruuid_trash_true  
ON core.network (owneruuid)  
WHERE show_in_trash = true;
```

> `idx_network_owneruuid_trash_true` was never created by a migration script. It is superseded by
> `network_trash_root_idx` below.

## Database updates for the trash bin (3.1.0)

Applied by `schema_update_3.0.5_to_3.1.0.sql`. The trash bin keeps the `is_deleted` and
`show_in_trash` flags described in [Trash bin](#trash-bin). One column is added to each of
`core.folder`, `core.network` and `core.shortcut`: `trashed_at`, described under
[Trash time](#trash-time). No existing column is changed or dropped. The script is idempotent.

A server older than 3.1.0 cannot move anything to the trash once this script has run: it sets
`show_in_trash` without `trashed_at`, which the constraint in step 5 rejects. Apply the script and
the new server together.

```sql
-- 1. Find trashed children by parent. Restoring or purging a trashed folder walks them, and the
--    existing *_parent_idx indexes are partial on is_deleted = false, so they cover live rows only.
CREATE INDEX IF NOT EXISTS folder_trashed_parent_idx   ON core.folder   (parent) WHERE is_deleted = true;
CREATE INDEX IF NOT EXISTS network_trashed_parent_idx  ON core.network  (parent) WHERE is_deleted = true;
CREATE INDEX IF NOT EXISTS shortcut_trashed_parent_idx ON core.shortcut (parent) WHERE is_deleted = true;

-- 2. Find trash roots: the bin listing of one owner.
CREATE INDEX IF NOT EXISTS folder_trash_root_idx   ON core.folder   (owneruuid) WHERE show_in_trash = true;
CREATE INDEX IF NOT EXISTS network_trash_root_idx  ON core.network  (owneruuid) WHERE show_in_trash = true;
CREATE INDEX IF NOT EXISTS shortcut_trash_root_idx ON core.shortcut (owneruuid) WHERE show_in_trash = true;

-- 3. Detach networks deleted through the v2 API. A genuine member always sits in a trashed folder,
--    so a deleted non-root network whose parent folder is live, or gone, must be a v2 deletion.
UPDATE core.network n
   SET parent = NULL
 WHERE n.is_deleted = true
   AND n.show_in_trash = false
   AND n.parent IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM core.folder f
                    WHERE f."UUID" = n.parent AND f.is_deleted = true);

-- 4. Only a deleted row can be a trash root. The flag is cleared on any live row first, so the
--    constraint cannot fail and stop the upgrade.
UPDATE core.folder   SET show_in_trash = false WHERE show_in_trash = true AND is_deleted = false;
UPDATE core.network  SET show_in_trash = false WHERE show_in_trash = true AND is_deleted = false;
UPDATE core.shortcut SET show_in_trash = false WHERE show_in_trash = true AND is_deleted = false;

ALTER TABLE core.folder   DROP CONSTRAINT IF EXISTS folder_trash_root_is_deleted;
ALTER TABLE core.folder   ADD  CONSTRAINT folder_trash_root_is_deleted   CHECK (NOT show_in_trash OR is_deleted);
ALTER TABLE core.network  DROP CONSTRAINT IF EXISTS network_trash_root_is_deleted;
ALTER TABLE core.network  ADD  CONSTRAINT network_trash_root_is_deleted  CHECK (NOT show_in_trash OR is_deleted);
ALTER TABLE core.shortcut DROP CONSTRAINT IF EXISTS shortcut_trash_root_is_deleted;
ALTER TABLE core.shortcut ADD  CONSTRAINT shortcut_trash_root_is_deleted CHECK (NOT show_in_trash OR is_deleted);

-- 5. When a root went to the trash. Roots already in the bin take the time from modification_time,
--    where earlier releases wrote it; one with no modification_time gets the current time, which
--    keeps it for a full retention window.
ALTER TABLE core.folder   ADD COLUMN IF NOT EXISTS trashed_at timestamp without time zone;
ALTER TABLE core.network  ADD COLUMN IF NOT EXISTS trashed_at timestamp without time zone;
ALTER TABLE core.shortcut ADD COLUMN IF NOT EXISTS trashed_at timestamp without time zone;

UPDATE core.folder   SET trashed_at = COALESCE(modification_time, localtimestamp) WHERE show_in_trash = true AND trashed_at IS NULL;
UPDATE core.network  SET trashed_at = COALESCE(modification_time, localtimestamp) WHERE show_in_trash = true AND trashed_at IS NULL;
UPDATE core.shortcut SET trashed_at = COALESCE(modification_time, localtimestamp) WHERE show_in_trash = true AND trashed_at IS NULL;

--    A row has a trashed_at exactly when it is a trash root. Cleared on anything else first, so the
--    constraint cannot fail and stop the upgrade.
UPDATE core.folder   SET trashed_at = NULL WHERE show_in_trash = false AND trashed_at IS NOT NULL;
UPDATE core.network  SET trashed_at = NULL WHERE show_in_trash = false AND trashed_at IS NOT NULL;
UPDATE core.shortcut SET trashed_at = NULL WHERE show_in_trash = false AND trashed_at IS NOT NULL;

ALTER TABLE core.folder   DROP CONSTRAINT IF EXISTS folder_trash_root_has_trashed_at;
ALTER TABLE core.folder   ADD  CONSTRAINT folder_trash_root_has_trashed_at   CHECK (show_in_trash = (trashed_at IS NOT NULL));
ALTER TABLE core.network  DROP CONSTRAINT IF EXISTS network_trash_root_has_trashed_at;
ALTER TABLE core.network  ADD  CONSTRAINT network_trash_root_has_trashed_at  CHECK (show_in_trash = (trashed_at IS NOT NULL));
ALTER TABLE core.shortcut DROP CONSTRAINT IF EXISTS shortcut_trash_root_has_trashed_at;
ALTER TABLE core.shortcut ADD  CONSTRAINT shortcut_trash_root_has_trashed_at CHECK (show_in_trash = (trashed_at IS NOT NULL));
```
