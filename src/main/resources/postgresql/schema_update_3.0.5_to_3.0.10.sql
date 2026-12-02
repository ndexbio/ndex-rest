-- NDEx schema migration: 3.0.5 → 3.0.10
-- Trash bin: indexes for trashed rows, a one-time data fix, the invariants behind the trash flags,
-- and a trashed_at column recording when a trash root went to the trash.
--
-- The trash bin keeps its two flags:
--
--   is_deleted = true  AND show_in_trash = true    a trash ROOT: the item the user deleted. Listed in
--                                                  the bin, restored and purged by its owner.
--   is_deleted = true  AND show_in_trash = false   a MEMBER: swept into the trash by the forced delete
--                                                  of a folder above it. Comes and goes with its root.
--
-- A root's members are found by walking parent links down from it through member folders.
--
-- One column is added to each of folder, network and shortcut: trashed_at, set on trash roots only.
-- No existing column is changed or dropped.
--
-- Idempotent and safe to re-run.

-- ── 1. Find trashed children by parent ───────────────────────────────────────────────────────────
-- Restoring or purging a trashed folder walks its trashed children. The existing *_parent_idx
-- indexes are partial on is_deleted = false, so they cover live rows only and every step of that
-- walk scanned the whole table — the network table included, once per folder in the tree.

CREATE INDEX IF NOT EXISTS folder_trashed_parent_idx
    ON core.folder (parent)
    WHERE is_deleted = true;

CREATE INDEX IF NOT EXISTS network_trashed_parent_idx
    ON core.network (parent)
    WHERE is_deleted = true;

CREATE INDEX IF NOT EXISTS shortcut_trashed_parent_idx
    ON core.shortcut (parent)
    WHERE is_deleted = true;

-- ── 2. Find trash roots ──────────────────────────────────────────────────────────────────────────
-- The bin listing (roots of one owner). Small: only roots are indexed. The folder and shortcut
-- owner indexes are partial on is_deleted = false and so never served this query.

CREATE INDEX IF NOT EXISTS folder_trash_root_idx
    ON core.folder (owneruuid)
    WHERE show_in_trash = true;

CREATE INDEX IF NOT EXISTS network_trash_root_idx
    ON core.network (owneruuid)
    WHERE show_in_trash = true;

CREATE INDEX IF NOT EXISTS shortcut_trash_root_idx
    ON core.shortcut (owneruuid)
    WHERE show_in_trash = true;

-- ── 3. Detach networks deleted through the v2 API ────────────────────────────────────────────────
-- DELETE /v2/network/{id} soft-deletes the row, removes the network's files, and does not put it in
-- the bin. That leaves it in the same state as a member (deleted, not a root) while still parented
-- in its folder — so trashing that folder and restoring it brought the network back to life with no
-- files behind it. From this release the v2 delete clears parent itself; this fixes the rows it
-- left behind.
--
-- A genuine member always sits in a trashed folder, because the folder it is in was trashed with it.
-- So a deleted non-root network whose parent folder is live, or no longer exists, cannot be a member
-- and must be a v2 deletion.
--
-- What this cannot fix: a v2-deleted network whose folder is in the trash right now is
-- indistinguishable from a member of that folder, and is left alone. Restoring that folder will
-- still bring it back as a network with no content. Only folders already in the trash when this
-- runs are exposed, and the exposure ends as they are restored or purged.

UPDATE core.network n
   SET parent = NULL
 WHERE n.is_deleted = true
   AND n.show_in_trash = false
   AND n.parent IS NOT NULL
   AND NOT EXISTS (
       SELECT 1 FROM core.folder f
        WHERE f."UUID" = n.parent AND f.is_deleted = true
   );

-- ── 4. Only a deleted row can be a trash root ────────────────────────────────────────────────────
-- Every code path keeps this true; the constraint makes the database hold it as well. A live row
-- carrying show_in_trash would be listed in the bin while still in use.
--
-- The flag is cleared on any such row first. None is expected, but a failed constraint would stop
-- the upgrade — and with it the server — and clearing a flag that has no meaning on a live row is
-- the safe repair.

UPDATE core.folder   SET show_in_trash = false WHERE show_in_trash = true AND is_deleted = false;
UPDATE core.network  SET show_in_trash = false WHERE show_in_trash = true AND is_deleted = false;
UPDATE core.shortcut SET show_in_trash = false WHERE show_in_trash = true AND is_deleted = false;

