package org.ndexbio.common.models.dao;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;

public interface FolderDAO extends AutoCloseable {

	@Override
	void close() throws SQLException;
	
	void commit() throws SQLException;
	
	NdexObjectUpdateStatus createFolder(final UUID folderUUID, final UUID ownerId, final UUID parentUUID, final String name, final String description) throws SQLException;
	
	boolean isReadable(UUID folderID, UUID userId) throws SQLException, ObjectNotFoundException;
	
	boolean accessKeyIsValid(UUID folderId, String accessKey) throws SQLException;
	
	NdexFolder getFolder(UUID folderId, UUID userId, String accessKey) throws SQLException, ObjectNotFoundException, UnauthorizedOperationException, JsonParseException, JsonMappingException, IOException;
	
	boolean isFolderOwner(UUID folderId, UUID ownerId) throws SQLException;
	
	/**
	 * Deletes a folder, optionally cascading over its whole subtree.
	 *
	 * <p>Only live rows are part of the delete. Anything inside the folder that is already in the
	 * trash was put there on its own: a soft delete leaves it untouched, and a permanent delete moves
	 * it to its owner's home, where it stays trashed.</p>
	 *
	 * @param force     when true, delete the folder even if it has children, cascading to every
	 *                  live descendant folder, network and shortcut at any depth; when false a
	 *                  non-empty folder is rejected with {@link SQLException}
	 * @param permanent when true the rows are physically removed; when false they are marked
	 *                  {@code is_deleted=true} and the named folder also gets {@code show_in_trash=true}
	 *                  and its {@code trashed_at}. A soft delete writes no {@code modification_time}.
	 * @return the ids actually affected, grouped by type, so the caller can clear their Solr docs
	 *         and, after a permanent delete, remove the networks' data directories. The named folder
	 *         is always included in {@code folders()}; descendants appear only when {@code force} is
	 *         true.
	 * @throws ForbiddenOperationException when {@code force} is true and the folder tree holds a live
	 *         network owned by someone other than the folder's owner. Shortcuts and subfolders owned
	 *         by others do not block the delete.
	 */
	DeletedFileIds deleteFolder(UUID folderId, boolean force, boolean permanent) throws SQLException, NdexException;
	
	void updateFolder(UUID folderId, String name, UUID parentId, UUID ownerId, String description) throws SQLException, JsonProcessingException, NdexException;

	/**
	 * Moves one live item that {@code ownerId} owns into {@code targetFolder}, or to the top level of
	 * the owner's account when {@code targetFolder} is null (issue #234). Folders, shortcuts and
	 * networks are all moved through this DAO so that a request naming several of them writes them
	 * in one transaction.
	 *
	 * <p>Unlike {@link #updateFolder}, a null parent is written: here it is the destination, not a
	 * field the request left out.</p>
	 *
	 * <p>It checks nothing about the destination. The caller must have called
	 * {@link #lockFolderIfWritable} first, in this transaction, and for a folder must have ruled out
	 * with {@link #isDescendantOf} that the destination is the folder itself or inside it.</p>
	 *
	 * <p>A folder or shortcut gets a new modification time and a network does not, which is what
	 * {@code updateFolder}, {@code ShortcutDAO.updateShortcut} and {@code NetworkDAO.setNetworkFolder}
	 * do, so an item is left the same whichever route moved it.</p>
	 *
	 * @return the item's visibility, which the caller needs to re-index it, or null if nothing was
	 *         moved: {@code ownerId} owns no live item of that type with that id. That is one answer
	 *         for an id that is not in use, an item in the trash, an item of another type and an item
	 *         that belongs to someone else, so it does not reveal which.
	 */
	VisibilityType moveItem(UUID itemId, FileType type, UUID ownerId, UUID targetFolder) throws SQLException;
	
	FileCount getFolderChildCounts(UUID folderId) throws SQLException;

