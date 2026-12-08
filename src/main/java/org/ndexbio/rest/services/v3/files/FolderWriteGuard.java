package org.ndexbio.rest.services.v3.files;

import java.sql.SQLException;
import java.util.UUID;

import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.rest.Configuration;

/**
 * The one check for putting an item into a folder (issue #235).
 *
 * <p><b>The rule.</b> To create, move or copy anything into a folder, the caller must own that folder
 * or hold WRITE on it, granted on the folder itself or inherited from a folder above it. A null folder
 * is the top level of the caller's own account and needs no check. A folder that does not exist or is
 * in the trash is refused the same way as one the caller cannot write to, so the answer does not
 * reveal whether an id is in use.</p>
 *
 * <p>This says nothing about the item being placed. Taking an item out of where it is needs ownership
 * of the item, and each route checks that itself.</p>
 *
 * <p><b>Every route that sets a parent folder must call this.</b> Before it existed each route carried
 * its own copy of the check and they had drifted apart: the shortcut routes checked nothing, the
 * folder routes ignored inherited grants, and copying a network accepted only the folder's owner.
 * It sits outside the service base class because the copy handlers are not services.</p>
 *
 * <p><b>It is about where an item is going, not where it is.</b> A request that names the folder the
 * item is already in is not a placement, and must not be refused because the caller has since lost
 * WRITE there: the routes that update an item call this only when the parent actually changes.</p>
 *
 * <p><b>It is a check at one moment, on its own connection.</b> It answers early, before a request
 * stores or copies anything. It does not hold: the folder can be moved to the trash, or the caller's
 * access withdrawn, before the parent is written. So every route also establishes the answer again
 * in the transaction that writes the parent, with {@code lockFolderIfWritable} on the DAO it writes
 * through, as the first statement of that transaction.</p>
 */
public final class FolderWriteGuard {

	public static final String DENIED_MESSAGE = "User doesn't have write access to the target folder.";

	private FolderWriteGuard() {
	}

	/**
	 * Opens a folder DAO for the check. Use the other overload when one is already open.
	 *
	 * @param folderId the folder the item is going into, or null for the top level
	 * @throws UnauthorizedOperationException if the caller may not write into the folder
	 */
	public static void requireWritable(UUID folderId, UUID userId)
			throws SQLException, UnauthorizedOperationException {
		if (folderId == null)
			return;

		try (FolderDAO dao = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
			requireWritable(dao, folderId, userId);
		}
	}

	/**
	 * @param folderId the folder the item is going into, or null for the top level
	 * @throws UnauthorizedOperationException if the caller may not write into the folder
	 */
	public static void requireWritable(FolderDAO dao, UUID folderId, UUID userId)
			throws SQLException, UnauthorizedOperationException {
		if (!isWritable(dao, folderId, userId))
			throw denied();
	}

	/**
	 * The refusal itself, for a route whose writing transaction found the folder gone or closed to
	 * the caller ({@code lockFolderIfWritable} on the DAOs) after this guard had let the request in.
	 */
	public static UnauthorizedOperationException denied() {
		return new UnauthorizedOperationException(DENIED_MESSAGE);
	}

	/**
	 * The same rule as a yes or no, for a route that has somewhere else to put the item when the
	 * answer is no. Opens a folder DAO for the check.
	 *
	 * @param folderId the folder the item would go into, or null for the top level
	 */
	public static boolean isWritable(UUID folderId, UUID userId) throws SQLException {
		if (folderId == null)
			return true;

		try (FolderDAO dao = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
			return isWritable(dao, folderId, userId);
		}
	}

	/**
	 * @param folderId the folder the item would go into, or null for the top level
	 */
	public static boolean isWritable(FolderDAO dao, UUID folderId, UUID userId) throws SQLException {
		if (folderId == null)
			return true;

		// Effective, not direct: a grant on any folder above this one counts.
		return dao.isFolderOwner(folderId, userId)
				|| Permissions.WRITE == dao.getEffectivePermission(folderId, userId);
	}
}
