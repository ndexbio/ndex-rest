package org.ndexbio.common.models.dao;

import java.util.UUID;

import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.network.VisibilityType;

/**
 * One file a trash operation brought back to life, carrying what a re-index needs.
 *
 * <p>Trashing a folder removes the search documents of everything trashed along with it, so a restore
 * has to rebuild one for <em>every</em> member of the group, not only for the item the user named.
 * The owner travels with each entry because a group can hold shortcuts and subfolders that belong to
 * collaborators, and the folder and shortcut documents record their owner's name.</p>
 *
 * <p>Purely internal: never serialized to a client.</p>
 */
public record RestoredFile(UUID id, FileType type, UUID ownerId, String ownerName, VisibilityType visibility) {
}
