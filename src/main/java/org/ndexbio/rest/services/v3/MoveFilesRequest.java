package org.ndexbio.rest.services.v3;

import java.util.Map;
import java.util.UUID;

import org.ndexbio.model.object.FileType;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of {@code POST /v3/batch/files/move} (issue #234).
 *
 * <p>The same shape as {@code FileVisibilityRequest}, which {@code POST /v3/batch/files/setvisibility}
 * takes: a map from the UUID of each file to its type. {@code targetFolder} means what it means in
 * {@code MoveNetworksRequest}: null is the top level of the caller's account.</p>
 *
 * <p>It lives here and not in ndex-object-model, where the other request bodies are, so that the
 * route does not depend on a release of the model. Nothing else is meant by it; it can move there.</p>
 */
@Schema(description = "Request object for moving files of any type to a target folder or to the top level")
public class MoveFilesRequest {

	@Schema(description = "UUID of the folder the files are moved into. null, or left out, moves them to "
			+ "the top level of the caller's account.", nullable = true)
	private UUID targetFolder;

	@Schema(description = "The files to move: a map from the UUID of each file to its type "
			+ "(NETWORK, FOLDER or SHORTCUT). Must not be empty.", requiredMode = Schema.RequiredMode.REQUIRED)
	private Map<UUID, FileType> files;

	public UUID getTargetFolder() {
		return targetFolder;
	}

	public void setTargetFolder(UUID targetFolder) {
		this.targetFolder = targetFolder;
	}

	public Map<UUID, FileType> getFiles() {
		return files;
	}

	public void setFiles(Map<UUID, FileType> files) {
		this.files = files;
	}
}
