package org.ndexbio.rest.services.v3;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

import org.ndexbio.model.object.FileType;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.TextNode;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of {@code POST /v3/batch/files/move} (issue #234).
 *
 * <p>The same shape as {@code FileVisibilityRequest}, which {@code POST /v3/batch/files/setvisibility}
 * takes: a map from the UUID of each file to its type. {@code targetFolder} means what it means in
 * {@code MoveNetworksRequest}: null is the top level of the caller's account.</p>
 *
 * <p><b>An empty string is not null.</b> Jackson reads {@code "targetFolder": ""} into a UUID as
 * null, and null here is a destination. A client that sent an empty string by mistake would move
 * everything it listed to the top level, and a folder moved there loses the access it inherited from
 * the folder it was in. So the body's {@code targetFolder} is read by {@link #readTargetFolder},
 * which keeps the two apart, and the route refuses the empty string with 400.</p>
 *
 * <p>It lives here and not in ndex-object-model, where the other request bodies are, so that the
 * route does not depend on a release of the model. Nothing else is meant by it; it can move there.</p>
 */
@Schema(description = "Request object for moving files of any type to a target folder or to the top level")
public class MoveFilesRequest {

	/** Reads a UUID the way Jackson reads one into a UUID field. */
	private static final ObjectReader UUID_READER = new ObjectMapper().readerFor(UUID.class);

	@Schema(description = "UUID of the folder the files are moved into. null, or left out, moves them to "
			+ "the top level of the caller's account. An empty string is refused with 400; it is not "
			+ "read as null.", nullable = true)
	private UUID targetFolder;

	/** True when the body gave {@code targetFolder} as a string with nothing in it. Not a field of the body. */
	private boolean blankTargetFolder;

	@Schema(description = "The files to move: a map from the UUID of each file to its type "
			+ "(NETWORK, FOLDER or SHORTCUT). Must not be empty.", requiredMode = Schema.RequiredMode.REQUIRED)
	private Map<UUID, FileType> files;

	public UUID getTargetFolder() {
		return targetFolder;
	}

	public void setTargetFolder(UUID targetFolder) {
		this.targetFolder = targetFolder;
		this.blankTargetFolder = false;
	}

	/**
	 * How Jackson sets {@code targetFolder} from a request body. It is named in the annotation, so
	 * Jackson uses it and not {@link #setTargetFolder}, which is for Java callers.
	 *
	 * <p>The value is taken as a string so that an empty one can be told from null; read into a
	 * UUID, both arrive as null. "Empty" is what Jackson read as null before this method existed: a
	 * string with nothing in it once trimmed. Every other string is handed to Jackson's own UUID
	 * reader, so the values accepted and the values that fail to parse are the ones they were.</p>
	 */
	@JsonSetter("targetFolder")
	private void readTargetFolder(String text) throws IOException {
		blankTargetFolder = text != null && text.trim().isEmpty();
		targetFolder = (text == null || blankTargetFolder) ? null : UUID_READER.readValue(TextNode.valueOf(text));
	}

	/**
	 * Whether the body gave {@code targetFolder} as an empty string. {@link #getTargetFolder} is
	 * null then, which must not be taken for the top level. Not named as a getter, so that it is
	 * not a property of the body or of the OpenAPI schema.
	 */
	public boolean hasBlankTargetFolder() {
		return blankTargetFolder;
	}

	public Map<UUID, FileType> getFiles() {
		return files;
	}

	public void setFiles(Map<UUID, FileType> files) {
		this.files = files;
	}
}
