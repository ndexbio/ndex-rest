package org.ndexbio.common.models.dao;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.TrashRestoreRequest;

/**
 * The trash bin.
 *
 * <p>A <b>trash root</b> is an item a user deleted directly: {@code is_deleted = true} and
 * {@code show_in_trash = true}. Forcing the delete of a folder also marks everything live beneath it
 * {@code is_deleted = true}, leaving {@code show_in_trash = false}; those rows are the root's
 * <b>members</b>. The bin lists, restores and purges roots only, and a root always takes its members
 * with it.</p>
 *
 * <p>A root records when it was trashed in {@code trashed_at}. Trashing and restoring never write
 * {@code modification_time}, on a root or on its members: neither changes an item's content, so an
 * item that has been through the trash still says when it was last modified.</p>
 *
 * <p>Every operation acts on the caller's own roots. An id that is not a trash root owned by the
 * caller is reported as not found, whatever the reason — it does not exist, it is live, it is a
 * member of somebody's root, or it belongs to another user.</p>
 */
public interface TrashDAO extends AutoCloseable {

	void commit() throws SQLException;

	/**
	 * The trash roots owned by {@code ownerId}. Each summary carries both when the item was last
	 * modified ({@code modificationTime}) and when it was trashed ({@code trashedAt}).
	 */
	List<FileItemSummary> listTrashedItemsOfUser(UUID ownerId) throws SQLException;

	/**
	 * Restores trash roots, each together with its members.
	 *
	 * <p>Every id is validated before anything is changed, so a request naming even one id that is not
	 * a trash root owned by {@code userId} restores nothing.</p>
	 *
	 * @return every file brought back, members included, so the caller can re-index each of them
	 * @throws ObjectNotFoundException when an id is not a trash root owned by {@code userId}
	 */
	List<RestoredFile> restoreTrashedItems(UUID userId, TrashRestoreRequest request)
			throws SQLException, NdexException;

	/**
	 * Physically removes every trash root owned by {@code ownerId}, each with its members. Rows that
	 * are soft-deleted without being in the bin — networks deleted through the v2 API — are left
	 * alone.
	 */
	PurgeResult permanentlyDeleteAllTrashedItemsOfUser(UUID ownerId) throws SQLException;

	/**
	 * Physically removes one trash root owned by {@code ownerId}, with its members.
	 *
	 * @throws ObjectNotFoundException when {@code itemId} is not a trash root of that type owned by
	 *                                 {@code ownerId}
	 */
	PurgeResult permanentlyDeleteTrashedItem(UUID itemId, FileType type, UUID ownerId)
			throws SQLException, NdexException;

	/**
	 * The type of the trash root with this id, or null when {@code itemId} is not a trash root owned
	 * by {@code ownerId}.
	 */
	FileType getTrashRootType(UUID itemId, UUID ownerId) throws SQLException;

	// ── retention ────────────────────────────────────────────────────────────────────────────────
	//
	// Retention permanently deletes trash roots that have been in the bin longer than the configured
	// window, whoever owns them. A root's time in the bin is read from its trashed_at, which is set
	// when the root is trashed, cleared when it is restored, and written by nothing else — so a root
	// is never deleted before it has spent the whole window in the bin.

	/**
	 * Claims the right to run the retention sweep, for as long as this DAO's transaction stays open.
	 * The claim ends by itself when the transaction commits, rolls back, or its connection is closed,
	 * so a sweep that dies cannot leave it held.
	 *
	 * @return false when another sweep holds it — on this server or any other sharing the database
	 */
	boolean tryLockRetentionSweep() throws SQLException;

	/** How many trash roots, of any owner, were trashed before {@code trashedBefore}. */
	long countExpiredTrashRoots(Timestamp trashedBefore) throws SQLException;

	/** The trash roots, of any owner, trashed before {@code trashedBefore}; oldest first. */
	List<TrashRoot> listExpiredTrashRoots(Timestamp trashedBefore, int limit) throws SQLException;

	/**
	 * Physically removes one expired trash root with its members, on behalf of its owner.
	 *
	 * <p>The root is locked and checked again first, because time has passed since it was listed:
	 * its owner may have restored or purged it in the meantime, or restored it and trashed it again
	 * just now. Any of those leaves it no longer an expired root, and it is left alone.</p>
	 *
	 * @return what was removed, or null when the root is no longer an expired trash root
	 */
	PurgeResult purgeExpiredTrashRoot(TrashRoot root, Timestamp trashedBefore) throws SQLException;

}
