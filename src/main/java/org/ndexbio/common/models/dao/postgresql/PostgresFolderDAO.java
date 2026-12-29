package org.ndexbio.common.models.dao.postgresql;

import java.io.IOException;
import java.security.SecureRandom;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.Arrays;

import org.ndexbio.common.models.dao.AccessKeyResolver;
import org.ndexbio.common.models.dao.DeletedFileIds;
import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.model.exceptions.ForbiddenOperationException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.FileCount;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.NdexFolder;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.model.object.ShortcutTargetStatus;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;

import jakarta.xml.bind.DatatypeConverter;

public class PostgresFolderDAO extends NdexDBDAO implements FolderDAO {
	
	private static Logger logger = Logger.getLogger(PostgresFolderDAO.class.getName());

	/* Shared access-key validation logic (folder-hierarchy accrual). Injectable for tests. */
	private AccessKeyResolver accessKeyResolver;

	/* Effective-permission resolution over the folder hierarchy. Injectable for tests. */
	private FilePermissionResolver permissionResolver;

	public PostgresFolderDAO() throws SQLException {
		super();
		this.accessKeyResolver = new PostgresAccessKeyResolver(db);
		this.permissionResolver = new PostgresFilePermissionResolver(db);
	}

	PostgresFolderDAO(Connection conn) throws SQLException {
		super(conn);
		this.accessKeyResolver = new PostgresAccessKeyResolver(db);
		this.permissionResolver = new PostgresFilePermissionResolver(db);
	}

	/** Package-private injection seam so unit tests can supply a mock resolver. */
	void setAccessKeyResolver(AccessKeyResolver resolver) {
		this.accessKeyResolver = resolver;
	}

	/** Package-private injection seam so unit tests can supply a mock resolver. */
	void setPermissionResolver(FilePermissionResolver resolver) {
		this.permissionResolver = resolver;
	}
	
	@Override
	public NdexObjectUpdateStatus createFolder(final UUID folderUUID, final UUID ownerId, final UUID parentUUID, final String name, final String description) throws SQLException {
		Timestamp t = new Timestamp(System.currentTimeMillis());

		String sqlStr = "insert into folder (\"UUID\", creation_time, modification_time, is_deleted, name, visibility, owneruuid, access_key_is_on, parent, description) values"
				+ "(?, ?, ?, false, ?, 'PRIVATE',?, false, ?, ?) ";
		try (PreparedStatement pst = db.prepareStatement(sqlStr)) {
			pst.setObject(1, folderUUID);
			pst.setTimestamp(2, t);
			pst.setTimestamp(3, t);
			pst.setString(4, name);
			pst.setObject(5, ownerId);
			pst.setObject(6, parentUUID);
			pst.setString(7, description);

			pst.executeUpdate();
		}
		NdexObjectUpdateStatus result = new NdexObjectUpdateStatus();
		result.setModificationTime(t);
		result.setUuid(folderUUID);
		return result;
	}
	/**
	 * Readable-folder SQL predicate (alias {@code f}) for a viewer, including permissions inherited
	 * from ancestor folders. Resolves the viewer's granted folder set once, so callers embedding the
	 * fragment more than once in a statement must hoist it into a local.
	 */
	String readableFolderCondition(UUID userId) throws SQLException {
	    return permissionResolver.readableConditionSql(FileType.FOLDER, "f", userId,
	            permissionResolver.grantedFolderIds(userId, Permissions.READ));
	}

	@Override
	public boolean isReadable(UUID folderID, UUID userId) throws SQLException, ObjectNotFoundException {
		String sqlStr = "SELECT ("
		        + readableFolderCondition(userId)
		        + ") "
		        + "FROM folder f "
		        + "WHERE f.\"UUID\" = ? "
		        + "  AND f.is_deleted = false";

		try (PreparedStatement pst = db.prepareStatement(sqlStr)) {
			pst.setObject(1, folderID);
		
			try (ResultSet rs = pst.executeQuery()) {
				if (rs.next())
					return rs.getBoolean(1);
				throw new ObjectNotFoundException("Folder", folderID);
			}
		}
	}
	
	@Override
	public boolean accessKeyIsValid(UUID folderId, String accessKey) throws SQLException {
		// A key is valid when it matches an enabled key on this folder or any ancestor folder
		// (full-chain accrual, mirroring folder-permission propagation). See AccessKeyResolver.
		return accessKeyResolver.isFolderKeyValid(folderId, accessKey);
	}

	@Override
	public NdexFolder getFolder(UUID folderId, UUID userId, String accessKey) throws SQLException, ObjectNotFoundException, UnauthorizedOperationException, JsonParseException, JsonMappingException, IOException {

		NdexFolder result;
		String sqlStr = "SELECT f.\"UUID\", f.name, f.parent, f.creation_time, f.modification_time, f.is_deleted, f.description, f.visibility, f.owneruuid as owner_id, " +
				"u.user_name AS owner_name " +
				"FROM folder f JOIN ndex_user u ON f.owneruuid = u.\"UUID\" " +
				"WHERE f.\"UUID\"=?";
		try (PreparedStatement p = db.prepareStatement(sqlStr)) {
			p.setObject(1, folderId);
			try (ResultSet rs = p.executeQuery()) {
				if (rs.next()) {
					result = mapResultSetToNdexFolder(rs);
				} else
					throw new ObjectNotFoundException("Folder" + folderId + " not found in db.");
			}
		}
		return result;
	}

	private NdexFolder mapResultSetToNdexFolder(ResultSet rs) throws SQLException {
		NdexFolder f = new NdexFolder();
		f.setExternalId((UUID) rs.getObject("UUID"));
		f.setName(rs.getString("name"));
		f.setParent((UUID) rs.getObject("parent"));
		f.setCreationTime(rs.getTimestamp("creation_time"));
		f.setModificationTime(rs.getTimestamp("modification_time"));
		f.setIsDeleted(rs.getBoolean("is_deleted"));
		f.setDescription(rs.getString("description"));
		String visibility = rs.getString("visibility");
		if (visibility != null)
			f.setVisibility(VisibilityType.valueOf(visibility));
		f.setOwner_id(rs.getString("owner_id"));
		f.setOwner(rs.getString("owner_name"));
		return f;
	}

	public List<NdexFolder> getFoldersByIds(List<UUID> folderIds) throws SQLException {
		if (folderIds == null || folderIds.isEmpty())
			return new ArrayList<>();

		String placeholders = String.join(",", Collections.nCopies(folderIds.size(), "?"));
		String sql = "SELECT f.\"UUID\", f.name, f.parent, f.creation_time, f.modification_time, f.is_deleted, f.description, f.visibility, f.owneruuid AS owner_id, " +
				"u.user_name AS owner_name " +
				"FROM folder f JOIN ndex_user u ON f.owneruuid = u.\"UUID\" " +
				"WHERE f.\"UUID\" IN (" + placeholders + ")";

		Map<UUID, NdexFolder> folderMap = new HashMap<>(folderIds.size());
		try (PreparedStatement pst = db.prepareStatement(sql)) {
			for (int i = 0; i < folderIds.size(); i++) {
				pst.setObject(i + 1, folderIds.get(i));
			}
			try (ResultSet rs = pst.executeQuery()) {
				while (rs.next()) {
					NdexFolder f = mapResultSetToNdexFolder(rs);
					folderMap.put(f.getExternalId(), f);
				}
			}
		}

		List<NdexFolder> result = new ArrayList<>(folderIds.size());
		for (UUID id : folderIds) {
			NdexFolder f = folderMap.get(id);
			if (f != null) {
				result.add(f);
			}
		}
		return result;
	}
	@Override
	public boolean isFolderOwner(UUID folderId, UUID ownerId) throws SQLException {
		String sqlStr = "select 1 from folder where \"UUID\" = ? and owneruuid = ? and is_deleted=false";
		try (PreparedStatement p = db.prepareStatement(sqlStr)) {
			p.setObject(1, folderId);
			p.setObject(2, ownerId);
			try ( ResultSet rs = p.executeQuery()) {
				return rs.next(); 
			}
		}
	}
	
	private List<UUID> getDescendantFolders(UUID folderId) throws SQLException {
	    List<UUID> descendants = new ArrayList<>();
	    getDescendantFoldersRecursive(folderId, descendants);
	    return descendants;
	}