ALTER TABLE core.folder   DROP CONSTRAINT IF EXISTS folder_trash_root_is_deleted;
ALTER TABLE core.folder   ADD  CONSTRAINT folder_trash_root_is_deleted
    CHECK (NOT show_in_trash OR is_deleted);

ALTER TABLE core.network  DROP CONSTRAINT IF EXISTS network_trash_root_is_deleted;
ALTER TABLE core.network  ADD  CONSTRAINT network_trash_root_is_deleted
    CHECK (NOT show_in_trash OR is_deleted);

ALTER TABLE core.shortcut DROP CONSTRAINT IF EXISTS shortcut_trash_root_is_deleted;
ALTER TABLE core.shortcut ADD  CONSTRAINT shortcut_trash_root_is_deleted
    CHECK (NOT show_in_trash OR is_deleted);

-- ── 5. When a root went to the trash ─────────────────────────────────────────────────────────────
-- Until this release the trash kept its time in modification_time: trashing an item overwrote the
-- column, on the item and on everything trashed along with it, and restoring overwrote it again. An
-- item that had been through the trash no longer said when its content last changed.
--
-- trashed_at takes that job over. It is set on a trash root when it is trashed and cleared when it
-- is restored; retention and the bin listing read it, and modification_time is left alone by both
-- trash and restore. Members carry no trashed_at: they expire with their root.

ALTER TABLE core.folder   ADD COLUMN IF NOT EXISTS trashed_at timestamp without time zone;
ALTER TABLE core.network  ADD COLUMN IF NOT EXISTS trashed_at timestamp without time zone;
ALTER TABLE core.shortcut ADD COLUMN IF NOT EXISTS trashed_at timestamp without time zone;

-- Roots already in the bin. Their modification_time IS the time they were trashed, because that is
-- where earlier releases wrote it; what the item's content was last modified before that is already
-- lost and cannot be recovered. A root with no modification_time at all is given the current time,
-- which keeps it for a full retention window rather than expiring it at once.

UPDATE core.folder   SET trashed_at = COALESCE(modification_time, localtimestamp)
 WHERE show_in_trash = true AND trashed_at IS NULL;
UPDATE core.network  SET trashed_at = COALESCE(modification_time, localtimestamp)
 WHERE show_in_trash = true AND trashed_at IS NULL;
UPDATE core.shortcut SET trashed_at = COALESCE(modification_time, localtimestamp)
 WHERE show_in_trash = true AND trashed_at IS NULL;

-- A row is a trash root exactly when it has a trashed_at. Retention selects roots by that column, so
-- a root without one would never expire, and a timestamp on anything else would mean nothing.
--
-- This ties the schema to the server version. A server older than 3.0.10 sets show_in_trash without
-- trashed_at, so once this constraint exists its trash operations fail. Apply this script and the
-- 3.0.10 server together.
--
-- No row can carry trashed_at without being a root at this point (the column is new, and the
-- statements above fill it on roots only), but clearing it first keeps a re-run from failing on a row
-- somebody edited by hand.

UPDATE core.folder   SET trashed_at = NULL WHERE show_in_trash = false AND trashed_at IS NOT NULL;
UPDATE core.network  SET trashed_at = NULL WHERE show_in_trash = false AND trashed_at IS NOT NULL;
UPDATE core.shortcut SET trashed_at = NULL WHERE show_in_trash = false AND trashed_at IS NOT NULL;

ALTER TABLE core.folder   DROP CONSTRAINT IF EXISTS folder_trash_root_has_trashed_at;
ALTER TABLE core.folder   ADD  CONSTRAINT folder_trash_root_has_trashed_at
    CHECK (show_in_trash = (trashed_at IS NOT NULL));

ALTER TABLE core.network  DROP CONSTRAINT IF EXISTS network_trash_root_has_trashed_at;
ALTER TABLE core.network  ADD  CONSTRAINT network_trash_root_has_trashed_at
    CHECK (show_in_trash = (trashed_at IS NOT NULL));

ALTER TABLE core.shortcut DROP CONSTRAINT IF EXISTS shortcut_trash_root_has_trashed_at;
ALTER TABLE core.shortcut ADD  CONSTRAINT shortcut_trash_root_has_trashed_at
    CHECK (show_in_trash = (trashed_at IS NOT NULL));