	/**
	 * Like {@link #getFolderChildCounts(UUID)} but counts only children the given viewer may read.
	 * @param viewerUserId the accessing user, or {@code null} for an anonymous caller
	 */
	FileCount getReadableFolderChildCounts(UUID folderId, UUID viewerUserId) throws SQLException;

	/**
	 * Like {@link #getFolderChildCounts(UUID)} but for a request that provided a valid access key for
	 * this folder: counts the children the key validates (folders + networks, plus same-owner NETWORK
	 * shortcuts whose target networks the key now unlocks — issue #133/#137).
	 */
	FileCount getFolderChildCountsKeyFiltered(UUID folderId) throws SQLException;

	/**
	 * The immediate children of a folder, newest first.
	 *
	 * <p>Ordering is {@code modification_time} descending with nulls last, tie-broken by uuid then type,
	 * so the concatenation of consecutive pages equals one unbounded listing.</p>
	 *
	 * @param start zero-based row offset into that total order; a negative value is clamped to 0
	 * @param size maximum rows to return. A non-positive value means UNBOUNDED — every matching row is
	 *        returned, which is what the no-paging overload requests.
	 */
	List<FileItemSummary> listItemsInFolder(UUID folderId, boolean compact, FileType type,
			int start, int size) throws SQLException;

	/** Every immediate child, unbounded. */
	default List<FileItemSummary> listItemsInFolder(UUID folderId, boolean compact, FileType type)
			throws SQLException {
		return listItemsInFolder(folderId, compact, type, 0, -1);
	}

	/**
	 * Like {@link #listItemsInFolder(UUID, boolean, FileType, int, int)} but returns only the immediate
	 * children the given viewer may read (PUBLIC/UNLISTED, plus items they own or are shared on).
	 * @param viewerUserId the accessing user, or {@code null} for an anonymous caller
	 * @param start zero-based row offset; a negative value is clamped to 0
	 * @param size maximum rows to return; a non-positive value returns every matching row
	 */
	List<FileItemSummary> listReadableItemsInFolder(UUID folderId, boolean compact, FileType type,
			UUID viewerUserId, int start, int size) throws SQLException;

	/** Every readable immediate child, unbounded. */
	default List<FileItemSummary> listReadableItemsInFolder(UUID folderId, boolean compact, FileType type,
			UUID viewerUserId) throws SQLException {
		return listReadableItemsInFolder(folderId, compact, type, viewerUserId, 0, -1);
	}

	/**
	 * Like {@link #listItemsInFolder(UUID, boolean, FileType, int, int)} but for a request that provided
	 * a valid access key for this folder: returns the immediate children the key validates (folders +
	 * networks, plus same-owner NETWORK shortcuts whose target networks the key now unlocks — issue
	 * #133/#137).
	 * @param start zero-based row offset; a negative value is clamped to 0
	 * @param size maximum rows to return; a non-positive value returns every matching row
	 */
	List<FileItemSummary> listItemsInFolderKeyFiltered(UUID folderId, boolean compact, FileType type,
			int start, int size) throws SQLException;

	/** Every key-accessible immediate child, unbounded. */
	default List<FileItemSummary> listItemsInFolderKeyFiltered(UUID folderId, boolean compact,
			FileType type) throws SQLException {
		return listItemsInFolderKeyFiltered(folderId, compact, type, 0, -1);
	}

	/**
	 * The root-level (home directory) items owned by the given user, newest first.
	 * @param start zero-based row offset; a negative value is clamped to 0
	 * @param size maximum rows to return; a non-positive value returns every matching row
	 */
	List<FileItemSummary> listRootItemsOfUser(UUID ownerId, boolean compact, FileType type,
			int start, int size) throws SQLException;

	/** Every root-level item, unbounded. */
	default List<FileItemSummary> listRootItemsOfUser(UUID ownerId, boolean compact, FileType type)
			throws SQLException {
		return listRootItemsOfUser(ownerId, compact, type, 0, -1);
	}

