package org.ndexbio.common.models.dao.postgresql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.ndexbio.common.models.dao.DeletedFileIds;
import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.RestoredFile;
import org.ndexbio.common.models.dao.TrashDAO;
import org.ndexbio.common.models.dao.TrashRoot;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.TrashRestoreRequest;
import org.ndexbio.model.object.network.VisibilityType;


public class PostgresTrashDAO extends NdexDBDAO implements TrashDAO {

    /* Effective-permission resolution over the folder hierarchy. Injectable for tests. */
    private FilePermissionResolver permissionResolver;

    public PostgresTrashDAO() throws SQLException {
        super();
        this.permissionResolver = new PostgresFilePermissionResolver(db);
    }

    /** Package-private so unit tests can supply a mock connection, as the sibling DAOs do. */
    PostgresTrashDAO(Connection conn) throws SQLException {
        super(conn);
        this.permissionResolver = new PostgresFilePermissionResolver(db);
    }

    /** Package-private injection seam so unit tests can supply a mock resolver. */
    void setPermissionResolver(FilePermissionResolver resolver) {
        this.permissionResolver = resolver;
    }

    /**
     * Whether a restored item may go back into its original parent folder, rather than being relocated
     * to the user's home.
     *
     * <p>Requires the parent to still be live and the user to hold write on it — by ownership, a direct
     * grant, or <em>inheritance from an ancestor folder</em>. The previous direct-row check reported
     * "no access" for a user whose write came from a parent folder, so an item they were fully entitled
     * to restore was silently relocated to their home instead, disagreeing with what the folder
     * listings told them they could do.</p>
     */
    private boolean canRestoreInto(UUID parentFolderId, UUID userId) throws SQLException {
        if (parentFolderId == null)
            return false;

        try (PreparedStatement pst = db.prepareStatement(
                "SELECT 1 FROM folder WHERE \"UUID\"=? AND is_deleted=false")) {
            pst.setObject(1, parentFolderId);
            try (ResultSet rs = pst.executeQuery()) {
                if (!rs.next())
                    return false;   // parent gone or trashed — restore to home
            }
        }

        return Permissions.WRITE == permissionResolver.effectiveFolderPermission(parentFolderId, userId);
    }

