/**
 * Copyright (c) 2013, 2016, The Regents of the University of California, The Cytoscape Consortium
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors
 *    may be used to endorse or promote products derived from this software
 *    without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
 * FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
 * DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
 * SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
 * CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
 * OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
 * OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 *
 */
package org.ndexbio.rest.services.v3;

import java.io.IOException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.ndexbio.common.importexport.ImporterExporterEntry;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.postgresql.PostgresNetworkDAO;
import org.ndexbio.common.models.dao.postgresql.TaskDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.exceptions.ForbiddenOperationException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.MoveNetworksRequest;
import org.ndexbio.model.object.NetworkExportRequestV2;
import org.ndexbio.model.object.FileVisibilityRequest;
import org.ndexbio.model.object.Status;
import org.ndexbio.model.object.Task;
import org.ndexbio.model.object.TaskType;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.NetworkSummary;
import org.ndexbio.model.object.network.NetworkSummaryFormat;
import org.ndexbio.model.object.network.NetworkSummaryV3;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.filters.BasicAuthenticationFilter;
import org.ndexbio.rest.services.NdexService;
import org.ndexbio.rest.services.v3.files.FolderWriteGuard;
import org.ndexbio.rest.services.v3.files.handlers.AbstractFileTypeHandler;
import org.ndexbio.rest.services.v3.files.handlers.FileTypeHandlerFactory;
import org.ndexbio.task.NdexServerQueue;
import org.ndexbio.task.NetworkExportTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

@Path("/v3/batch")
public class BatchService extends NdexService {
	
	
//	static Logger logger = LoggerFactory.getLogger(BatchServiceV2.class);
	static Logger accLogger = LoggerFactory.getLogger(BasicAuthenticationFilter.accessLoggerName);
	private final FileTypeHandlerFactory fileTypeHandlerFactory = new FileTypeHandlerFactory();

	/**************************************************************************
	 * Injects the HTTP request into the base class to be used by
	 * getLoggedInUser().
	 * 
	 * @param httpRequest
	 *            The HTTP request injected by RESTEasy's context.
	 **************************************************************************/
	public BatchService(@Context HttpServletRequest httpRequest) {
		super(httpRequest);
	}
	
	
	@PermitAll
	@POST
	@Path("/networks/summary")
	@Operation(summary = "Get Network Summaries By UUIDs (V3)", description = "Returns a JSON array of NetworkSummaryV3 objects selected by the POSTed JSON array of Network UUIDs. Supports different summary formats. When `accesskey` is provided, networks it unlocks (via the network's own key, an ancestor folder's key, or a same-owner shortcut to the network in a keyed folder) are returned in addition to those the caller can already read.")
	@Produces("application/json")
	public List<NetworkSummaryV3> getNetworkSummaries(
			@QueryParam("accesskey") String accessKey,
			List<String> networkIdStrs,
			@DefaultValue("FULL") @QueryParam("format") String format)
			throws IllegalArgumentException, NdexException, SQLException, JsonParseException, JsonMappingException, IOException {

		try {
			NetworkSummaryFormat fmt = NetworkSummaryFormat.valueOf(format.toUpperCase());

			if (networkIdStrs == null)
				throw new ForbiddenOperationException("A network UUID list is required.");

			if (networkIdStrs.size() > 2000)
				throw new NdexException("You can only send up to 2000 network ids in this function.");

			accLogger.info("[data]\t[uuidcounts:" + networkIdStrs.size() + "]");

			try (PostgresNetworkDAO dao = new PostgresNetworkDAO()) {
				UUID userId = getLoggedInUserId();
				return dao.getNetworkV3SummariesByIdStrList(networkIdStrs, userId, accessKey, fmt);
			}
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("Format " + format + " is unsupported. Error message: " + e.getMessage());
		}
	}	
	
	@POST
	@Path("/networks/move")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(
	    summary = "Move networks to a folder",
	    description = "Moves a list of networks to the specified target folder. User must be the owner of the networks, "
	                + "and must own the target folder or hold WRITE on it, granted on the folder itself or inherited "
	                + "from a folder above it; otherwise the request is refused with 401. A target folder that does "
	                + "not exist or is in the trash is refused the same way, including one moved to the trash while "
	                + "the request is running."
	)
	public void moveNetworksToFolder(final MoveNetworksRequest request) throws Exception {
	    if (request == null || request.getNetworks() == null || request.getNetworks().isEmpty()) {
	        throw new BadRequestException("Request must contain a target folder UUID and a non-empty list of network UUIDs.");
	    }

	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new NdexException("User must be logged in to move networks.");
	    }

	    // Owning the network only authorizes taking it out of where it is; writing it into the
	    // destination has to be authorized against that folder as well.
	    UUID targetFolder = request.getTargetFolder();
	    FolderWriteGuard.requireWritable(targetFolder, userId);

