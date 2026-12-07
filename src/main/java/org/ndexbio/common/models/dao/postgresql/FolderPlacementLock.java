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
 * and the write of the parent has to ask again as part of the write. That is what this does.</p>
 *
 * <p><b>The two halves of the answer are not held the same way, on purpose.</b> That the folder is
 * live is held until the commit: its row is locked, and a delete waits for that lock. So is who owns
 * the folder, which is on the same row. That the caller holds WRITE is the answer at the moment
 * this is called, and is not held. A grant can be removed or lowered after this returns, or a folder
 * above this one moved out from under the grant, and the request still places its item when it
 * commits.</p>
 *
 * <p>That is left as it is because the result is one the rules already allow. It is what the request
 * would have left by finishing a moment before the change, and items stay where they are when access
 * is withdrawn. A live item in a trashed folder is different: no order of requests may produce it,
 * which is why the folder is locked. Holding the permission too would mean locking the grant rows and
 * every folder above this one for as long as the request runs, so that renaming any of them waits for
 * a network copy to regenerate its files, or making every change of permission wait for the requests
 * writing below the folder. Both add waiting and new lock orders. This was raised in the review of
 * PR #237 and decided then; the specification records it under "Not covered".</p>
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
