package org.ndexbio.common.models.dao.postgresql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.model.object.Permissions;

/**
 * Establishes, inside the transaction that is about to put an item into a folder, that the folder is
 * still live and that the caller may still write into it (issue #235).
 *
 * <p>The services check this before they start, with {@code FolderWriteGuard}. That check runs on its
 * own connection and is an answer at one moment. A request that does anything else between that check
 * and the write of the parent has to ask again as part of the write, and hold the answer until it
 * commits. That is what this does.</p>
 *
 * <p>It has to come before the first write of the transaction; see
 * {@code NetworkDAO.lockFolderIfWritable} for the lock order this keeps.</p>
 */
final class FolderPlacementLock {

	private FolderPlacementLock() {
	}

	/**
	 * Locks the live row of {@code folderId} until the transaction on {@code db} ends, and reports
	 * whether {@code userId} may write into the folder: by owning it, or by WRITE granted on it or on
	 * a folder above it.
	 *
	 * <p>A null folder is the top level of the user's own account: nothing to lock, always
	 * writable.</p>
	 *
	 * @return false if the folder does not exist, is in the trash, or the user may not write into it.
	 *         Nothing stays locked in the first two cases.
	 */
	static boolean lockIfWritable(Connection db, FilePermissionResolver resolver, UUID folderId, UUID userId)
			throws SQLException {
		if (folderId == null)
			return true;

		// FOR SHARE conflicts with the FOR UPDATE that deleteFolder takes on every folder it covers,
		// and with the update that marks the folder deleted. If a delete got there first this waits
		// for it, and then finds no live row: under READ COMMITTED the condition is evaluated again
		// on the row as the delete left it. If this gets there first, the delete waits for the
		// commit and then sees the item.
		try (PreparedStatement pst = db.prepareStatement(
				"SELECT 1 FROM folder WHERE \"UUID\" = ? AND is_deleted = false FOR SHARE")) {
			pst.setObject(1, folderId);
			try (ResultSet rs = pst.executeQuery()) {
				if (!rs.next())
					return false;
			}
		}
		// The owner resolves to WRITE as well, so this one answer covers both arms of the rule.
		return Permissions.WRITE == resolver.effectiveFolderPermission(folderId, userId);
	}
}