	/**
	 * Counts the root-level (home directory) items owned by the given user — folders, networks,
	 * and shortcuts whose parent is NULL. Mirrors {@link #listRootItemsOfUser}.
	 */
	FileCount getRootChildCountsOfUser(UUID ownerId) throws SQLException;
	
	/** Every folder this user owns, at any depth. Equivalent to {@code listFoldersOfUser(ownerId, limit, true)}. */
	List<NdexFolder> listFoldersOfUser(UUID ownerId, int limit) throws SQLException;

	/**
	 * The folders this user owns, ordered by name.
	 *
	 * @param includeNested when false, only home-root folders (parent IS NULL) are returned, matching
	 *        the "home" scope {@link #listRootItemsOfUser} and {@link #getRootChildCountsOfUser} use.
	 */
	List<NdexFolder> listFoldersOfUser(UUID ownerId, int limit, boolean includeNested) throws SQLException;
	
	NdexObjectUpdateStatus setFolderPermission(UUID folderId, UUID userId, Permissions permission) throws SQLException, NdexException;
	
	void removeFolderPermission(UUID folderId, UUID userId) throws SQLException;
	
	Map<String, String> getFolderPermissions(UUID folderId) throws SQLException;

	/**
	 * The permission {@code userId} effectively holds on {@code folderId}, or null for none.
	 *
	 * <p>Unlike {@link #getFolderPermissions(UUID)}, which returns only rows stored directly on the
	 * folder, this accounts for ownership and for permissions inherited from ancestor folders. Callers
	 * deciding whether a user may write into a folder must use this — a direct-row check reports "no
	 * access" for a user whose write permission comes from a parent.</p>
	 */
	Permissions getEffectivePermission(UUID folderId, UUID userId) throws SQLException;

	/**
	 * As {@code NetworkDAO.lockFolderIfWritable}: establishes in this DAO's transaction that
	 * {@code userId} may write into the live folder {@code folderId} and locks its row until the
	 * transaction ends. Call it before the first write. A null folder is the top level and is
	 * always writable.
	 */
	boolean lockFolderIfWritable(UUID folderId, UUID userId) throws SQLException;

	String getFolderAccessKey(UUID folderId) throws SQLException, ObjectNotFoundException;

	String enableFolderAccessKey(UUID folderId) throws SQLException, NdexException;
	
	void disableFolderAccessKey(UUID folderId) throws SQLException, NdexException;
	
	void transferFolder(UUID folderId, UUID newOwnerId) throws SQLException, NdexException;
	
	/**
	 * The folders and networks shared directly with {@code userId} by someone else — "shared with me" —
	 * newest first, tie-broken by id and then type, which is the order of the folder listings.
	 *
	 * <p>Both types come from one ordered statement, so a page is a window on one list. Listing them
	 * separately and appending the results leaves nothing to page over.</p>
	 *
	 * @param start zero-based row offset; a negative value is clamped to 0
	 * @param size maximum rows to return; a non-positive value returns every matching row
	 */
	List<FileItemSummary> listSharedItems(UUID userId, int start, int size) throws SQLException;
	
	List<FileItemSummary> listFoldersSharedBySpecificUser(UUID userId, UUID ownerId, boolean compact) throws SQLException;
	
	void setFolderVisibility(UUID folderId, VisibilityType visibility) throws SQLException, NdexException;
	VisibilityType getFolderVisibility(UUID folderId) throws SQLException, NdexException;


	boolean isDescendantOf(UUID folderId, UUID potentialDescendantId) throws SQLException;
	
	List<FileItemSummary> listPublicRootItemsOfUser(UUID ownerId, boolean compact) throws SQLException;
	
	List<FileItemSummary> listPublicRootItemsOfUser(UUID ownerId, boolean compact, FileType fileType) throws SQLException;
	List<NdexFolder> getFoldersByIds(List<UUID> folderIds) throws SQLException;
}