	private void getDescendantFoldersRecursive(UUID parentId, List<UUID> descendants) throws SQLException {
	    String sql = "SELECT \"UUID\" FROM folder WHERE parent = ? AND is_deleted = false";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, parentId);
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                UUID childId = (UUID) rs.getObject(1);
	                descendants.add(childId);
	                getDescendantFoldersRecursive(childId, descendants);
	            }
	        }
	    }
	}

	/**
	 * Binds {@code ids} to consecutive parameters starting at {@code startIdx} (1-based).
	 *
	 * @return the next free parameter index
	 */
	private static int bindIds(PreparedStatement pst, int startIdx, List<UUID> ids) throws SQLException {
	    int idx = startIdx;
	    for (UUID id : ids) {
	        pst.setObject(idx++, id);
	    }
	    return idx;
	}

	/** {@code (?,?,…)} placeholder list sized for {@code ids}. */
	private static String placeholdersFor(List<UUID> ids) {
	    return String.join(",", Collections.nCopies(ids.size(), "?"));
	}

	/**
	 * Ids of the live {@code network} or {@code shortcut} rows parented anywhere in {@code folderTree}.
	 * {@code table} is a literal supplied by this class, never caller input.
	 */
	private List<UUID> selectChildIdsIn(String table, List<UUID> folderTree) throws SQLException {
	    List<UUID> ids = new ArrayList<>();
	    // Live rows only. A child that is already in the trash was put there on its own and is not
	    // part of this delete: it must not be reported as affected, re-stamped, or removed with it.
	    String sql = "SELECT \"UUID\" FROM " + table + " WHERE parent IN (" + placeholdersFor(folderTree)
	            + ") AND is_deleted = false";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        bindIds(pst, 1, folderTree);
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                ids.add((UUID) rs.getObject(1));
	            }
	        }
	    }
	    return ids;
	}

	/**
	 * Refuses a forced delete that would take other people's networks with it.
	 *
	 * <p>Everywhere else only a network's owner can delete it; a forced folder delete was the one way
	 * around that, letting a folder's owner trash — and then purge — networks that collaborators had
	 * put in it. Shortcuts and subfolders are deliberately not counted: a shortcut is a pointer, not
	 * data, and a subfolder holds nothing of its own, so sweeping them destroys no one's network.
	 * Networks that are already in the trash are not counted either, because this delete does not
	 * touch them.</p>
	 */
	private void rejectIfTreeHoldsNetworksOfOtherOwners(UUID folderId, List<UUID> folderTree)
	        throws SQLException, ForbiddenOperationException {
	    String sql = "SELECT 1 FROM network n WHERE n.parent IN (" + placeholdersFor(folderTree) + ")"
	            + " AND n.is_deleted = false"
	            + " AND n.owneruuid <> (SELECT owneruuid FROM folder WHERE \"UUID\" = ?) LIMIT 1";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        int next = bindIds(pst, 1, folderTree);
	        pst.setObject(next, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (rs.next()) {
	                throw new ForbiddenOperationException(
	                        "This folder contains networks owned by other users. Their owners must move "
	                        + "or delete them before the folder can be deleted.");
	            }
	        }
	    }
	}

	private void rejectIfTreeHoldsProtectedNetworks(List<UUID> folderTree)
	        throws SQLException, ForbiddenOperationException {
	    String sql = "SELECT n.\"UUID\", n.name, n.readonly FROM network n WHERE n.parent IN ("
	            + placeholdersFor(folderTree) + ") AND n.is_deleted = false"
	            + " AND (n.readonly = true OR n.islocked = true) ORDER BY n.name LIMIT 10";
	    List<String> blocking = new ArrayList<>();
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        bindIds(pst, 1, folderTree);
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                blocking.add(rs.getString(2) + " (" + rs.getObject(1) + ", "
	                        + (rs.getBoolean(3) ? "read-only" : "locked") + ")");
	            }
	        }
	    }
	    if (!blocking.isEmpty()) {
	        throw new ForbiddenOperationException(
	                "This folder contains networks that are read-only or locked by another process, "
	                + "which cannot be deleted: " + String.join(", ", blocking));
	    }
	}

	/**
	 * Moves everything already in the trash out of {@code folderTree}, to its owner's home, where it
	 * stays trashed. Called before folders are physically removed: a separately trashed subfolder or
	 * shortcut would otherwise block the delete on its parent foreign key, and a separately trashed
	 * network would be left pointing at a folder that no longer exists.
	 */
	private void detachTrashedChildren(List<UUID> folderTree) throws SQLException {
	    for (String table : new String[] { "folder", "network", "shortcut" }) {
	        String sql = "UPDATE " + table + " SET parent = NULL WHERE parent IN ("
	                + placeholdersFor(folderTree) + ") AND is_deleted = true";
	        try (PreparedStatement pst = db.prepareStatement(sql)) {
	            bindIds(pst, 1, folderTree);
	            pst.executeUpdate();
	        }
	    }
	}

	@Override
	public DeletedFileIds deleteFolder(UUID folderId, boolean force, boolean permanent)
	        throws SQLException, NdexException {
	    Timestamp t = new Timestamp(System.currentTimeMillis());

	    lockFoldersForDelete(folderId, force);

	    if (!force) {
	        // Check if folder is empty
	        FileCount counts = getFolderChildCounts(folderId);
	        if (counts.getFolder() > 0 || counts.getNetwork() > 0 || counts.getShortcut() > 0) {
	            throw new SQLException("Folder is not empty. Use force=true to delete non-empty folders.");
	        }
	    }

	    // The folder tree this delete covers: the named folder, plus every live descendant folder at
	    // any depth when forcing. Resolve the affected network/shortcut ids up front, while the rows
	    // are still addressable, and return them so the caller can clear their Solr docs — the index
	    // lives outside this transaction and is not cleaned up by the statements below.
	    List<UUID> folderTree = new ArrayList<>();
	    folderTree.add(folderId);
	    if (force) {
	        folderTree.addAll(getDescendantFolders(folderId));
	        rejectIfTreeHoldsNetworksOfOtherOwners(folderId, folderTree);
	        rejectIfTreeHoldsProtectedNetworks(folderTree);
	    }
	    String placeholders = placeholdersFor(folderTree);
	    List<UUID> networkIds = force ? selectChildIdsIn("network", folderTree) : List.of();
	    List<UUID> shortcutIds = force ? selectChildIdsIn("shortcut", folderTree) : List.of();

	    if (permanent) {
	        // Whatever is already in the trash inside this tree was put there on its own and stays
	        // there. This applies without force as well: a folder counts as empty when it has no live
	        // children, but a trashed child can still point at it.
	        detachTrashedChildren(folderTree);

	        if (!networkIds.isEmpty()) {
	            // Rows that reference the networks about to be removed.
	            for (String dependents : new String[] {
	                    "DELETE FROM user_network_membership WHERE network_id IN (",
	                    "DELETE FROM cyweb_workspace_network WHERE network_id IN (" }) {
	                try (PreparedStatement pst = db.prepareStatement(dependents + placeholdersFor(networkIds) + ")")) {
	                    bindIds(pst, 1, networkIds);
	                    pst.executeUpdate();
	                }
	            }
	        }

	        // Delete folder permissions for all folders in the tree
	        String deleteFolderPermissionsSql = "DELETE FROM folder_permission WHERE folder_id IN (" + placeholders + ")";
	        try (PreparedStatement pst = db.prepareStatement(deleteFolderPermissionsSql)) {
	            bindIds(pst, 1, folderTree);
	            pst.executeUpdate();
	        }

	        if (force) {
	            // Delete all live networks in the folder tree
	            String deleteNetworksSql = "DELETE FROM network WHERE parent IN (" + placeholders + ") AND is_deleted = false";
	            try (PreparedStatement pst = db.prepareStatement(deleteNetworksSql)) {
	                bindIds(pst, 1, folderTree);
	                pst.executeUpdate();
	            }

	            // Delete all live shortcuts in the folder tree
	            String deleteShortcutsSql = "DELETE FROM shortcut WHERE parent IN (" + placeholders + ") AND is_deleted = false";
	            try (PreparedStatement pst = db.prepareStatement(deleteShortcutsSql)) {
	                bindIds(pst, 1, folderTree);
	                pst.executeUpdate();
	            }
	        }

	        // Delete the folder and, when forcing, all its subfolders — in one statement, so the
	        // parent links between them are checked only once they are all gone.
	        String deleteFoldersSql = "DELETE FROM folder WHERE \"UUID\" IN (" + placeholders + ")";
	        try (PreparedStatement pst = db.prepareStatement(deleteFoldersSql)) {
	            bindIds(pst, 1, folderTree);
	            pst.executeUpdate();
	        }
	    } else {
	        if (force) {
	            // Each statement claims only rows that are still live. A child already in the trash
	            // was deleted on its own: it keeps its own place in the bin and its own timestamp, and
	            // is left behind when this folder is restored.
	            //
	            // Members get no timestamp at all. They expire with the folder, whose trashed_at is the
	            // only one retention reads, and their modification_time is left as it is so that it
	            // still says when their content last changed once the folder is restored.

	            // Mark all networks as deleted
	            String markNetworksSql = "UPDATE network SET is_deleted = true " +
	                "WHERE parent IN (" + placeholders + ") AND is_deleted = false";
	            try (PreparedStatement pst = db.prepareStatement(markNetworksSql)) {
	                bindIds(pst, 1, folderTree);
	                pst.executeUpdate();
	            }

	            // Mark all shortcuts as deleted
	            String markShortcutsSql = "UPDATE shortcut SET is_deleted = true " +
	                "WHERE parent IN (" + placeholders + ") AND is_deleted = false";
	            try (PreparedStatement pst = db.prepareStatement(markShortcutsSql)) {
	                bindIds(pst, 1, folderTree);
	                pst.executeUpdate();
	            }

	            // Mark all child folders as deleted
	            String markFoldersSql = "UPDATE folder SET is_deleted = true " +
	                "WHERE parent IN (" + placeholders + ") AND is_deleted = false";
	            try (PreparedStatement pst = db.prepareStatement(markFoldersSql)) {
	                bindIds(pst, 1, folderTree);
	                pst.executeUpdate();
	            }
	        }
            // Mark the folder as deleted and show in Trash. trashed_at, not modification_time,
            // records when: trashing a folder does not change its content.
            String sqlStr = "UPDATE folder SET is_deleted = true, show_in_trash = true, trashed_at = ? WHERE \"UUID\"=?";
            try (PreparedStatement pst = db.prepareStatement(sqlStr)) {
                pst.setTimestamp(1, t);
                pst.setObject(2, folderId);
                pst.executeUpdate();
	        }
	    }

	    return new DeletedFileIds(folderTree, networkIds, shortcutIds);
	}
	
	@Override
	public void updateFolder(UUID folderId, String name, UUID parentId, UUID ownerId, String description) throws SQLException, JsonProcessingException, NdexException {
	    
		Timestamp t = new Timestamp(System.currentTimeMillis());
	    
	    StringBuilder sb = new StringBuilder("update folder set modification_time=?");
	    if (name != null) {
	        sb.append(", name=?");
	    }
	    // Treated like name and description: an omitted parent leaves the folder where it is. Writing
	    // it unconditionally meant a request that only changed the name also moved the folder to the
	    // root, silently revoking every grant its subtree inherited from its old parent.
	    if (parentId != null) {
	        sb.append(", parent=?");
	    }
	    if (description != null) {
	        sb.append(", description=?");
	    }
	    sb.append(" WHERE \"UUID\"=? AND is_deleted=false");
				
	    try (PreparedStatement pst = db.prepareStatement(sb.toString())) {
	        int idx = 1;
	        pst.setTimestamp(idx++, t);
	        if (name != null) {
	            pst.setString(idx++, name);
	        }
	        if (parentId != null) {
	        	pst.setObject(idx++, parentId);
	        }
	        if (description != null) {
	            pst.setString(idx++, description);
	        }
	        pst.setObject(idx++, folderId);
	        
	        int updated = pst.executeUpdate();
	        if (updated == 0) {
	            throw new NdexException(
	                "Failed to update folder. Folder " + folderId + " may not exist or is deleted."
	            );
	        }
	    }
	}
	
	@Override
	public VisibilityType moveItem(UUID itemId, FileType type, UUID ownerId, UUID targetFolder) throws SQLException {
	    // The table name is chosen here from the enum. Nothing from the request reaches the statement
	    // except as a parameter.
	    final String table;
	    final boolean stampsModificationTime;
	    switch (type) {
	        case FOLDER:
	            table = "folder";
	            stampsModificationTime = true;
	            break;
	        case SHORTCUT:
	            table = "shortcut";
	            stampsModificationTime = true;
	            break;
	        case NETWORK:
	            // As NetworkDAO.setNetworkFolder: moving a network does not change its modification time.
	            table = "network";
	            stampsModificationTime = false;
	            break;
	        default:
	            throw new IllegalArgumentException("Cannot move a file of type " + type);
	    }

	    // Ownership and "not in the trash" are conditions of the update itself, so there is no moment
	    // between a check and the write in which the item can change hands or be trashed.
	    String sql = "UPDATE " + table + " SET parent = ?"
	            + (stampsModificationTime ? ", modification_time = ?" : "")
	            + " WHERE \"UUID\" = ? AND owneruuid = ? AND is_deleted = false RETURNING visibility";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        int idx = 1;
	        if (targetFolder == null) {
	            // Unlike updateFolder, a null parent is written: it is the top level.
	            pst.setNull(idx++, java.sql.Types.OTHER);
	        } else {
	            pst.setObject(idx++, targetFolder);
	        }
	        if (stampsModificationTime) {
	            pst.setTimestamp(idx++, new Timestamp(System.currentTimeMillis()));
	        }
	        pst.setObject(idx++, itemId);
	        pst.setObject(idx++, ownerId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (!rs.next()) {
	                return null;
	            }
	            String visibility = rs.getString(1);
	            if (visibility == null) {
	                // Null is this method's answer for "not moved", so a row without a visibility must
	                // not be returned as one. The column is NOT NULL for folders and shortcuts; a
	                // network without one already fails NetworkDAO.getNetworkVisibility.
	                throw new SQLException("The " + table + " " + itemId + " has no visibility.");
	            }
	            return VisibilityType.valueOf(visibility);
	        }
	    }
	}

	@Override
	public FileCount getFolderChildCounts(UUID folderId) throws SQLException {
	    FileCount fc = new FileCount();

	    // Count sub-folders
	    String subfoldersSql = 
	        "SELECT COUNT(*) FROM folder WHERE parent=? AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(subfoldersSql)) {
	        pst.setObject(1, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (rs.next()) {
	                fc.setFolder(rs.getLong(1));
	            }
	        }
	    }

	    // Count networks
	    String subNetworksSql = 
	        "SELECT COUNT(*) FROM network WHERE parent=? AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(subNetworksSql)) {
	        pst.setObject(1, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (rs.next()) {
	                fc.setNetwork(rs.getLong(1));
	            }
	        }
	    }

	    // Count shortcuts
	    String subShortcutsSql = 
	        "SELECT COUNT(*) FROM shortcut WHERE parent=? AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(subShortcutsSql)) {
	        pst.setObject(1, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (rs.next()) {
	                fc.setShortcut(rs.getLong(1));
	            }
	        }
	    }

	    return fc;
	}

	@Override
	public FileCount getReadableFolderChildCounts(UUID folderId, UUID viewerUserId) throws SQLException {
	    ChildReadClauses clauses = readClausesFor(viewerUserId);
	    FileCount fc = new FileCount();
	    fc.setFolder(countReadableChildren("folder", "f", folderId, clauses.folder()));
	    fc.setNetwork(countReadableChildren("network", "n", folderId, clauses.network()));
	    fc.setShortcut(countReadableChildren("shortcut", "s", folderId, clauses.shortcut()));
	    return fc;
	}

	private long countReadableChildren(String table, String alias, UUID folderId, String readableClause)
	        throws SQLException {
	    String sql = "SELECT COUNT(*) FROM " + table + " " + alias
	        + " WHERE " + alias + ".parent=? AND " + alias + ".is_deleted=false"
	        + " AND (" + readableClause + ")";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (rs.next()) {
	                return rs.getLong(1);
	            }
	        }
	    }
	    return 0L;
	}

	/** Per-entity-type readable SQL predicates (aliases f/n/s) for a given viewer. */
	private record ChildReadClauses(String folder, String network, String shortcut) {}

	/**
	 * Builds all three child predicates from a <em>single</em> resolution of the viewer's granted
	 * folder set, so listing a folder costs one hierarchy query rather than one per candidate row.
	 * Shortcut readability delegates to the shortcut's target, never to its parent folder.
	 */
	private ChildReadClauses readClausesFor(UUID viewerUserId) throws SQLException {
	    Set<UUID> granted = permissionResolver.grantedFolderIds(viewerUserId, Permissions.READ);
	    return new ChildReadClauses(
	        permissionResolver.readableConditionSql(FileType.FOLDER, "f", viewerUserId, granted),
	        permissionResolver.readableConditionSql(FileType.NETWORK, "n", viewerUserId, granted),
	        permissionResolver.readableConditionSql(FileType.SHORTCUT, "s", viewerUserId, granted));
	}
	
	@Override
	public List<FileItemSummary> listItemsInFolder(UUID folderId, boolean compact, FileType type,
	        int start, int size) throws SQLException {
	    return listItemsInFolderOrHome(folderId, compact, false, type, null, start, size);
	}

	@Override
	public List<FileItemSummary> listReadableItemsInFolder(UUID folderId, boolean compact, FileType type,
	        UUID viewerUserId, int start, int size) throws SQLException {
	    return listItemsInFolderOrHome(folderId, compact, false, type, readClausesFor(viewerUserId), start, size);
	}

	/**
	 * Shortcut read predicate (alias {@code s}) for the key-accessible view: keep same-owner NETWORK
	 * shortcuts, so a validated folder key surfaces the shortcuts whose target networks it now unlocks
	 * (issue #133/#137). Must be self-contained: this same string is injected both into the listing
	 * query (which LEFT JOINs {@code network n}) and into countReadableChildren (a bare
	 * {@code SELECT COUNT(*) FROM shortcut s} with no network join), so it uses its own EXISTS subquery
	 * alias {@code tn} rather than relying on the listing's {@code n}. The same-owner guard mirrors the
	 * resolver's shortcut resolution.
	 */
	private static final String KEY_ACCESSIBLE_SHORTCUT_CLAUSE =
	        "s.target_type = 'NETWORK' AND EXISTS (SELECT 1 FROM network tn"
	        + " WHERE tn.\"UUID\" = s.target AND tn.owneruuid = s.owneruuid AND tn.is_deleted = false)";

	@Override
	public List<FileItemSummary> listItemsInFolderKeyFiltered(UUID folderId, boolean compact, FileType type,
	        int start, int size) throws SQLException {
	    // The key-accessible children of a folder whose access key validated. A validated folder key is
	    // valid for every folder/network descendant, and for same-owner NETWORK shortcuts whose target
	    // networks it now unlocks (issue #133/#137). Expressed as constant per-type clauses (no key
	    // inlined into SQL). Keeps results consistent with a direct network key fetch.
	    return listItemsInFolderOrHome(folderId, compact, false, type,
	            new ChildReadClauses("true", "true", KEY_ACCESSIBLE_SHORTCUT_CLAUSE), start, size);
	}

	@Override
	public FileCount getFolderChildCountsKeyFiltered(UUID folderId) throws SQLException {
	    // Same reduction as listItemsInFolderKeyFiltered: folders/networks counted, plus same-owner
	    // NETWORK shortcuts.
	    FileCount fc = new FileCount();
	    fc.setFolder(countReadableChildren("folder", "f", folderId, "true"));
	    fc.setNetwork(countReadableChildren("network", "n", folderId, "true"));
	    fc.setShortcut(countReadableChildren("shortcut", "s", folderId, KEY_ACCESSIBLE_SHORTCUT_CLAUSE));
	    return fc;
	}

	@Override
	public List<FileItemSummary> listRootItemsOfUser(UUID ownerId, boolean compact, FileType type,
	        int start, int size) throws SQLException {
	    return listItemsInFolderOrHome(ownerId, compact, true, type, null, start, size);
	}

	@Override
	public FileCount getRootChildCountsOfUser(UUID ownerId) throws SQLException {
	    FileCount fc = new FileCount();
	    fc.setFolder(countHomeChildren("folder", ownerId));
	    fc.setNetwork(countHomeChildren("network", ownerId));
	    fc.setShortcut(countHomeChildren("shortcut", ownerId));
	    return fc;
	}

	private long countHomeChildren(String table, UUID ownerId) throws SQLException {
	    if (!table.equals("folder") && !table.equals("network") && !table.equals("shortcut")) {
	        throw new IllegalArgumentException("Unexpected table name: " + table);
	    }
	    String sql = "SELECT COUNT(*) FROM " + table
	        + " WHERE owneruuid=? AND parent IS NULL AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, ownerId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (rs.next()) {
	                return rs.getLong(1);
	            }
	        }
	    }
	    return 0L;
	}

	/**
	 * The in-memory equivalent of the key query's ORDER BY, so an unbounded listing is exactly the
	 * concatenation of its pages.
	 *
	 * <p>The uuid tiebreaker compares the canonical lowercase text rather than the UUID object on
	 * purpose: Postgres orders {@code uuid} as 16 raw bytes (memcmp), while {@link UUID#compareTo}
	 * compares two SIGNED longs, so the two disagree for any uuid with the high bit set — roughly half
	 * of all variant-1 uuids. Using UUID.compareTo here would silently stop an unbounded listing from
	 * being the concatenation of its pages whenever modification_time ties.</p>
	 */
	private static final Comparator<FileItemSummary> LISTING_ORDER =
	        Comparator.comparing(FileItemSummary::getModificationTime,
	                             Comparator.nullsLast(Comparator.<Timestamp>reverseOrder()))
	                  .thenComparing(s -> s.getUuid().toString())
	                  .thenComparing(s -> s.getType().name());

	/** One row's identity in the total order produced by the key query. */
	private record ItemKey(UUID id, FileType type) {}

	/**
	 * Lists items in a folder or in the user's root directory, newest first.
	 *
	 * @param contextId UUID to use as the query anchor:
	 *                  - if {@code home} is {@code false}, this is a folder UUID.
	 *                  - if {@code home} is {@code true}, this is a user (owner) UUID.
	 * @param compact if true, return {@code compact}, if false {@code update} form of metadata
	 * @param home if true, return root-level (home) items for the given user
	 * @param type if not null, filter by type (network or folder)
	 * @param childReadClauses when non-null, its per-type readable predicate is AND-appended to each
	 *        child query so only children the caller may read are returned; when null, no per-child
	 *        filtering is applied (internal/home callers).
	 * @param start zero-based row offset into the total order; a negative value is clamped to 0
	 * @param size maximum rows to return; a non-positive value returns every matching row
	 * @return list of folders, networks, and shortcuts, ordered by modification time descending
	 * @throws SQLException if database access fails
	 */
	private List<FileItemSummary> listItemsInFolderOrHome(UUID contextId, boolean compact, boolean home,
	        FileType type, ChildReadClauses childReadClauses, int start, int size) throws SQLException {

	    if (start < 0) {
	        start = 0;
	    }

	    if (size <= 0) {
	        // Unbounded. Every pre-paging caller takes this path and needs all the rows anyway, so run the
	        // three child queries exactly as before and impose the order in memory. Routing it through the
	        // key query would add a round trip to fetch rows we are going to read regardless, and would
	        // break the invariant that this path issues folders, networks and shortcuts as three separate
	        // statements in that order — which TestPostgresFolderDAO's positional captures depend on.
	        List<FileItemSummary> results = new ArrayList<>();
	        if (type == null || type == FileType.FOLDER) {
	            appendFolderItems(results, contextId, compact, home, childReadClauses, null);
	        }
	        if (type == null || type == FileType.NETWORK) {
	            appendNetworkItems(results, contextId, compact, home, childReadClauses, null);
	        }
	        appendShortcutItems(results, contextId, compact, home, type, childReadClauses, null);
	        results.sort(LISTING_ORDER);
	        return start >= results.size()
	                ? new ArrayList<>()
	                : new ArrayList<>(results.subList(start, results.size()));
	    }

	    // Paged: one cheap statement picks the page's rows and their order, then only those rows are
	    // hydrated. The per-row is_shared recursive subqueries below are the expensive part of a listing,
	    // so keeping them out of the key query is what makes this pagination rather than truncation.
	    List<ItemKey> keys = listItemKeyPage(contextId, home, type, childReadClauses, start, size);
	    if (keys.isEmpty()) {
	        return new ArrayList<>();
	    }

	    List<UUID> folderIds = idsOfType(keys, FileType.FOLDER);
	    List<UUID> networkIds = idsOfType(keys, FileType.NETWORK);
	    List<UUID> shortcutIds = idsOfType(keys, FileType.SHORTCUT);

	    List<FileItemSummary> hydrated = new ArrayList<>(keys.size());
	    if (!folderIds.isEmpty()) {
	        appendFolderItems(hydrated, contextId, compact, home, childReadClauses, folderIds);
	    }
	    if (!networkIds.isEmpty()) {
	        appendNetworkItems(hydrated, contextId, compact, home, childReadClauses, networkIds);
	    }
	    if (!shortcutIds.isEmpty()) {
	        appendShortcutItems(hydrated, contextId, compact, home, type, childReadClauses, shortcutIds);
	    }

	    // Re-impose the key query's order: the hydration statements return their rows in whatever order
	    // the planner produced. A key with no hydrated row was deleted, moved or unshared between the two
	    // statements, which shortens the page rather than surfacing a row the caller may not see.
	    Map<UUID, FileItemSummary> byId = new HashMap<>(hydrated.size() * 2);
	    for (FileItemSummary s : hydrated) {
	        byId.put(s.getUuid(), s);
	    }
	    List<FileItemSummary> page = new ArrayList<>(keys.size());
	    for (ItemKey k : keys) {
	        FileItemSummary s = byId.get(k.id());
	        if (s != null) {
	            page.add(s);
	        }
	    }
	    return page;
	}

	private static List<UUID> idsOfType(List<ItemKey> keys, FileType type) {
	    List<UUID> ids = new ArrayList<>();
	    for (ItemKey k : keys) {
	        if (k.type() == type) {
	            ids.add(k.id());
	        }
	    }
	    return ids;
	}

	/**
	 * Binds a uuid array to one parameter. {@code = ANY(?)} rather than an {@code IN} list of
	 * placeholders keeps the statement text constant across page sizes, so the plan cache holds one
	 * entry instead of one per distinct id count.
	 */
	private void bindIdArray(PreparedStatement pst, int index, List<UUID> ids) throws SQLException {
	    pst.setArray(index, db.createArrayOf("uuid", ids.toArray(new UUID[0])));
	}

	/**
	 * The page's rows and their order, as one cheap statement: a UNION ALL over the three child tables
	 * selecting nothing but the identity and sort key, so Postgres can serve it with a bounded top-N
	 * sort. The WHERE of each arm — scope predicate, is_deleted, read clause, target_type — is built
	 * exactly as the corresponding detail query builds it, so the page is drawn from the same row set
	 * the caller would have seen unpaged.
	 */
	private List<ItemKey> listItemKeyPage(UUID contextId, boolean home, FileType type,
	        ChildReadClauses childReadClauses, int start, int size) throws SQLException {

	    List<String> arms = new ArrayList<>(3);
	    // Parallel to the '?'s as they are written, drained by one loop below. Hand-numbering the
	    // indexes would be a standing trap: contextId appears once per arm, and the arms present depend
	    // on `type`.
	    List<Object> binds = new ArrayList<>(5);

	    // The ndex_user join is an INNER join in the detail queries and the schema's owner FKs are NOT
	    // VALID, so a row with a missing owner is dropped there today. Keeping the join here keeps both
	    // statements agreeing on the row set.
	    if (type == null || type == FileType.FOLDER) {
	        StringBuilder a = new StringBuilder(
	                "SELECT f.\"UUID\" AS id, 'FOLDER'::text AS item_type, f.modification_time AS mtime"
	                + " FROM folder f JOIN ndex_user u ON f.owneruuid = u.\"UUID\" WHERE ");
	        a.append(home ? "f.owneruuid=? AND f.parent IS NULL" : "f.parent=?");
	        a.append(" AND f.is_deleted=false");
	        binds.add(contextId);
	        if (childReadClauses != null) {
	            a.append(" AND (").append(childReadClauses.folder()).append(")");
	        }
	        arms.add(a.toString());
	    }

	    if (type == null || type == FileType.NETWORK) {
	        StringBuilder a = new StringBuilder(
	                "SELECT n.\"UUID\" AS id, 'NETWORK'::text AS item_type, n.modification_time AS mtime"
	                + " FROM network n JOIN ndex_user u ON n.owneruuid = u.\"UUID\" WHERE ");
	        a.append(home ? "n.owneruuid=? AND n.parent IS NULL" : "n.parent=?");
	        a.append(" AND n.is_deleted=false");
	        binds.add(contextId);
	        if (childReadClauses != null) {
	            a.append(" AND (").append(childReadClauses.network()).append(")");
	        }
	        arms.add(a.toString());
	    }

	    // Deliberately not guarded by a type check, mirroring the detail path: `type` names the type of
	    // thing the caller wants to see, and a shortcut TO a network is a way of seeing a network, so
	    // type=NETWORK yields networks plus network-targeted shortcuts. type=SHORTCUT is the one value
	    // that asks for shortcuts themselves, so it constrains nothing about the target.
	    {
	        StringBuilder a = new StringBuilder(
	                "SELECT s.\"UUID\" AS id, 'SHORTCUT'::text AS item_type, s.modification_time AS mtime"
	                + " FROM shortcut s JOIN ndex_user u ON s.owneruuid = u.\"UUID\" WHERE ");
	        a.append(home ? "s.owneruuid=? AND s.parent IS NULL" : "s.parent=?");
	        a.append(" AND s.is_deleted=false");
	        binds.add(contextId);
	        if (type != null && type != FileType.SHORTCUT) {
	            a.append(" AND s.target_type=?");
	            binds.add(type.toString());
	        }
	        if (childReadClauses != null) {
	            a.append(" AND (").append(childReadClauses.shortcut()).append(")");
	        }
	        arms.add(a.toString());
	    }

	    // The ::text casts are load-bearing: an untyped literal is `unknown`, and type resolution across
	    // UNION arms errors when it cannot unify. The id tiebreaker makes the order total even when
	    // modification_time ties — a bulk import stamps many rows from one now() — without which
	    // LIMIT/OFFSET over a tied block can repeat or skip rows between pages.
	    String sql = "SELECT k.id, k.item_type FROM ( " + String.join(" UNION ALL ", arms) + " ) k"
	            + " ORDER BY k.mtime DESC NULLS LAST, k.id, k.item_type LIMIT ? OFFSET ?";
	    binds.add(Integer.valueOf(size));
	    binds.add(Integer.valueOf(start));

	    List<ItemKey> keys = new ArrayList<>();
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        for (int i = 0; i < binds.size(); i++) {
	            pst.setObject(i + 1, binds.get(i));
	        }
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                keys.add(new ItemKey((UUID) rs.getObject("id"),
	                        FileType.valueOf(rs.getString("item_type"))));
	            }
	        }
	    }
	    return keys;
	}

	/**
	 * Appends this folder's (or home root's) subfolders to {@code results}.
	 *
	 * @param restrictToIds when non-null, additionally narrows to these ids. The scope predicate is kept
	 *        rather than replaced so the row set stays a subset of the unrestricted one: a row moved out
	 *        of the folder between the key query and this one must not come back.
	 */
	private void appendFolderItems(List<FileItemSummary> results, UUID contextId, boolean compact,
	        boolean home, ChildReadClauses childReadClauses, List<UUID> restrictToIds) throws SQLException {
	        StringBuilder folderSql = new StringBuilder();
        folderSql.append("SELECT f.\"UUID\", f.name, f.modification_time, f.updated_by");
        if (compact) {
            folderSql.append(", f.description, f.visibility, f.creation_time");
        }
        folderSql.append(", f.owneruuid AS owner_id, u.user_name AS owner_name");
        // is_shared reflects EFFECTIVE sharing: a grant on any ancestor exposes this folder too, so a
        // direct-row check would show an inherited-shared folder as private and give its owner no
        // signal that it is exposed.
        folderSql.append(", EXISTS ( WITH RECURSIVE chain AS ("
                + "   SELECT f2.\"UUID\" AS fid, f2.parent FROM folder f2 WHERE f2.\"UUID\" = f.\"UUID\""
                + "   UNION"
                + "   SELECT pf.\"UUID\", pf.parent FROM folder pf JOIN chain c ON pf.\"UUID\" = c.parent"
                + "    WHERE pf.is_deleted = false )"
                + " SELECT 1 FROM chain JOIN folder_permission fp ON fp.folder_id = chain.fid"
                + "  WHERE fp.user_id <> f.owneruuid LIMIT 1 ) AS is_shared ");
        folderSql.append("FROM folder f JOIN ndex_user u ON f.owneruuid = u.\"UUID\" WHERE ");
	        folderSql.append(home ? "f.owneruuid=? AND f.parent IS NULL" : "f.parent=?");
	        folderSql.append(" AND f.is_deleted=false");
	        if (childReadClauses != null) {
	            folderSql.append(" AND (").append(childReadClauses.folder()).append(")");
	        }
	        if (restrictToIds != null) {
	            folderSql.append(" AND f.\"UUID\" = ANY(?)");
	        }
	        try (PreparedStatement pst = db.prepareStatement(folderSql.toString())) {
	            pst.setObject(1, contextId);
	            if (restrictToIds != null) {
	                bindIdArray(pst, 2, restrictToIds);
	            }
	            try (ResultSet rs = pst.executeQuery()) {
	                while (rs.next()) {
	                    Map<String, Object> attr = null;
	                    if (compact) {
                        attr = new HashMap<>();
                        attr.put("description", rs.getString("description"));
                        // FileItemSummary has no creationTime field in any released ndex-object-model,
                        // so it rides in attributes. Folder listings are the replacement for the removed
                        // GET /v3/files/folders, which did carry it. See issue #163.
                        attr.put("creationTime", rs.getTimestamp("creation_time"));
                    }
                    FileItemSummary summary = new FileItemSummary(
                        (UUID) rs.getObject("UUID"), FileType.FOLDER,
                        rs.getString("name"), rs.getTimestamp("modification_time"), rs.getString("updated_by"),
                        attr);
                    summary.setOwnerId((UUID) rs.getObject("owner_id"));
                    summary.setOwner(rs.getString("owner_name"));
                    if (compact) {
                        summary.setVisibility(rs.getString("visibility"));
                    }
                    summary.setIsShared(rs.getBoolean("is_shared"));
                    results.add(summary);
	                }
	            }
	        }
	}

	/** Networks. See {@link #appendFolderItems} for {@code restrictToIds}. */
	private void appendNetworkItems(List<FileItemSummary> results, UUID contextId, boolean compact,
	        boolean home, ChildReadClauses childReadClauses, List<UUID> restrictToIds) throws SQLException {
	        StringBuilder networkSql = new StringBuilder();
        networkSql.append("SELECT n.\"UUID\", n.name, n.modification_time, n.updated_by, ");
        networkSql.append("n.readonly, n.error, n.warnings, n.iscomplete, n.is_validated, n.ndexdoi, n.certified");
        if (compact) {
            networkSql.append(", n.description, n.edgecount, n.visibility");
        }
        networkSql.append(", n.owneruuid AS owner_id, u.user_name AS owner_name");
        // is_shared reflects EFFECTIVE sharing: a direct membership row OR a grant anywhere on the
        // network's ancestor folder chain. Without the second arm, a network sitting in a shared folder
        // reports as private to its owner while collaborators can read and edit it.
        networkSql.append(", ( EXISTS (SELECT 1 FROM user_network_membership nm"
                + "   WHERE nm.network_id = n.\"UUID\" AND nm.user_id <> n.owneruuid LIMIT 1)"
                + " OR EXISTS ( WITH RECURSIVE chain AS ("
                + "     SELECT f2.\"UUID\" AS fid, f2.parent FROM folder f2"
                + "      WHERE f2.\"UUID\" = n.parent AND f2.is_deleted = false"
                + "     UNION"
                + "     SELECT pf.\"UUID\", pf.parent FROM folder pf JOIN chain c ON pf.\"UUID\" = c.parent"
                + "      WHERE pf.is_deleted = false )"
                + "   SELECT 1 FROM chain JOIN folder_permission fp ON fp.folder_id = chain.fid"
                + "    WHERE fp.user_id <> n.owneruuid LIMIT 1 ) ) AS is_shared ");
        networkSql.append("FROM network n JOIN ndex_user u ON n.owneruuid = u.\"UUID\" WHERE ");
	        networkSql.append(home ? "n.owneruuid=? AND n.parent IS NULL" : "n.parent=?");
	        networkSql.append(" AND n.is_deleted=false");
	        if (childReadClauses != null) {
	            networkSql.append(" AND (").append(childReadClauses.network()).append(")");
	        }
	        if (restrictToIds != null) {
	            networkSql.append(" AND n.\"UUID\" = ANY(?)");
	        }
	        try (PreparedStatement pst = db.prepareStatement(networkSql.toString())) {
	            pst.setObject(1, contextId);
	            if (restrictToIds != null) {
	                bindIdArray(pst, 2, restrictToIds);
	            }
	            try (ResultSet rs = pst.executeQuery()) {
	                while (rs.next()) {
	                    Map<String, Object> attr = null;
	                    if (compact) {
	                        attr = new HashMap<>();
	                        attr.put("description", rs.getString("description"));
	                    }

	                    Boolean isReadOnly = null;
	                    boolean readOnlyValue = rs.getBoolean("readonly");
	                    if (!rs.wasNull()) {
	                        isReadOnly = readOnlyValue;
	                    }

	                    String errorMessage = rs.getString("error");

	                    List<String> warnings = null;
	                    Array warningsArray = rs.getArray("warnings");
	                    if (warningsArray != null) {
	                        try {
	                            warnings = Arrays.asList((String[]) warningsArray.getArray());
	                        } finally {
	                            warningsArray.free();
	                        }
	                    }

	                    Boolean isCompleted = null;
	                    boolean completedValue = rs.getBoolean("iscomplete");
	                    if (!rs.wasNull()) {
	                        isCompleted = completedValue;
	                    }

                    FileItemSummary summary = new FileItemSummary(
                        (UUID) rs.getObject("UUID"), FileType.NETWORK,
                        rs.getString("name"), rs.getTimestamp("modification_time"), rs.getString("updated_by"), attr,
                        isReadOnly, errorMessage, warnings, isCompleted);
                    summary.setOwnerId((UUID) rs.getObject("owner_id"));
                    summary.setOwner(rs.getString("owner_name"));
                    if (compact) {
                        summary.setEdges((Integer) rs.getObject("edgecount"));
                        summary.setVisibility(rs.getString("visibility"));
                    }
	                    summary.setIsShared(rs.getBoolean("is_shared"));
	                    boolean isValidValue = rs.getBoolean("is_validated");
	                    if (!rs.wasNull()) {
	                        summary.setIsValid(isValidValue);
	                    } else {
	                        summary.setIsValid(null);
	                    }
	                    summary.setDoi(rs.getString("ndexdoi"));
	                    // A network with a DOI that is not yet certified is "pre-certified": its
	                    // reference can still be added, which certifies it. Callers cannot tell that
	                    // apart from the DOI alone, since a DOI may be minted before certification.
	                    // Always present for networks: the column is DEFAULT false and is never
	                    // written null, so a plain read matches what the summary and search
	                    // endpoints already emit. Folders and shortcuts never set it at all.
	                    summary.setIsCertified(rs.getBoolean("certified"));
	                    results.add(summary);
	                }
	            }
	        }
	}

	/**
	 * Shortcuts. Unlike the folder and network queries this one has no type guard: {@code type} filters
	 * the shortcut's TARGET instead, so a NETWORK listing includes network-targeted shortcuts.
	 * See {@link #appendFolderItems} for {@code restrictToIds}.
	 */
	private void appendShortcutItems(List<FileItemSummary> results, UUID contextId, boolean compact,
	        boolean home, FileType type, ChildReadClauses childReadClauses, List<UUID> restrictToIds)
	        throws SQLException {
    String sql = "SELECT s.\"UUID\", s.name, s.modification_time, s.updated_by, s.visibility, s.owneruuid AS owner_id, u.user_name AS owner_name, "
        + "s.target_type, s.target, f.is_deleted AS target_folder_deleted, n.is_deleted AS target_network_deleted, "
        + "n.edgecount AS network_edgecount "
        + "FROM shortcut s "
        + "JOIN ndex_user u ON s.owneruuid = u.\"UUID\" "
        + "LEFT JOIN folder f ON s.target_type = 'FOLDER' AND s.target = f.\"UUID\" "
        + "LEFT JOIN network n ON s.target_type = 'NETWORK' AND s.target = n.\"UUID\" "
        + "WHERE "
	        + (home ? "s.owneruuid=? AND s.parent IS NULL" : "s.parent=?")
	        + " AND s.is_deleted=false";
	    // A SHORTCUT filter asks for shortcuts themselves, so it must not constrain target_type -- no
	    // shortcut targets a shortcut, and filtering on that matched nothing at all.
	    boolean filterOnTarget = type != null && type != FileType.SHORTCUT;
	    if (filterOnTarget) {
	        sql += " AND s.target_type=?";
	    }
	    if (childReadClauses != null) {
	        sql += " AND (" + childReadClauses.shortcut() + ")";
	    }
	    if (restrictToIds != null) {
	        sql += " AND s.\"UUID\" = ANY(?)";
	    }
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, contextId);
	        int idIndex = 2;
	        if (filterOnTarget) {
	            pst.setString(2, type.toString());
	            idIndex = 3;
	        }
	        if (restrictToIds != null) {
	            bindIdArray(pst, idIndex, restrictToIds);
	        }
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                Map<String, Object> attr = null;
	                Integer edgecount = null;
	                if (compact) {
	                    attr = new HashMap<>();
	                    String targetType = rs.getString("target_type");
	                    UUID targetId = (UUID) rs.getObject("target");
	                    attr.put("target_type", targetType);
	                    attr.put("target", targetId);

	                    ShortcutTargetStatus targetStatus = ShortcutTargetStatus.DELETED;
	                    if (targetId != null && targetType != null) {
	                        if ("FOLDER".equals(targetType)) {
	                            Boolean deleted = (Boolean) rs.getObject("target_folder_deleted");
	                            if (deleted != null) {
	                                targetStatus = deleted ? ShortcutTargetStatus.IN_TRASH : ShortcutTargetStatus.ACTIVE;
	                            }
	                        } else if ("NETWORK".equals(targetType)) {
	                            Boolean deleted = (Boolean) rs.getObject("target_network_deleted");
	                            if (deleted != null) {
	                                targetStatus = deleted ? ShortcutTargetStatus.IN_TRASH : ShortcutTargetStatus.ACTIVE;
	                            }
	                            edgecount = (Integer) rs.getObject("network_edgecount");
	                        }
	                    }
	                    attr.put("target_status", targetStatus.toString());
	                }
                FileItemSummary summary = new FileItemSummary(
                    (UUID) rs.getObject("UUID"), FileType.SHORTCUT,
                    rs.getString("name"), rs.getTimestamp("modification_time"), rs.getString("updated_by"),
                    attr);
                summary.setVisibility(rs.getString("visibility"));
                summary.setOwnerId((UUID) rs.getObject("owner_id"));
                summary.setOwner(rs.getString("owner_name"));
                if (edgecount != null) {
                    summary.setEdges(edgecount);
                }
	                results.add(summary);
	            }
	        }
	    }
	}
	
	@Override
	public List<NdexFolder> listFoldersOfUser(UUID ownerId, int limit) throws SQLException {
	    return listFoldersOfUser(ownerId, limit, true);
	}

	@Override
	public List<NdexFolder> listFoldersOfUser(UUID ownerId, int limit, boolean includeNested) throws SQLException {
	    List<NdexFolder> result = new ArrayList<>();

	    // includeNested=false narrows to the home root, the same scope listItemsInFolderOrHome and
	    // countHomeChildren use. The predicate is a fragment of the one statement rather than a second
	    // SELECT so the column list and ordering cannot drift apart between the two scopes.
	    String sql = "SELECT \"UUID\", name, parent, creation_time, modification_time, is_deleted, description, visibility " +
	                 " FROM folder " +
	                 " WHERE owneruuid=?" +
	                 (includeNested ? "" : " AND parent IS NULL") +
	                 " AND is_deleted=false " +
	                 " ORDER BY name " +
	                 " LIMIT ?";

	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, ownerId);
	        pst.setInt(2, limit);

	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                NdexFolder f = new NdexFolder();
	                f.setExternalId((UUID) rs.getObject("UUID"));
	                f.setName(rs.getString("name"));
	                f.setParent((UUID) rs.getObject("parent"));
	                f.setCreationTime(rs.getTimestamp("creation_time"));
	                f.setModificationTime(rs.getTimestamp("modification_time"));
	                f.setIsDeleted(rs.getBoolean("is_deleted"));
					f.setDescription(rs.getString("description"));
					String visibility = rs.getString("visibility");
					if (visibility != null)
						f.setVisibility(VisibilityType.valueOf(visibility));

	                result.add(f);
	            }
	        }
	    }

	    return result;
	}
	
	/**
	 * Adds new or updates a permission row. 
	 * @return 
	 */
	/**
	 * Records the grant on <em>this folder only</em>.
	 *
	 * <p>Permissions are no longer copied down to descendant folders and networks. Inheritance is
	 * resolved live at read time by {@link org.ndexbio.common.models.dao.FilePermissionResolver}, which
	 * walks the folder ancestry, so a single row here covers the whole subtree — including objects
	 * created or moved in after the grant, which a copy-down could never reach (issue #165).</p>
	 */
	@Override
	public NdexObjectUpdateStatus setFolderPermission(UUID folderId, UUID userId, Permissions permission) throws SQLException, NdexException {
	    String sql =
	        "INSERT INTO folder_permission (folder_id, user_id, permission) VALUES (?, ?, ?) " +
	        "ON CONFLICT (folder_id, user_id) DO UPDATE SET permission = EXCLUDED.permission";

	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, folderId);
	        pst.setObject(2, userId);
	        pst.setString(3, permission.toString());
	        pst.executeUpdate();
	    }

	    Timestamp t = new Timestamp(System.currentTimeMillis());
	    NdexObjectUpdateStatus result = new NdexObjectUpdateStatus();
	    result.setModificationTime(t);
	    return result;
	}

	/**
	 * Revokes the grant on <em>this folder only</em>.
	 *
	 * <p>The subtree is deliberately untouched. Because inheritance is resolved live, deleting this one
	 * row withdraws access from the whole subtree immediately. The previous cascade also deleted
	 * {@code user_network_membership} rows for every network beneath the folder, which destroyed direct
	 * per-network grants a user had been given independently of the folder — revoking a folder share
	 * silently revoked unrelated network shares.</p>
	 */
	@Override
	public void removeFolderPermission(UUID folderId, UUID userId) throws SQLException {
	    String sql = "DELETE FROM folder_permission WHERE folder_id = ? AND user_id = ?";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, folderId);
	        pst.setObject(2, userId);
	        pst.executeUpdate();
	    }
	}
	
	/**
	 * Locks every folder a delete covers, before the delete reads anything about what they hold: the
	 * named folder, plus its live descendants when forcing.
	 *
	 * <p>A request that puts an item into a folder locks that folder's row in the transaction that
	 * writes the item (see {@code FolderPlacementLock}). Without a lock here the two
	 * can interleave: this delete decides the folder is empty, or collects the items to delete with
	 * it, and the other request then commits one more item into a folder that is about to be marked
	 * deleted. With it, whichever comes second waits for the first and then sees what it did.</p>
	 *
	 * <p>Rows are locked in id order so that two overlapping deletes cannot lock each other out.</p>
	 *
	 * <p>When forcing, the statement is repeated until a pass finds no folder that an earlier pass
	 * had not already locked. One pass is not enough: it finds the subtree as it was when the
	 * statement began, and then waits for any request that was adding a subfolder to it. That
	 * subfolder is committed by the time the wait ends, was not in the pass, and is therefore part of
	 * this delete but not locked. A later pass sees it.</p>
	 *
	 * <p>The passes are compared by which folders they found, not by how many; please keep it that
	 * way. The subtree can lose a folder as well as gain one. A folder whose own row is not locked
	 * yet can still be moved out, because a move writes that row and not its parent's. So a pass that
	 * finds as many folders as the one before can have found different ones, and a folder that is new
	 * to it may have been given a subfolder while the pass waited for its row. Comparing counts ended
	 * the repetition there and left that subfolder unlocked.</p>
	 *
	 * <p>The last pass finds only folders this transaction had locked before the pass began, so it
	 * waited for nothing. Nothing can be created in a locked folder or moved into it: the request
	 * doing so locks the folder first (see {@code FolderPlacementLock}), and the foreign key on
	 * {@code folder.parent} waits for this lock as well. The subtree that pass found is therefore
	 * complete and stays so until the commit. Every other pass locks at least one more folder, so
	 * the repetition ends once no request is adding one.</p>
	 *
	 * <p>A folder that was moved out while a pass waited is still locked by that pass, and stays
	 * locked until the commit. That only makes later requests on it wait.</p>
	 */
	private void lockFoldersForDelete(UUID folderId, boolean force) throws SQLException {
	    // "for update" is in lower case on purpose; please keep it. These statements lock rows and
	    // write nothing. The tests of the trash-bin rules (PR #232) tell a write by an upper-case
	    // UPDATE or DELETE in the SQL, so an upper-case FOR UPDATE here is counted as one and two of
	    // them fail once the two branches are merged.
	    String sql = force
	        ? "WITH RECURSIVE tree AS ("
	          + "  SELECT \"UUID\" FROM folder WHERE \"UUID\" = ?"
	          + "  UNION"
	          + "  SELECT c.\"UUID\" FROM folder c JOIN tree t ON c.parent = t.\"UUID\" WHERE c.is_deleted = false"
	          + ") SELECT f.\"UUID\" FROM folder f WHERE f.\"UUID\" IN (SELECT \"UUID\" FROM tree)"
	          + " ORDER BY f.\"UUID\" for update of f"
	        : "SELECT \"UUID\" FROM folder WHERE \"UUID\" = ? for update";
	    Set<UUID> locked = new HashSet<>(lockRows(sql, folderId));
	    boolean foundMore = force;
	    while (foundMore) {
	        foundMore = locked.addAll(lockRows(sql, folderId));
	    }
	}

	/** Runs a row-locking query for its locks and returns the ids of the folders it locked. */
	private List<UUID> lockRows(String sql, UUID folderId) throws SQLException {
	    List<UUID> rows = new ArrayList<>();
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, folderId);
	        // execute() and not executeQuery(): the rows are read again by the statements that follow,
	        // and are wanted here only for which folders they are.
	        if (pst.execute()) {
	            try (ResultSet rs = pst.getResultSet()) {
	                while (rs != null && rs.next()) {
	                    rows.add((UUID) rs.getObject(1));
	                }
	            }
	        }
	    }
	    return rows;
	}

	@Override
	public Permissions getEffectivePermission(UUID folderId, UUID userId) throws SQLException {
	    return permissionResolver.effectiveFolderPermission(folderId, userId);
	}

	@Override
	public boolean lockFolderIfWritable(UUID folderId, UUID userId) throws SQLException {
	    return FolderPlacementLock.lockIfWritable(db, permissionResolver, folderId, userId);
	}

	@Override
	public Map<String, String> getFolderPermissions(UUID folderId) throws SQLException {
	    Map<String, String> permissionsMap = new HashMap<>();
	    String sql = "SELECT user_id, permission FROM folder_permission WHERE folder_id=?";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                permissionsMap.put(
	                    rs.getObject("user_id").toString(),
	                    rs.getString("permission")
	                );
	            }
	        }
	    }
	    return permissionsMap;
	}

	@Override
	public String getFolderAccessKey(UUID folderId) throws SQLException, ObjectNotFoundException {
        String sql = "SELECT access_key, access_key_is_on FROM folder WHERE \"UUID\"=? AND is_deleted=false";
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            pst.setObject(1, folderId);
            try (ResultSet rs = pst.executeQuery()) {
                if (!rs.next()) {
                    throw new ObjectNotFoundException("Folder", folderId);
                }
                String key = rs.getString("access_key");
                boolean keyIsOn = rs.getBoolean("access_key_is_on");
                return keyIsOn ? key : null;
            }
        }
	}
	
	@Override
	public String enableFolderAccessKey(UUID folderId) throws SQLException, NdexException {
	    String oldKey = null;
	    boolean keyIsOn = false;

	    String selectSql = "SELECT access_key, access_key_is_on FROM folder WHERE \"UUID\"=? AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(selectSql)) {
	        pst.setObject(1, folderId);
	        try (ResultSet rs = pst.executeQuery()) {
	            if (!rs.next()) {
	                throw new NdexException("Folder " + folderId + " not found or is deleted.");
	            }
	            oldKey = rs.getString("access_key");
	            keyIsOn = rs.getBoolean("access_key_is_on");
	        }
	    }

	    if (keyIsOn && oldKey != null && !oldKey.isEmpty()) {
	        // Already shared, just return existing key
	        return oldKey;
	    }

	    // If we need to generate a new key:
	    if (oldKey == null || oldKey.isEmpty()) {
	        oldKey = generateRandomKey();
	    }

	    String updateSql = "UPDATE folder SET access_key=?, access_key_is_on=true WHERE \"UUID\"=?";
	    try (PreparedStatement pst = db.prepareStatement(updateSql)) {
	        pst.setString(1, oldKey);
	        pst.setObject(2, folderId);
	        pst.executeUpdate();
	    }

	    return oldKey;
	}

	@Override
	public void disableFolderAccessKey(UUID folderId) throws SQLException, NdexException {
	    String sql = "UPDATE folder SET access_key_is_on=false WHERE \"UUID\"=? AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, folderId);
	        int updated = pst.executeUpdate();
	        if (updated == 0) {
	            throw new NdexException("Folder " + folderId + " not found or is deleted.");
	        }
	    }
	}

	@Override
	public void transferFolder(UUID folderId, UUID newOwnerId) throws SQLException, NdexException {
	    String sql = "UPDATE folder SET owneruuid=? WHERE \"UUID\"=? AND is_deleted=false";
	    try (PreparedStatement pst = db.prepareStatement(sql)) {
	        pst.setObject(1, newOwnerId);
	        pst.setObject(2, folderId);
	        int updated = pst.executeUpdate();
	        if (updated == 0) {
	            throw new NdexException("Folder " + folderId + " not found, or is deleted.");
	        }
	    }
	}

	private String generateRandomKey() {
	    // TODO: decide how the key should look, now it is 16 random bytes
	    byte[] randomBytes = new byte[16];
	    new SecureRandom().nextBytes(randomBytes);
	    return DatatypeConverter.printHexBinary(randomBytes).toLowerCase();
	}
    
    /**
     * Everything shared directly with one user, as one row set in one order. Each arm keeps the
     * predicate and the projection the two listings it replaces had, so the rows are unchanged; the
     * folder arm pads the network-only columns with typed NULLs.
     *
     * <p>The casts are load-bearing. An untyped NULL is {@code unknown}, and type resolution across
     * UNION arms errors when it cannot unify; {@code folder_permission.permission} is a varchar while
     * {@code user_network_membership.permission_type} is an enum, and those do not unify either.</p>
     *
     * <p>The order is the folder listing's ({@link #listItemKeyPage}): newest first, then id, then
     * type. The id makes it total even when modification_time ties, without which LIMIT/OFFSET over a
     * tied block can repeat or skip rows between pages.</p>
     */
    private static final String SHARED_ITEMS_SQL =
            "SELECT k.* FROM ( "
            + "SELECT f.\"UUID\" AS id, 'FOLDER'::text AS item_type, f.modification_time AS mtime,"
            + " f.name::text AS name, f.updated_by::text AS updated_by, f.description::text AS description,"
            + " f.owneruuid AS owner_id, u.user_name::text AS owner_name, fp.permission::text AS permission,"
            + " NULL::integer AS edgecount, NULL::text AS visibility, NULL::boolean AS readonly,"
            + " NULL::text AS error, NULL::text[] AS warnings, NULL::boolean AS iscomplete,"
            + " NULL::boolean AS is_validated, NULL::text AS ndexdoi, NULL::boolean AS certified"
            + " FROM folder_permission fp"
            + " JOIN folder f ON f.\"UUID\" = fp.folder_id"
            + " JOIN ndex_user u ON f.owneruuid = u.\"UUID\""
            + " WHERE fp.user_id=? AND f.owneruuid<>? AND f.is_deleted=false"
            + " UNION ALL "
            + "SELECT n.\"UUID\", 'NETWORK'::text, n.modification_time,"
            + " n.name::text, n.updated_by::text, n.description::text,"
            + " n.owneruuid, n.owner::text, nm.permission_type::text,"
            + " n.edgecount, n.visibility::text, n.readonly,"
            + " n.error::text, n.warnings, n.iscomplete,"
            + " n.is_validated, n.ndexdoi::text, n.certified"
            + " FROM user_network_membership nm"
            + " JOIN network n ON n.\"UUID\" = nm.network_id"
            + " WHERE nm.user_id=? AND n.owneruuid<>? AND n.is_deleted=false"
            + " ) k ORDER BY k.mtime DESC NULLS LAST, k.id, k.item_type";

    /**
     * The folders and networks shared directly with {@code userId} by someone else, newest first.
     *
     * <p>One statement, for the paged and the unbounded call alike, so the order is written once and
     * a page is cut from the same snapshot its rows are read from. The folder listing needs a second
     * statement because its rows carry recursive is_shared subqueries that must stay out of the sort;
     * these rows carry nothing of the kind.</p>
     *
     * @param start zero-based row offset into the total order; a negative value is clamped to 0
     * @param size maximum rows to return; a non-positive value returns every matching row
     */
    @Override
    public List<FileItemSummary> listSharedItems(UUID userId, int start, int size) throws SQLException {
        if (start < 0) {
            start = 0;
        }

        String sql = SHARED_ITEMS_SQL;
        if (size > 0) {
            sql += " LIMIT ? OFFSET ?";
        } else if (start > 0) {
            sql += " OFFSET ?";
        }

        List<FileItemSummary> result = new ArrayList<>();
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            int i = 1;
            // user_id and owneruuid of the folder arm, then of the network arm.
            pst.setObject(i++, userId);
            pst.setObject(i++, userId);
            pst.setObject(i++, userId);
            pst.setObject(i++, userId);
            if (size > 0) {
                pst.setInt(i++, size);
                pst.setInt(i++, start);
            } else if (start > 0) {
                pst.setInt(i++, start);
            }
            try (ResultSet rs = pst.executeQuery()) {
                while (rs.next()) {
                    result.add(sharedItemFrom(rs));
                }
            }
        }
        return result;
    }

    /**
     * One row of {@link #SHARED_ITEMS_SQL}. The network-only fields are read for a network row only:
     * on a folder row they are NULL, and {@code getBoolean} turns a NULL into false, which would
     * report every shared folder as not read-only, not complete and not certified instead of leaving
     * those fields out.
     */
    private static FileItemSummary sharedItemFrom(ResultSet rs) throws SQLException {
        FileType type = FileType.valueOf(rs.getString("item_type"));

        FileItemSummary item = new FileItemSummary();
        item.setUuid((UUID) rs.getObject("id"));
        item.setType(type);
        item.setName(rs.getString("name"));
        item.setModificationTime(rs.getTimestamp("mtime"));
        item.setUpdatedBy(rs.getString("updated_by"));
        item.setOwnerId((UUID) rs.getObject("owner_id"));
        item.setOwner(rs.getString("owner_name"));
        item.setPermission(rs.getString("permission"));

        Map<String, Object> attr = new HashMap<>();
        attr.put("description", rs.getString("description"));
        item.setAttributes(attr);

        if (type == FileType.NETWORK) {
            item.setIsReadOnly(rs.getBoolean("readonly"));
            item.setErrorMessage(rs.getString("error"));
            Array warningsArray = rs.getArray("warnings");
            if (warningsArray != null) {
                try {
                    item.setWarnings(Arrays.asList((String[]) warningsArray.getArray()));
                } finally {
                    warningsArray.free();
                }
            }
            item.setIsCompleted(rs.getBoolean("iscomplete"));
            item.setIsValid(rs.getBoolean("is_validated"));
            item.setDoi(rs.getString("ndexdoi"));
            item.setIsCertified(rs.getBoolean("certified"));
            item.setEdges((Integer) rs.getObject("edgecount"));
            item.setVisibility(rs.getString("visibility"));
        }
        return item;
    }
    
    public List<FileItemSummary> listFoldersSharedBySpecificUser(UUID userId, UUID ownerId, boolean compact) throws SQLException {
        String sql = "SELECT DISTINCT f.\"UUID\", f.name, f.modification_time, f.updated_by, f.description " +
                "FROM folder f " +
                "LEFT JOIN folder_permission fp ON f.\"UUID\" = fp.folder_id AND fp.user_id = ? " +
                "WHERE f.owneruuid = ? " +
                "  AND f.parent IS NULL " +
                "  AND f.is_deleted = false " +
                "  AND (f.visibility = 'PUBLIC' OR fp.user_id IS NOT NULL)";

	   List<FileItemSummary> result = new ArrayList<>();
	   try (PreparedStatement pst = db.prepareStatement(sql)) {
	       pst.setObject(1, userId);
	       pst.setObject(2, ownerId);
	       try (ResultSet rs = pst.executeQuery()) {
	           while (rs.next()) {
					Map<String, Object> attr = null;
					if (compact) {
						attr = new HashMap<>();
						attr.put("description", rs.getString(5));
					}
	               result.add(new FileItemSummary(
	                   (UUID) rs.getObject(1), FileType.FOLDER,
	                   rs.getString(2), rs.getTimestamp(3), rs.getString(4),
	                   attr
	               ));
	           }
	       }
	   }
	   return result;
	}
    
    @Override
    public void setFolderVisibility(UUID folderId, VisibilityType visibility) throws SQLException, NdexException {
        String sql = "UPDATE folder SET visibility = ? WHERE \"UUID\" = ? AND is_deleted = false";
        try (PreparedStatement pst = db.prepareStatement(sql)) {
            pst.setString(1, visibility.toString());
            pst.setObject(2, folderId);
            int updated = pst.executeUpdate();
            if (updated != 1) {
                throw new NdexException("Failed to update visibility for folder " + folderId);
            }
        }
    }
	@Override
	public VisibilityType getFolderVisibility(UUID folderId) throws SQLException, NdexException {
		String sql = "SELECT visibility FROM folder WHERE \"UUID\" = ? AND is_deleted = false";
		try (PreparedStatement pst = db.prepareStatement(sql)) {
			pst.setObject(1, folderId);
			try (ResultSet rs = pst.executeQuery()) {
				if (rs.next()) {
					return VisibilityType.valueOf(rs.getString("visibility"));
				}
				throw new NdexException("Folder not found: " + folderId);
			}
		}
	}

	@Override
	public boolean isDescendantOf(UUID folderId, UUID potentialDescendantId) throws SQLException {
		// Use a recursive CTE to check if potentialDescendantId is a descendant of folderId
		String sql = "WITH RECURSIVE folder_tree AS (" +
			"  SELECT \"UUID\", parent FROM folder WHERE \"UUID\" = ? AND is_deleted = false " +
			"  UNION ALL " +
			"  SELECT f.\"UUID\", f.parent FROM folder f " +
			"  JOIN folder_tree ft ON f.parent = ft.\"UUID\" " +
			"  WHERE f.is_deleted = false" +
			") SELECT 1 FROM folder_tree WHERE \"UUID\" = ? LIMIT 1";
		
		try (PreparedStatement pst = db.prepareStatement(sql)) {
			pst.setObject(1, folderId);
			pst.setObject(2, potentialDescendantId);
			try (ResultSet rs = pst.executeQuery()) {
				return rs.next(); // Returns true if potentialDescendantId is found in the tree
			}
		}
	}
	
	public List<FileItemSummary> listPublicRootItemsOfUser(UUID ownerId, boolean compact) throws SQLException {
		return listPublicRootItemsOfUser(ownerId, compact, null);
	}
	
	public List<FileItemSummary> listPublicRootItemsOfUser(UUID ownerId, boolean compact, FileType fileType) throws SQLException {
	    List<FileItemSummary> result = new ArrayList<>();

	    final String baseCols = "\"UUID\", name, modification_time, updated_by";

	    // Folders
		if (fileType == null || fileType == FileType.FOLDER) {
    String sqlFolders = "SELECT " + baseCols + (compact ? ", description, visibility" : "") + " FROM folder " +
                        "WHERE owneruuid = ? AND parent IS NULL AND visibility = 'PUBLIC' AND is_deleted = false";
    try (PreparedStatement pst = db.prepareStatement(sqlFolders)) {
        pst.setObject(1, ownerId);
        try (ResultSet rs = pst.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> attr = null;
                if (compact) {
                    attr = new HashMap<>();
                    attr.put("description", rs.getString("description"));
                }
                FileItemSummary summary = new FileItemSummary(
                    (UUID) rs.getObject("UUID"), FileType.FOLDER,
                    rs.getString("name"), rs.getTimestamp("modification_time"), rs.getString("updated_by"),
                    attr);
                if (compact) {
                    summary.setVisibility(rs.getString("visibility"));
                }
                result.add(summary);
            }
        }
    }
		}

	    // Networks
		if (fileType == null || fileType == FileType.NETWORK) {
	    String sqlNetworks = "SELECT " + baseCols
	            + ", readonly, error, warnings, iscomplete, is_validated, ndexdoi, certified"
	            + (compact ? ", description, edgecount, visibility" : "")
	            + " FROM network WHERE owneruuid = ? AND parent IS NULL AND visibility = 'PUBLIC' AND is_deleted = false";
	    try (PreparedStatement pst = db.prepareStatement(sqlNetworks)) {
	        pst.setObject(1, ownerId);
	        try (ResultSet rs = pst.executeQuery()) {
	            while (rs.next()) {
	                Map<String, Object> attr = null;
	                if (compact) {
	                    attr = new HashMap<>();
	                    attr.put("description", rs.getString("description"));
	                }

	                boolean isReadOnly = rs.getBoolean("readonly");

	                String errorMessage = rs.getString("error");

	                List<String> warnings = null;
	                Array warningsArray = rs.getArray("warnings");
	                if (warningsArray != null) {
	                    try {
	                        warnings = Arrays.asList((String[]) warningsArray.getArray());
	                    } finally {
	                        warningsArray.free();
	                    }
	                }

	                boolean isCompleted = rs.getBoolean("iscomplete");
	                boolean isValidValue = rs.getBoolean("is_validated");
	                boolean isValidNull = rs.wasNull();
	                String doi = rs.getString("ndexdoi");

	                FileItemSummary summary = new FileItemSummary(
	                    (UUID) rs.getObject("UUID"), FileType.NETWORK,
	                    rs.getString("name"), rs.getTimestamp("modification_time"), rs.getString("updated_by"), attr,
	                    isReadOnly, errorMessage, warnings, isCompleted);
	                if (compact) {
	                    summary.setEdges((Integer) rs.getObject("edgecount"));
	                    summary.setVisibility(rs.getString("visibility"));
	                }
	                if (!isValidNull) {
	                    summary.setIsValid(isValidValue);
	                }
	                summary.setDoi(doi);
	                summary.setIsCertified(rs.getBoolean("certified"));
	                result.add(summary);
	            }
	        }
	    }
		}

	    // Shortcuts
		if (fileType == null || fileType == FileType.SHORTCUT) {
    String sqlShortcuts = "SELECT " + baseCols + ", target_type, target, visibility FROM shortcut " +
                          "WHERE owneruuid = ? AND parent IS NULL AND is_deleted = false";
    try (PreparedStatement pst = db.prepareStatement(sqlShortcuts)) {
        pst.setObject(1, ownerId);
        try (ResultSet rs = pst.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> attr = null;
                if (compact) {
                    attr = new HashMap<>();
                    String targetType = rs.getString("target_type");
                    UUID targetId = (UUID) rs.getObject("target");
                    attr.put("target_type", targetType);
                    attr.put("target", targetId);

                    // check deletion status
                    ShortcutTargetStatus targetStatus = ShortcutTargetStatus.DELETED;
                    if (targetId != null && targetType != null) {
                        String checkTargetSql = "SELECT is_deleted FROM " +
                                                ("FOLDER".equals(targetType) ? "folder" : "network") +
                                                " WHERE \"UUID\"=?";
                        try (PreparedStatement checkPst = db.prepareStatement(checkTargetSql)) {
                            checkPst.setObject(1, targetId);
                            try (ResultSet checkRs = checkPst.executeQuery()) {
                                if (checkRs.next()) {
                                    targetStatus = checkRs.getBoolean(1) ? ShortcutTargetStatus.IN_TRASH : ShortcutTargetStatus.ACTIVE;
                                }
                            }
                        }
                    }
                    attr.put("target_status", targetStatus.toString());
                }
                FileItemSummary summary = new FileItemSummary(
                    (UUID) rs.getObject(1), FileType.SHORTCUT,
                    rs.getString(2), rs.getTimestamp(3), rs.getString(4),
                    attr);
                summary.setVisibility(rs.getString("visibility"));
                result.add(summary);
            }
        }
    }	
		}

	    return result;
	}

}