	    User user = getLoggedInUser();
	    Map<UUID, VisibilityType> moved = new LinkedHashMap<>();
	    try (NetworkDAO networkDao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
	        // The guard above answered on another connection; establish it again where the parents
	        // are written, before the first of them.
	        if (!networkDao.lockFolderIfWritable(targetFolder, userId)) {
	            throw FolderWriteGuard.denied();
	        }
	        for (UUID netId : request.getNetworks()) {
	        	if (!networkDao.isAdmin(netId, userId)) {
	                throw new NdexException("User does not own network " + netId);
	            }

	            networkDao.setNetworkFolder(netId, targetFolder);
	            moved.put(netId, networkDao.getNetworkVisibility(netId));
	        }
	        networkDao.commit();
	    }

	    // Search filters networks by the folder recorded on their index document, so a move that does
	    // not reindex leaves the network findable under the folder it just left and unfindable under
	    // the one it moved into. Enqueued after the commit so the task reads the new parent.
	    for (Map.Entry<UUID, VisibilityType> e : moved.entrySet()) {
	        createFileIndex(e.getKey(), user, e.getValue(), FileType.NETWORK, false);
	    }

	    return ;
	}
	
	/**
	 * Moves files of any type into a folder, or to the top level of the caller's account (issue #234).
	 *
	 * <p><b>Why this route exists.</b> Since 3.0.8 a {@code PUT} on a folder or a shortcut leaves the
	 * item where it is when {@code parent} is left out or null, so that renaming does not move it
	 * (#211). A null {@code parent} had also been the only way to ask for the top level, and nothing
	 * replaced it. Giving null that meaning back would move the item again for every client that
	 * sends {@code "parent": null} with a rename. So the top level is asked for here, where
	 * {@code targetFolder} names the destination and null can mean nothing else, as it already does
	 * in {@link #moveNetworksToFolder}.</p>
	 *
	 * <p><b>It overlaps with three other routes on purpose.</b> The two {@code PUT} routes still move
	 * a folder or a shortcut into a folder, and {@link #moveNetworksToFolder} still moves networks.
	 * They are left as they are because clients use them. What only this route does is the top
	 * level for folders and shortcuts, and several types in one request.</p>
	 *
	 * <p><b>All or nothing.</b> Every item is written through one {@code FolderDAO}, in one
	 * transaction, committed once. An item that is refused ends the request with nothing moved.
	 * That is why networks and shortcuts are not moved through their own DAOs here: each DAO has its
	 * own connection.</p>
	 */
	@POST
	@Path("/files/move")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(
	    summary = "Move files to a folder or to the top level",
	    description = """
	                  Moves networks, folders and shortcuts, in any mix, into one folder or to the top level
	                  of the caller's account (the "home" folder).

	                  Request Body:
	                  - targetFolder: UUID of the folder to move the files into. null, or left out, means
	                    the top level of the caller's account. **This is the request that moves a folder
	                    or a shortcut back to the top level**; a PUT on the folder or shortcut with no
	                    parent leaves it where it is. An empty string is not null: it is refused with
	                    400, so that a destination sent empty by mistake does not move the files to the
	                    top level.
	                  - files: Required. A map from the UUID of each file to its type (NETWORK, FOLDER or
	                    SHORTCUT), the same map POST /v3/batch/files/setvisibility takes. Must not be
	                    empty.

	                  Rules:
	                  - The caller must own every file listed. A file that is not theirs, is in the trash,
	                    does not exist, or is not of the type given is refused with 401, without saying
	                    which of these it is.
	                  - The caller must own the target folder or hold WRITE on it, granted on the folder
	                    itself or inherited from a folder above it; otherwise the request is refused with
	                    401. A target folder that does not exist or is in the trash is refused the same
	                    way, including one moved to the trash while the request is running. The top level
	                    needs no check.
	                  - A folder cannot be moved into itself or into a folder inside it (400).
	                  - All or nothing: if any file is refused, no file is moved.

	                  Moving a folder into a folder, a shortcut into a folder, or networks anywhere can
	                  also be done with PUT /v3/files/folders/{folderid}, PUT /v3/files/shortcuts/{shortcutid}
	                  and POST /v3/batch/networks/move. Those routes are unchanged.
	                  """
	)
	@ApiResponses(value = {
	        @ApiResponse(responseCode = "204", description = "Every file listed was moved"),
	        @ApiResponse(responseCode = "400", description = "No files given, a file without a type, a "
	                + "targetFolder that is an empty string, or a folder moved into itself or into a "
	                + "folder inside it. Nothing was moved."),
	        @ApiResponse(responseCode = "401", description = "Not authenticated, a file the caller does not "
	                + "own, or a target folder the caller cannot write to. Nothing was moved.")
	})
	public void moveFiles(final MoveFilesRequest request) throws Exception {
	    if (request == null || request.getFiles() == null || request.getFiles().isEmpty()) {
	        throw new BadRequestException("Request must contain a non-empty map of file UUIDs to file types.");
	    }
	    for (Map.Entry<UUID, FileType> file : request.getFiles().entrySet()) {
	        if (file.getValue() == null) {
	            throw new BadRequestException("File " + file.getKey() + " has no type. Use NETWORK, FOLDER or SHORTCUT.");
	        }
	    }
	    // An empty string reaches here as a null targetFolder, and null is the top level. It is
	    // refused and not read as null: a client that sent it by mistake would otherwise move every
	    // file it listed there. Refused here, like the two mistakes above, so that the answer is
	    // this route's own and says what to send instead.
	    if (request.hasBlankTargetFolder()) {
	        throw new BadRequestException("targetFolder is an empty string. Give the UUID of a folder, or "
	                + "null (or leave targetFolder out) for the top level.");
	    }

	    User user = getLoggedInUser();
	    if (user == null || user.getExternalId() == null) {
	        throw new UnauthorizedOperationException("You must be logged in to move files.");
	    }
	    UUID userId = user.getExternalId();

	    // Owning a file only authorizes taking it out of where it is; writing it into the destination
	    // has to be authorized against that folder as well. A null target is the top level of the
	    // caller's own account and needs no check.
	    UUID targetFolder = request.getTargetFolder();
	    FolderWriteGuard.requireWritable(targetFolder, userId);

	    // In a fixed order, so that two requests naming the same files lock their rows in the same
	    // order and one waits for the other, where two orders could deadlock.
	    Map<UUID, FileType> files = new TreeMap<>(request.getFiles());

	    Map<UUID, VisibilityType> moved = new LinkedHashMap<>();
	    try (FolderDAO dao = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
	        // The guard above answered on another connection; establish it again where the parents
	        // are written, before the first of them.
	        if (!dao.lockFolderIfWritable(targetFolder, userId)) {
	            throw FolderWriteGuard.denied();
	        }
	        for (Map.Entry<UUID, FileType> file : files.entrySet()) {
	            UUID fileId = file.getKey();
	            FileType type = file.getValue();

	            // Must come before the write: once a folder's parent is inside it, the walk down the
	            // tree that this check makes would not end. Ownership is asked first, so that a caller
	            // learns nothing about where a folder that is not theirs sits in the tree. The top
	            // level is inside nothing.
	            if (type == FileType.FOLDER && targetFolder != null) {
	                if (!dao.isFolderOwner(fileId, userId)) {
	                    throw notTheOwner(type, fileId);
	                }
	                if (dao.isDescendantOf(fileId, targetFolder)) {
	                    throw new BadRequestException("Cannot move folder " + fileId
	                            + " into itself or into a folder inside it.");
	                }
	            }

	            VisibilityType visibility = dao.moveItem(fileId, type, userId, targetFolder);
	            if (visibility == null) {
	                // Leaving without a commit: the files moved so far in this request go back.
	                throw notTheOwner(type, fileId);
	            }
	            moved.put(fileId, visibility);
	        }
	        dao.commit();
	    }

	    // Search filters by the folder recorded on each index document, so a move that does not
	    // re-index leaves the file findable under the folder it just left. Enqueued after the commit
	    // so the task reads the new parent. createOnly is false, as in the routes this one overlaps.
	    for (Map.Entry<UUID, VisibilityType> e : moved.entrySet()) {
	        createFileIndex(e.getKey(), user, e.getValue(), files.get(e.getKey()), false);
	    }
	}

	/** One answer for a file that is not the caller's, is in the trash, is of another type or does not exist. */
	private static UnauthorizedOperationException notTheOwner(FileType type, UUID fileId) {
	    return new UnauthorizedOperationException("Signed in user does not own a "
	            + type.toString().toLowerCase() + " with the id " + fileId + ".");
	}

    @POST
    @Path("/files/setvisibility")
    @Operation(summary = "Set File Visibility", description = "Set the visibility (PUBLIC or PRIVATE) for a batch of files (networks, folders, etc.). User must be the owner of the files.")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public void setVisibility(FileVisibilityRequest request) throws Exception {
        if (request == null || request.getVisibility() == null || request.getFiles() == null) {
            throw new NdexException("Missing required parameters: visibility and items.");
        }

		User user = getLoggedInUser();
        if (user == null || user.getExternalId() == null) {
            throw new NdexException("User is not logged in.");
        }
		UUID userId = user.getExternalId();

        for (Map.Entry<UUID, FileType> item : request.getFiles().entrySet()) {
            UUID uuid = item.getKey();
            FileType type = item.getValue();
            AbstractFileTypeHandler handler = fileTypeHandlerFactory.getHandler(type);
            handler.setVisibility(uuid, userId, request.getVisibility());
			// One task, not a delete-then-create pair. The delete existed to clear the copy in the core
			// the document was leaving; with one core the re-index upserts on uuid.
			//
			// createOnly is false, which is the same work the pair did: the delete carried
			// globalIdxOnly=false, so it dropped the per-network node core and the rebuild then
			// recreated it. That drop is not optional — SingleNetworkSolrIdxManager creates its core
			// unconditionally, so populating one that still exists throws and takes the whole re-index
			// with it, leaving the document carrying its old visibility.
			createFileIndex(uuid, user, request.getVisibility(), type, false);
        }

        return ;
    }


	

}