    /**
     * Lists the trash roots owned by a specific user — the items they deleted directly. Items trashed
     * along with a folder are not listed; they come and go with that folder.
     * Returns a FileItemSummary list with type = folder|network|shortcut.
     *
     * <p>Each summary carries two times, and they mean different things. {@code modificationTime} is
     * when the item's content last changed, as in every other listing. {@code trashedAt} is when it
     * was moved to the trash: the date a bin shows, and what the retention period counts from.</p>
     */
    public List<FileItemSummary> listTrashedItemsOfUser(UUID ownerId) throws SQLException {
        List<FileItemSummary> results = new ArrayList<>();

        // 1) Folders
        String folderSql = 
            "SELECT \"UUID\", name, modification_time, updated_by, description, trashed_at FROM folder " +
            "WHERE owneruuid=? AND is_deleted=true AND show_in_trash = true";
        try (PreparedStatement pst = db.prepareStatement(folderSql)) {
            pst.setObject(1, ownerId);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
					Map<String, Object> attr = null;
                    attr = new HashMap<>();
                    attr.put("description", rs.getString(5));
                    FileItemSummary summary = new FileItemSummary(
                        (UUID) rs.getObject(1), FileType.FOLDER,
                        rs.getString(2), rs.getTimestamp(3), rs.getString(4),
                        attr);
                    summary.setTrashedAt(rs.getTimestamp(6));
                    results.add(summary);
                }
            }
        }

        // 2) Networks
        String networkSql =
            "SELECT \"UUID\", name, modification_time, updated_by, description, edgecount, visibility, " +
            "ndexdoi, certified, trashed_at FROM network " +
            "WHERE owneruuid=? AND is_deleted=true AND show_in_trash = true";
        try (PreparedStatement pst = db.prepareStatement(networkSql)) {
            pst.setObject(1, ownerId);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> attr = null;
                    attr = new HashMap<>();
                    attr.put("description", rs.getString("description"));
                    FileItemSummary summary = new FileItemSummary(
                        (UUID) rs.getObject("UUID"), FileType.NETWORK,
                        rs.getString("name"), rs.getTimestamp("modification_time"),
                        rs.getString("updated_by"),
                        attr);
                    summary.setTrashedAt(rs.getTimestamp("trashed_at"));
                    summary.setEdges((Integer) rs.getObject("edgecount"));
                    summary.setVisibility(rs.getString("visibility"));
                    // Trashed networks report certification like every other listing. doi comes
                    // along because isCertified carries no meaning without it: no doi means
                    // certification is not applicable, not that the network failed to certify.
                    summary.setDoi(rs.getString("ndexdoi"));
                    summary.setIsCertified(rs.getBoolean("certified"));
                    results.add(summary);
                }
            }
        }

        // 3) Shortcuts
        String shortcutSql =
            "SELECT \"UUID\", name, modification_time, updated_by, target_type, target, trashed_at FROM shortcut " +
            "WHERE owneruuid=? AND is_deleted=true AND show_in_trash = true";
        try (PreparedStatement pst = db.prepareStatement(shortcutSql)) {
            pst.setObject(1, ownerId);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                	Map<String, Object> attr = null;
                    attr = new HashMap<>();
					String targetType = rs.getString(5);
					UUID targetId = (UUID) rs.getObject(6);
                    attr.put("target_type", targetType);
					attr.put("target", targetId);
                    FileItemSummary summary = new FileItemSummary(
                            (UUID) rs.getObject(1), FileType.SHORTCUT,
                            rs.getString(2), rs.getTimestamp(3), rs.getString(4), attr);
                    summary.setTrashedAt(rs.getTimestamp(7));
                    results.add(summary);
                }
            }
        }

        return results;
    }
    

    // ── trash roots and their members ─────────────────────────────────────────────────────────────
    //
    // A trash ROOT is an item the user deleted directly: is_deleted = true AND show_in_trash = true.
    // Forcing the delete of a folder also marks everything live beneath it is_deleted = true while
    // leaving show_in_trash = false; those rows are the root's MEMBERS. Nothing stores which root a
    // member belongs to — it is derived by walking parent links down from the root through member
    // folders. The walk stops at any folder that is itself a root: that folder was trashed on its own
    // earlier, and it and everything beneath it stay in the bin when the folder above it is restored.
    //
    // A root also carries trashed_at, the time it was trashed; a CHECK constraint keeps "is a root"
    // and "has a trashed_at" the same thing. Members carry none. Neither trashing nor restoring
    // writes modification_time, on roots or members: an item that has been through the trash still
    // says when its content last changed.

    /** SQL predicate selecting trash roots. */
    private static final String IS_ROOT = "is_deleted = true AND show_in_trash = true";

    /** SQL predicate selecting rows trashed along with a folder above them. */
    private static final String IS_MEMBER = "is_deleted = true AND show_in_trash = false";

    private static String tableOf(FileType type) throws SQLException {
        switch (type) {
            case FOLDER:   return "folder";
            case NETWORK:  return "network";
            case SHORTCUT: return "shortcut";
            default:       throw new SQLException("Unsupported file type: " + type);
        }
    }

    /** Binds a uuid list as one array parameter, for {@code = ANY(?)}. */
    private void bindIdArray(PreparedStatement pst, int index, List<UUID> ids) throws SQLException {
        pst.setArray(index, db.createArrayOf("uuid", ids.toArray(new UUID[0])));
    }

    private static List<UUID> distinct(List<UUID> ids) {
        if (ids == null)
            return List.of();
        return new ArrayList<>(new LinkedHashSet<>(ids));
    }

    /** A row an operation touched, before its owner's name is known. */
    private record TouchedRow(UUID id, FileType type, UUID ownerId, String visibility) {}

    /**
     * The folders of the group rooted at {@code rootFolderId}: the root itself, then every member
     * folder beneath it at any depth. Must be read before the group's flags are changed, since
     * membership is recognised by those flags.
     */
    private List<UUID> groupFolderIds(UUID rootFolderId) throws SQLException {
        String sql =
            "WITH RECURSIVE grp AS (" +
            "  SELECT \"UUID\" FROM folder WHERE \"UUID\" = ? " +
            "  UNION " +
            "  SELECT f.\"UUID\" FROM folder f JOIN grp g ON f.parent = g.\"UUID\" " +
            "   WHERE f.is_deleted = true AND f.show_in_trash = false" +
            ") SELECT \"UUID\" FROM grp";
        List<UUID> ids = new ArrayList<>();
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            pst.setObject(1, rootFolderId);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    ids.add((UUID) rs.getObject(1));
                }
            }
        }
        return ids;
    }

    /**
     * The ids among {@code ids} that are NOT trash roots of {@code table} owned by {@code ownerId}.
     * {@code table} is a literal supplied by this class, never caller input.
     */
    private List<UUID> notOwnedRoots(String table, List<UUID> ids, UUID ownerId) throws SQLException {
        if (ids.isEmpty())
            return List.of();
        Set<UUID> found = new HashSet<>();
        String sql = "SELECT \"UUID\" FROM " + table
                + " WHERE \"UUID\" = ANY(?) AND owneruuid = ? AND " + IS_ROOT;
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            bindIdArray(pst, 1, ids);
            pst.setObject(2, ownerId);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    found.add((UUID) rs.getObject(1));
                }
            }
        }
        List<UUID> missing = new ArrayList<>();
        for (UUID id : ids) {
            if (!found.contains(id))
                missing.add(id);
        }
        return missing;
    }

    /** Runs a statement ending in {@code RETURNING "UUID", owneruuid, visibility} and collects its rows. */
    private static void collectTouched(PreparedStatement pst, FileType type, List<TouchedRow> into)
            throws SQLException {
        try (ResultSet rs = pst.executeQuery()) {
            while (rs.next()) {
                into.add(new TouchedRow((UUID) rs.getObject(1), type, (UUID) rs.getObject(2), rs.getString(3)));
            }
        }
    }

    /** Resolves owner names in one query and produces the entries a re-index needs. */
    private List<RestoredFile> withOwnerNames(List<TouchedRow> rows) throws SQLException {
        if (rows.isEmpty())
            return List.of();

        List<UUID> ownerIds = new ArrayList<>(new LinkedHashSet<>(rows.stream().map(TouchedRow::ownerId).toList()));
        Map<UUID, String> names = new HashMap<>();
        try (PreparedStatement pst = db.prepareStatement(
                "SELECT \"UUID\", user_name FROM ndex_user WHERE \"UUID\" = ANY(?)")) {
            bindIdArray(pst, 1, ownerIds);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    names.put((UUID) rs.getObject(1), rs.getString(2));
                }
            }
        }

        List<RestoredFile> result = new ArrayList<>(rows.size());
        for (TouchedRow r : rows) {
            result.add(new RestoredFile(r.id(), r.type(), r.ownerId(), names.get(r.ownerId()),
                    parseVisibility(r.visibility())));
        }
        return result;
    }

    /** An absent or unrecognised stored value is treated as the most restrictive visibility. */
    private static VisibilityType parseVisibility(String stored) {
        if (stored == null)
            return VisibilityType.PRIVATE;
        try {
            return VisibilityType.valueOf(stored.toUpperCase());
        } catch (IllegalArgumentException e) {
            return VisibilityType.PRIVATE;
        }
    }

    // ── restore ───────────────────────────────────────────────────────────────────────────────────

    @Override
    public List<RestoredFile> restoreTrashedItems(UUID userId, TrashRestoreRequest request)
            throws SQLException, NdexException {
        List<UUID> folders = distinct(request.getFolders());
        List<UUID> networks = distinct(request.getNetworks());
        List<UUID> shortcuts = distinct(request.getShortcuts());

        // Validate everything before changing anything. Restore used to act on whatever id it was
        // handed: another user's trashed item, a member in the middle of someone's trashed folder,
        // even a live item — which it then moved to its owner's home, stripping every permission the
        // item inherited from its folder. Only the caller's own trash roots are restorable.
        List<UUID> rejected = new ArrayList<>();
        rejected.addAll(notOwnedRoots("folder", folders, userId));
        rejected.addAll(notOwnedRoots("network", networks, userId));
        rejected.addAll(notOwnedRoots("shortcut", shortcuts, userId));
        if (!rejected.isEmpty()) {
            throw new ObjectNotFoundException("Not found in your trash: " + rejected
                    + ". Only items listed by GET /v3/files/trash can be restored; nothing was restored.");
        }

        List<TouchedRow> restored = new ArrayList<>();

        // Phase 1: bring every group back to life where it sits.
        for (UUID folderId : folders) {
            restoreFolderGroup(folderId, restored);
        }
        for (UUID networkId : networks) {
            restoreRootRow("network", FileType.NETWORK, networkId, restored);
        }
        for (UUID shortcutId : shortcuts) {
            restoreRootRow("shortcut", FileType.SHORTCUT, shortcutId, restored);
        }

        // Phase 2: decide where each root ends up. This runs after phase 1 on purpose, so the answer
        // does not depend on the order the request listed things in: a root whose original parent is
        // another root in the same request goes back inside it, because that parent is live by now.
        for (UUID folderId : folders) {
            relocateToHomeUnlessWritable("folder", folderId, userId);
        }
        for (UUID networkId : networks) {
            relocateToHomeUnlessWritable("network", networkId, userId);
        }
        for (UUID shortcutId : shortcuts) {
            relocateToHomeUnlessWritable("shortcut", shortcutId, userId);
        }

        return withOwnerNames(restored);
    }

    /**
     * Clears the trash flags and the trash time on one root row. {@code table} is a literal supplied
     * by this class. {@code modification_time} is not written: restoring an item does not change its
     * content, and stamping it here would leave a restored item claiming it was modified just now.
     *
     * @throws ObjectNotFoundException when the row is no longer a trash root. It was one when the
     *         request was validated, so something removed it in between — in practice the retention
     *         sweep, which locks a root before purging it. Failing here keeps the request
     *         all-or-nothing: the caller's transaction is abandoned rather than reporting success for
     *         an item that is gone.
     */
    private void restoreRootRow(String table, FileType type, UUID rootId, List<TouchedRow> restored)
            throws SQLException, ObjectNotFoundException {
        String sql = "UPDATE " + table + " SET is_deleted=false, show_in_trash=false, trashed_at=NULL"
                + " WHERE \"UUID\"=? AND " + IS_ROOT
                + " RETURNING \"UUID\", owneruuid, visibility";
        int before = restored.size();
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            pst.setObject(1, rootId);
            collectTouched(pst, type, restored);
        }
        if (restored.size() == before) {
            throw new ObjectNotFoundException("Not found in your trash: [" + rootId
                    + "]. It was permanently deleted while this request was running; nothing was restored.");
        }
    }

    /**
     * Restores a folder root and everything that was trashed along with it. Items inside the folder
     * that were trashed on their own, before the folder was, are roots of their own and stay in the
     * bin.
     */
    private void restoreFolderGroup(UUID rootId, List<TouchedRow> restored)
            throws SQLException, ObjectNotFoundException {
        // Read the group before any flag changes: members are recognised by their flags.
        List<UUID> group = groupFolderIds(rootId);

        restoreRootRow("folder", FileType.FOLDER, rootId, restored);

        // Members come back exactly as they went: only the flag changes.
        String memberFolders = "UPDATE folder SET is_deleted=false"
                + " WHERE \"UUID\" = ANY(?) AND " + IS_MEMBER
                + " RETURNING \"UUID\", owneruuid, visibility";
        try (PreparedStatement pst = db.prepareStatement(memberFolders)) {
            bindIdArray(pst, 1, group);
            collectTouched(pst, FileType.FOLDER, restored);
        }

        restoreMembersIn("network", FileType.NETWORK, group, restored);
        restoreMembersIn("shortcut", FileType.SHORTCUT, group, restored);
    }

    private void restoreMembersIn(String table, FileType type, List<UUID> group,
            List<TouchedRow> restored) throws SQLException {
        String sql = "UPDATE " + table + " SET is_deleted=false"
                + " WHERE parent = ANY(?) AND " + IS_MEMBER
                + " RETURNING \"UUID\", owneruuid, visibility";
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            bindIdArray(pst, 1, group);
            collectTouched(pst, type, restored);
        }
    }

    /**
     * Leaves a restored root in its original parent when that folder is live and the user can write to
     * it, and otherwise moves it to the user's home. {@code table} is a literal supplied by this class.
     */
    private void relocateToHomeUnlessWritable(String table, UUID rootId, UUID userId) throws SQLException {
        UUID parentId = null;
        try (PreparedStatement pst = db.prepareStatement(
                "SELECT parent FROM " + table + " WHERE \"UUID\"=?")) {
            pst.setObject(1, rootId);
            try (ResultSet rs = pst.executeQuery()) {
                if (rs.next()) {
                    parentId = (UUID) rs.getObject(1);
                }
            }
        }
        if (parentId == null || canRestoreInto(parentId, userId))
            return;

        try (PreparedStatement pst = db.prepareStatement(
                "UPDATE " + table + " SET parent=NULL WHERE \"UUID\"=?")) {
            pst.setObject(1, rootId);
            pst.executeUpdate();
        }
    }

    // ── purge ─────────────────────────────────────────────────────────────────────────────────────

    @Override
    public FileType getTrashRootType(UUID itemId, UUID ownerId) throws SQLException {
        String sql = "SELECT '" + FileType.FOLDER + "'::text FROM folder WHERE \"UUID\"=? AND owneruuid=? AND " + IS_ROOT
                + " UNION ALL "
                + "SELECT '" + FileType.NETWORK + "'::text FROM network WHERE \"UUID\"=? AND owneruuid=? AND " + IS_ROOT
                + " UNION ALL "
                + "SELECT '" + FileType.SHORTCUT + "'::text FROM shortcut WHERE \"UUID\"=? AND owneruuid=? AND " + IS_ROOT;

        try (PreparedStatement pst = db.prepareStatement(sql)) {
            for (int i = 0; i < 3; i++) {
                pst.setObject(2 * i + 1, itemId);
                pst.setObject(2 * i + 2, ownerId);
            }
            try (ResultSet rs = pst.executeQuery()) {
                if (rs.next()) {
                    return FileType.valueOf(rs.getString(1));
                }
                return null;
            }
        }
    }

    @Override
    public PurgeResult permanentlyDeleteTrashedItem(UUID itemId, FileType type, UUID ownerId)
            throws SQLException, NdexException {
        // Purge used to check only that the caller was signed in, so anyone who knew the id of a
        // trashed item could permanently delete it.
        if (!notOwnedRoots(tableOf(type), List.of(itemId), ownerId).isEmpty()) {
            throw new ObjectNotFoundException("Item " + itemId + " not found in your trash.");
        }
        return purgeRoot(itemId, type, ownerId);
    }

    @Override
    public PurgeResult permanentlyDeleteAllTrashedItemsOfUser(UUID ownerId) throws SQLException {
        // One root at a time through the same routine a single purge uses. Deleting every row with
        // is_deleted = true, as this used to, also destroyed rows that are soft-deleted without being
        // in the bin, and failed outright when a trashed folder held a collaborator's subfolder.
        List<PurgeResult> results = new ArrayList<>();
        for (FileType type : new FileType[] { FileType.FOLDER, FileType.NETWORK, FileType.SHORTCUT }) {
            for (UUID rootId : rootIdsOf(tableOf(type), ownerId)) {
                results.add(purgeRoot(rootId, type, ownerId));
            }
        }
        return PurgeResult.merge(results);
    }

    /** Ids of the trash roots in {@code table} owned by {@code ownerId}. {@code table} is a literal. */
    private List<UUID> rootIdsOf(String table, UUID ownerId) throws SQLException {
        List<UUID> ids = new ArrayList<>();
        try (PreparedStatement pst = db.prepareStatement(
                "SELECT \"UUID\" FROM " + table + " WHERE owneruuid=? AND " + IS_ROOT)) {
            pst.setObject(1, ownerId);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    ids.add((UUID) rs.getObject(1));
                }
            }
        }
        return ids;
    }

    /** Physically removes one trash root, already verified to belong to {@code ownerId}. */
    private PurgeResult purgeRoot(UUID rootId, FileType type, UUID ownerId) throws SQLException {
        switch (type) {
            case FOLDER:
                return purgeFolderGroup(rootId, ownerId);

            case NETWORK:
                deleteNetworkRows(List.of(rootId));
                return new PurgeResult(new DeletedFileIds(List.of(), List.of(rootId), List.of()), List.of());

            case SHORTCUT:
                try (PreparedStatement pst = db.prepareStatement("DELETE FROM shortcut WHERE \"UUID\"=?")) {
                    pst.setObject(1, rootId);
                    pst.executeUpdate();
                }
                return new PurgeResult(new DeletedFileIds(List.of(), List.of(), List.of(rootId)), List.of());

            default:
                throw new SQLException("Unsupported file type: " + type);
        }
    }

    /**
     * Physically removes a folder root and its members.
     *
     * <p>Two kinds of row can still point into the group without belonging to it, and neither is the
     * purger's to destroy:</p>
     * <ul>
     * <li>anything inside the folder that was trashed on its own before the folder was. It is a root
     *     in its own right, so it moves to its owner's home and stays in their bin;</li>
     * <li>member networks owned by someone other than the folder's owner. They return to their own
     *     owner's home as live networks.</li>
     * </ul>
     */
    private PurgeResult purgeFolderGroup(UUID rootId, UUID ownerId) throws SQLException {
        List<UUID> group = groupFolderIds(rootId);

        // 1. Move out everything parented in the group that is not a member of it. Without this the
        //    folder delete below fails on the parent foreign key of a separately trashed subfolder or
        //    shortcut, and leaves a separately trashed network pointing at a folder that is gone.
        for (String table : new String[] { "folder", "network", "shortcut" }) {
            String sql = "UPDATE " + table + " SET parent=NULL"
                    + " WHERE parent = ANY(?) AND (is_deleted = false OR show_in_trash = true)";
            try (PreparedStatement pst = db.prepareStatement(sql)) {
                bindIdArray(pst, 1, group);
                pst.executeUpdate();
            }
        }

        // 2. Hand member networks that belong to other people back to them, as they were: a member
        //    has no trashed_at to clear, and its modification_time was never touched.
        List<TouchedRow> released = new ArrayList<>();
        String releaseSql = "UPDATE network SET is_deleted=false, parent=NULL"
                + " WHERE parent = ANY(?) AND " + IS_MEMBER + " AND owneruuid <> ?"
                + " RETURNING \"UUID\", owneruuid, visibility";
        try (PreparedStatement pst = db.prepareStatement(releaseSql)) {
            bindIdArray(pst, 1, group);
            pst.setObject(2, ownerId);
            collectTouched(pst, FileType.NETWORK, released);
        }

        // 3. Members.
        List<UUID> networkIds = new ArrayList<>();
        try (PreparedStatement pst = db.prepareStatement(
                "SELECT \"UUID\" FROM network WHERE parent = ANY(?) AND " + IS_MEMBER)) {
            bindIdArray(pst, 1, group);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    networkIds.add((UUID) rs.getObject(1));
                }
            }
        }
        deleteNetworkRows(networkIds);

        List<UUID> shortcutIds = new ArrayList<>();
        try (PreparedStatement pst = db.prepareStatement(
                "DELETE FROM shortcut WHERE parent = ANY(?) AND " + IS_MEMBER + " RETURNING \"UUID\"")) {
            bindIdArray(pst, 1, group);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    shortcutIds.add((UUID) rs.getObject(1));
                }
            }
        }

        // 4. The folders themselves, root included, in one statement so the parent links between them
        //    are checked only once they are all gone.
        try (PreparedStatement pst = db.prepareStatement(
                "DELETE FROM folder_permission WHERE folder_id = ANY(?)")) {
            bindIdArray(pst, 1, group);
            pst.executeUpdate();
        }
        try (PreparedStatement pst = db.prepareStatement("DELETE FROM folder WHERE \"UUID\" = ANY(?)")) {
            bindIdArray(pst, 1, group);
            pst.executeUpdate();
        }

        return new PurgeResult(new DeletedFileIds(group, networkIds, shortcutIds), withOwnerNames(released));
    }

    // ── retention ─────────────────────────────────────────────────────────────────────────────────

    /**
     * Key of the advisory lock that serialises retention sweeps. Arbitrary; it only has to be a
     * value nothing else in this database uses as an advisory lock key.
     */
    static final long RETENTION_SWEEP_LOCK_KEY = 7_242_015_003L;

    @Override
    public boolean tryLockRetentionSweep() throws SQLException {
        // Transaction-scoped rather than session-scoped on purpose. Connections come from a pool, so
        // a session-level lock would outlive this DAO on a connection handed to someone else; this
        // one is released by the commit or rollback that ends the transaction, however it ends.
        try (PreparedStatement pst = db.prepareStatement("SELECT pg_try_advisory_xact_lock(?)")) {
            pst.setLong(1, RETENTION_SWEEP_LOCK_KEY);
            try (ResultSet rs = pst.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** One arm per table: the trash roots trashed before the bound timestamp. */
    private static String expiredRootsSql(String projection) throws SQLException {
        StringBuilder sb = new StringBuilder();
        for (FileType type : new FileType[] { FileType.FOLDER, FileType.NETWORK, FileType.SHORTCUT }) {
            if (sb.length() > 0)
                sb.append(" UNION ALL ");
            sb.append("SELECT ").append(projection.replace("{type}", type.toString()))
              .append(" FROM ").append(tableOf(type))
              .append(" WHERE ").append(IS_ROOT).append(" AND trashed_at < ?");
        }
        return sb.toString();
    }

    @Override
    public long countExpiredTrashRoots(Timestamp trashedBefore) throws SQLException {
        String sql = "SELECT count(*) FROM (" + expiredRootsSql("1") + ") expired";
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            for (int i = 1; i <= 3; i++) {
                pst.setTimestamp(i, trashedBefore);
            }
            try (ResultSet rs = pst.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    @Override
    public List<TrashRoot> listExpiredTrashRoots(Timestamp trashedBefore, int limit) throws SQLException {
        // Oldest first, so a backlog larger than one run's limit drains in the order it built up.
        // The uuid breaks ties so the order is total and successive runs do not shuffle it.
        String sql = expiredRootsSql("\"UUID\", '{type}'::text, owneruuid, trashed_at")
                + " ORDER BY 4, 1 LIMIT ?";
        List<TrashRoot> roots = new ArrayList<>();
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            for (int i = 1; i <= 3; i++) {
                pst.setTimestamp(i, trashedBefore);
            }
            pst.setInt(4, limit);
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    roots.add(new TrashRoot((UUID) rs.getObject(1), FileType.valueOf(rs.getString(2)),
                            (UUID) rs.getObject(3)));
                }
            }
        }
        return roots;
    }

    @Override
    public PurgeResult purgeExpiredTrashRoot(TrashRoot root, Timestamp trashedBefore) throws SQLException {
        // Lock the root and re-check it under the lock. A restore updates this same row first, so
        // whichever of the two gets here first wins cleanly: if the restore did, this statement
        // waits for it and then finds the row no longer matches; if this did, the restore waits and
        // then finds the row gone. The owner is read here as well rather than trusted from the
        // listing, since it decides which member networks are deleted and which are handed back.
        UUID ownerId;
        String sql = "SELECT owneruuid FROM " + tableOf(root.type())
                + " WHERE \"UUID\"=? AND " + IS_ROOT + " AND trashed_at < ? FOR UPDATE";
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            pst.setObject(1, root.id());
            pst.setTimestamp(2, trashedBefore);
            try (ResultSet rs = pst.executeQuery()) {
                if (!rs.next())
                    return null;
                ownerId = (UUID) rs.getObject(1);
            }
        }
        return purgeRoot(root.id(), root.type(), ownerId);
    }

    /** Removes network rows together with the rows in other tables that reference them. */
    private void deleteNetworkRows(List<UUID> networkIds) throws SQLException {
        if (networkIds.isEmpty())
            return;
        for (String sql : new String[] {
                "DELETE FROM user_network_membership WHERE network_id = ANY(?)",
                "DELETE FROM cyweb_workspace_network WHERE network_id = ANY(?)",
                "DELETE FROM network WHERE \"UUID\" = ANY(?)" }) {
            try (PreparedStatement pst = db.prepareStatement(sql)) {
                bindIdArray(pst, 1, networkIds);
                pst.executeUpdate();
            }
        }
    }

}
