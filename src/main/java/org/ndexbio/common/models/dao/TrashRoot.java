package org.ndexbio.common.models.dao;

import java.util.UUID;

import org.ndexbio.model.object.FileType;

/**
 * A trash root: an item its owner deleted directly, as opposed to one that went to the trash along
 * with a folder. The retention sweep works through these one at a time.
 *
 * <p>Purely internal: never serialized to a client.</p>
 */
public record TrashRoot(UUID id, FileType type, UUID ownerId) {
}
