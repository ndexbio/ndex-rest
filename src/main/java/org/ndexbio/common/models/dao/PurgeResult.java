package org.ndexbio.common.models.dao;

import java.util.ArrayList;
import java.util.List;

/**
 * What a permanent delete from the trash did, so the caller can finish the work that lives outside
 * the database transaction.
 *
 * @param purged   rows physically removed. Their search documents must be cleared and, for networks,
 *                 their data directories deleted.
 * @param released networks that sat in a purged folder but belong to someone other than the folder's
 *                 owner. They are never deleted on another user's say-so: they go back to their own
 *                 owner's home as live networks, and need re-indexing. Only folders trashed before
 *                 the forced delete started refusing other people's networks can produce any.
 */
public record PurgeResult(DeletedFileIds purged, List<RestoredFile> released) {

	public PurgeResult {
		released = List.copyOf(released);
	}

	public static PurgeResult empty() {
		return new PurgeResult(DeletedFileIds.empty(), List.of());
	}

	public boolean isEmpty() {
		return purged.isEmpty() && released.isEmpty();
	}

	/** Combines the outcome of purging several trash roots into one. */
	public static PurgeResult merge(List<PurgeResult> results) {
		List<java.util.UUID> folders = new ArrayList<>();
		List<java.util.UUID> networks = new ArrayList<>();
		List<java.util.UUID> shortcuts = new ArrayList<>();
		List<RestoredFile> released = new ArrayList<>();
		for (PurgeResult r : results) {
			folders.addAll(r.purged().folders());
			networks.addAll(r.purged().networks());
			shortcuts.addAll(r.purged().shortcuts());
			released.addAll(r.released());
		}
		return new PurgeResult(new DeletedFileIds(folders, networks, shortcuts), released);
	}
}
