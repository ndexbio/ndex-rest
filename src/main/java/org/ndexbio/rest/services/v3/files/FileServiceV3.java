package org.ndexbio.rest.services.v3.files;

import java.io.IOException;
import java.net.URI;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashMap;

import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.RestoredFile;
import org.ndexbio.common.models.dao.ShortcutDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.common.util.NdexUUIDFactory;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.CopyRequest;
import org.ndexbio.model.object.FileCount;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.SharingMemberRequest;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.TransferOwnershipRequest;
import org.ndexbio.model.object.TrashRestoreRequest;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.filters.BasicAuthenticationFilter;
import org.ndexbio.rest.services.NdexService;
import org.ndexbio.rest.services.v3.PagingParameters;
import org.ndexbio.rest.services.v3.files.handlers.AbstractFileTypeHandler;
import org.ndexbio.rest.services.v3.files.handlers.FileTypeHandlerFactory;
import org.ndexbio.task.NdexServerQueue;
import org.ndexbio.task.SolrTaskDeleteFile;
import org.ndexbio.task.SolrTaskDeleteFiles;
import org.ndexbio.task.SolrTaskRebuildFileIdx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
// NDEx's own BadRequestException, not the JAX-RS one: DefaultExceptionMapper is registered as
// ExceptionMapper<Throwable>, so it intercepts a JAX-RS WebApplicationException and reports it as
// a 500 "Uncaught exception" instead of the 400 the caller should see.
import org.ndexbio.model.exceptions.BadRequestException;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.PathParam;
import java.sql.SQLException;

import org.ndexbio.common.models.dao.FileDAO;
import org.ndexbio.common.models.dao.TrashDAO;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.model.object.SharingSimpleRequest;
import org.ndexbio.model.object.network.VisibilityType;


@Path("/v3/files")
public class FileServiceV3 extends NdexService {

	protected static Logger accLogger = LoggerFactory.getLogger(BasicAuthenticationFilter.accessLoggerName);
	private final FileTypeHandlerFactory fileTypeHandlerFactory = new FileTypeHandlerFactory();

	public FileServiceV3(@Context HttpServletRequest httpRequest) {
		super(httpRequest);
	}

	@GET
	@Path("/count")
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Get my object counts",
            description = """
                          Returns the number of networks, folders and shortcuts owned by the current user.
                          
                          Database Tables:
                          - folder: Counts non-deleted folders
                          - network: Counts non-deleted networks
                          - shortcut: Counts non-deleted shortcuts
                          
                          Response:
                          - 200 OK: JSON object with counts for each type
                          - 401 Unauthorized: Not authenticated
                          """
    )
	public FileCount getCount() throws Exception {
	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new UnauthorizedOperationException("You must be signed in to see your file counts.");
	    }

	    try (FileDAO dao = Configuration.getInstance().getDAOFactory().getFileDAO()) {
	       FileCount counts = dao.getOwnedFileCounts(userId);
	       return counts;
	    }
	}

	@GET
	@Path("/trash")
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "List items in my trash",
            description = """
                          Returns the folders, networks and shortcuts in the authenticated user's trash bin: the items
                          the user deleted directly. Items that went to the trash along with a folder are not listed
                          separately; they are restored or permanently deleted together with that folder.

                          Each item carries two times. modificationTime is when the item's content was last modified,
                          as in every other listing; moving an item to the trash does not change it. trashedAt is when
                          the item was moved to the trash, which is what the retention period counts from.

                          Through 3.0.9 this listing reported the time the item was trashed in modificationTime. A
                          client that showed that value as the deletion date should read trashedAt instead.
                          
                          Database Tables:
                          - folder: Queries where is_deleted=true AND show_in_trash=true
                          - network: Queries where is_deleted=true AND show_in_trash=true
                          - shortcut: Queries where is_deleted=true AND show_in_trash=true
                          
                          Edge Cases:
                          - Empty trash: Returns empty array
                          
                          Response:
                          - 200 OK: Array of trashed items with metadata
                          - 401 Unauthorized: Not authenticated
                          """
    )
	public List<FileItemSummary> listTrash() throws Exception {
	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to view your trash.");
	    }

	    List<FileItemSummary> trashedItems;
	    try (TrashDAO dao = Configuration.getInstance().getDAOFactory().getTrashDAO()) {
	        trashedItems = dao.listTrashedItemsOfUser(userId);
	    }

	    return trashedItems;
	}

	@POST
	@Path("/trash/restore")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Restore objects from trash",
            description = """
                          Restores the supplied folders / networks / shortcuts from the trash bin back to their original locations.

                          Every id must be an item listed by GET /v3/files/trash for the authenticated user — an item
                          that user deleted directly. If any id is not, the request fails with 404 and nothing is
                          restored. That covers an id that does not exist, a live item, an item in another user's
                          trash, and an item that went to the trash along with a folder (restore the folder instead).

                          When restoring a folder, everything that went to the trash along with it is restored too.
                          Any item inside it that was deleted on its own before the folder was (it has its own entry
                          in the trash) is not restored and needs to be restored separately.

                          An item goes back into its original folder when that folder still exists, is not in the
                          trash, and the user can write to it. Otherwise it is restored to the user's home folder.
                          Folders being restored in the same request count as existing, so restoring a folder together
                          with an item that was trashed inside it puts the item back inside.

                          A restored item keeps the modification time it had before it was trashed. Moving an item
                          to the trash and back does not count as modifying it.

                          Database Tables:
                          - folder: Updates is_deleted=false AND show_in_trash=false
                          - network: Updates is_deleted=false AND show_in_trash=false
                          - shortcut: Updates is_deleted=false AND show_in_trash=false
                          
                          Response:
                          - 204 No Content: Success
                          - 401 Unauthorized: Not authenticated
                          - 400 Bad Request: No items to restore
                          - 404 Not Found: An id is not in the authenticated user's trash; nothing was restored
                          """
    )
	public void restoreItemsFromTrash(TrashRestoreRequest request) throws Exception {

	    User user = getLoggedInUser();
	    if (user == null || user.getExternalId() == null) {
	        throw new UnauthorizedOperationException("You must be logged in to restore items from trash.");
	    }
		UUID userId = user.getExternalId();

	    if (request == null ||
            ((request.getFolders() == null || request.getFolders().isEmpty()) &&
             (request.getNetworks() == null || request.getNetworks().isEmpty()) &&
             (request.getShortcuts() == null || request.getShortcuts().isEmpty()))) {
	        throw new BadRequestException("No items to restore.");
	    }

		List<RestoredFile> restored;
		try (TrashDAO dao = Configuration.getInstance().getDAOFactory().getTrashDAO()) {
			restored = dao.restoreTrashedItems(userId, request);
			dao.commit();
		}

		// Trashing a folder removed the search documents of everything trashed along with it, so every
		// member needs one again — not just the ids the request named. Indexing only those left the
		// contents of a restored folder live in the database and absent from search.
		reindexRestoredFiles(restored);
	}

	@DELETE
	@Path("/trash")
    @Operation(
            summary = "Empty my trash bin",
            description = """
                          Permanently deletes all items in the trash of authenticated user. Deleting a folder deletes
                          everything that went to the trash along with it. This operation cannot be undone.

                          Only items in the trash bin are affected. Networks deleted through the v2 API are not in the
                          bin and are left as they are.

                          An item inside a deleted folder that has its own entry in another user's trash is not deleted:
                          it moves to that user's home folder and stays in their trash.
                          
                          Database Tables:
                          - folder: Deletes the user's trashed folders and the folders trashed along with them
                          - network: Deletes the user's trashed networks and the networks trashed along with a folder
                          - shortcut: Deletes the user's trashed shortcuts and the shortcuts trashed along with a folder
                          
                          Related Tables:
                          - folder_permission: Deletes associated permissions
                          - user_network_membership: Deletes associated network permissions 
                          - cyweb_workspace_network: Deletes the networks' workspace entries

                          The data files of deleted networks are removed as well.
                          
                          Response:
                          - 204 No Content: Success
                          - 401 Unauthorized: Not authenticated
                          """
    )
	public void clearTrash() throws Exception {
	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to clear your trash.");
	    }

	    PurgeResult result;
	    try (TrashDAO dao = Configuration.getInstance().getDAOFactory().getTrashDAO()) {
	        result = dao.permanentlyDeleteAllTrashedItemsOfUser(userId);
	        dao.commit();
	    }
	    finishPurge(userId, result);

	    return;
	}

	@DELETE
    @Path("/trash/{uuid}")
    @Operation(
        summary = "Permanently delete a specific item from trash",
        description = """
                      Permanently deletes a specific item (folder, network, or shortcut) from the trash.

                      The item must be listed by GET /v3/files/trash for the authenticated user. Anything else
                      returns 404: an id that does not exist, a live item, an item in another user's trash, or an
                      item that went to the trash along with a folder.

                      When deleting a folder, everything that went to the trash along with it is permanently deleted
                      too. An item inside it that has its own entry in the trash is not deleted: it moves to its
                      owner's home folder and stays in the trash.
                      
                      Database Tables:
                      - folder: Deletes the folder and the folders trashed along with it
                      - network: Deletes the network, or the networks trashed along with the folder
                      - shortcut: Deletes the shortcut, or the shortcuts trashed along with the folder
                      
                      Related Tables:
                      - folder_permission: Deletes associated permissions
                      - user_network_membership: Deletes associated network permissions
                      - cyweb_workspace_network: Deletes the networks' workspace entries

                      The data files of deleted networks are removed as well.
                      
                      Response:
                      - 204 No Content: Success
                      - 401 Unauthorized: Not authenticated
                      - 404 Not Found: The item is not in the authenticated user's trash
                      """
    )
    public void permanentlyDeleteTrashedItem(@PathParam("uuid") final String itemIdStr) throws Exception, NdexException, SQLException {
        UUID itemId = UUID.fromString(itemIdStr);

	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to restore items from trash.");
	    }

        PurgeResult result;
        try (TrashDAO dao = Configuration.getInstance().getDAOFactory().getTrashDAO()) {
            // Only the caller's own trash entries resolve to a type here.
            FileType type = dao.getTrashRootType(itemId, userId);
            if (type == null) {
                // The NDEx exception, not jakarta.ws.rs.NotFoundException: the application's catch-all
                // mapper turns any exception it has no specific mapper for into a 500, and that one
                // has none — so this path used to answer 500 for an id that was simply not there.
                throw new ObjectNotFoundException("Item not found in trash.");
            }

            // Permanently delete the item
            result = dao.permanentlyDeleteTrashedItem(itemId, type, userId);
            dao.commit();
        }
        // For a folder this cascades to the children trashed alongside it, so everything purged is
        // cleaned up rather than just the named item.
        finishPurge(itemId, result);
    }

	@POST
	@Path("/copy")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Copy an object",
            description = """
                          Makes a copy of the supplied object.

                          When copying a network source you don't otherwise have read access to, an optional `accesskey` query parameter authorizes the read when it matches an enabled access key on that network, any ancestor folder in its folder hierarchy, or a folder holding a same-owner shortcut to it. Access keys do not authorize copying a shortcut source.

                          To copy a network or shortcut to your home directory, set `targetId` to `null` or omit it entirely from the request body.
                          To copy into a folder, you must own that folder or hold WRITE on it, granted on the folder itself or inherited from a folder above it.
                          The folder is checked again when the copy starts writing to the database. If the folder was moved to the trash by then, or your access to it withdrawn, the request answers 401 and creates nothing. From then on the folder cannot be moved to the trash until the copy has finished. Access withdrawn after that point does not stop the copy.

                          
                          Database Tables:
                          - shortcut: Creates new record with copied metadata
                          - network: Creates new record with copied metadata and files
                          
                          Response:
                          - 201 Created: Copy successful - Location header contains URL to new object
                          - 400 Bad Request: Invalid operation
                          - 401 Unauthorized: Not authenticated, Insufficient permissions, Invalid target folder
                          - 500 Internal Server Error: Operation failed, Disk space exceeded, Invalid Network, Copying a folder is not supported (use a shortcut instead)
                          """
    )
	public Response copyFile(final CopyRequest request,
			@QueryParam("accesskey") String accessKey) throws Exception {

	    if (request == null || request.getFileId() == null || request.getType() == null) {
	        throw new BadRequestException("Request must include 'from_uuid' and 'type'.");
	    }

	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
			throw new UnauthorizedOperationException("You must be logged in to copy files.");
	    }

		User loggedInUser = getLoggedInUser();
		if (loggedInUser == null) {
			throw new UnauthorizedOperationException("You must be logged in to copy files.");
		}

	    FileType type = request.getType();
		AbstractFileTypeHandler handler = fileTypeHandlerFactory.getHandler(type);
	    NdexObjectUpdateStatus status = handler.copy(request, loggedInUser, accessKey);

	    if (status == null) {
	        throw new NdexException("Copy operation failed - no status returned");
	    }
		// Index the newly copied item
		createFileIndex(status.getUuid(), loggedInUser, VisibilityType.PRIVATE, type, true);
		String urlStr = Configuration.getInstance().getHostURI() + "/v3/files/" + type.toString().toLowerCase() + "s/" + status.getUuid().toString();
		URI l = new URI(urlStr);
		ObjectMapper om = new ObjectMapper();

		return Response.created(l)
		               .header("Access-Control-Expose-Headers", "Location")
		               .entity(om.writeValueAsString(status))
		               .build();
	}

	@POST
	@Path("/sharing/members")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Add, updates or deletes permissions to folder or network",
            description = """
                          Grants, updates READ or WRITE permission permission on folders or networks. Deletes permission if set to null for a user.

                          If user is granted permission on a folder, they will also be granted permission on all its children. If folder permission is revoked, it will also revoke permission on all its children.
                          
                          Database Tables:
                          - folder_permission: Updates/inserts/deletes permissions for folders
                          - user_network_membership: Updates/inserts/deletes permissions for networks
                          
                          Related Tables:
                          - folder: Verifies folder exists and user has access
                          - network: Verifies network exists and user has access
                          
                          Response:
                          - 200 OK: Permission updated
                          - 401 Unauthorized: Not authenticated, Insufficient permissions
                          - 500 Internal Server Error: Invalid type of file
                          """
    )
	public Response shareMembers(SharingMemberRequest request) throws Exception {
	    UUID currentUserId = getLoggedInUserId();
	    if (currentUserId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to add members.");
	    }
		User user = getLoggedInUser();

		Map<String,String> result = new HashMap<>();            // <target‑UUID, status>

    	Map<UUID, FileType> files = request.getFiles();

    	// READ and WRITE are the only grantable levels — ownership is not a grant, it is a property of
    	// the object. The permission column is an unvalidated varchar, so without this check a request
    	// carrying any other value was stored and then ignored by every read path: the grant appeared to
    	// succeed while conferring nothing. Reject it instead of accepting a lie.
        for (Map.Entry<UUID, Permissions> entry : request.getMembers().entrySet()) {
            Permissions requested = entry.getValue();
            if (requested != null && requested != Permissions.READ && requested != Permissions.WRITE) {
                throw new BadRequestException(
                        "Unsupported permission '" + requested + "'. Only READ and WRITE can be granted.");
            }
        }

        for (Map.Entry<UUID, Permissions> entry : request.getMembers().entrySet()) {
            UUID memberId = entry.getKey();
            Permissions permission = entry.getValue();

            for (Map.Entry<UUID, FileType> file : files.entrySet()) {
            	UUID fileId = file.getKey();
		        FileType type = file.getValue();
				AbstractFileTypeHandler handler = fileTypeHandlerFactory.getHandler(type);
				String message = handler.updateSharingMember(fileId, currentUserId, memberId, permission);
				result.put(fileId.toString(), message);
           }
        }

		// Reindex affected files since permissions changed
		for (Map.Entry<UUID, FileType> file : files.entrySet()) {
			VisibilityType vis = getVisibilityForFile(file.getKey(), file.getValue());
			createFileIndex(file.getKey(), user, vis, file.getValue(), false);
		}

		ObjectMapper om = new ObjectMapper();

		return Response.ok()
				.type(MediaType.APPLICATION_JSON_TYPE)
				.entity(om.writeValueAsString(result))
				.build();
	}

	@POST
	@Path("/sharing/members/list")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(
	    summary = "List users with access to specified files",
	    description = """
	                  Returns a list of users and their permissions for the given folders and networks.
	                  
	                  Database Tables:
	                  - folder_permission: Queries permissions for folders
	                  - user_network_membership: Queries permissions for networks
	                  - ndex_user: Joins to get user information
	                  
	                  Edge Cases:
	                  - No permissions found: Returns empty array
	                  
	                  Response:
	                  - 200 OK: Array of user permissions
	                  - 401 Unauthorized: Not authenticated, Insufficient permissions
	                  - 500 Internal Server Error: Invalid type of file
	                  """
	)
	public List<Map<String, Object>> listMembers(Map<UUID, FileType> files) throws Exception {
	    UUID currentUserId = getLoggedInUserId();
	    if (currentUserId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to view file permissions.");
	    }

	    List<Map<String, Object>> response = new ArrayList<>();

	    for (Map.Entry<UUID, FileType> fileEntry : files.entrySet()) {
	        UUID fileUUID = fileEntry.getKey();
	        FileType fileType = fileEntry.getValue();

	        AbstractFileTypeHandler handler = fileTypeHandlerFactory.getHandler(fileType);
	        Map<String, String> userPermissions = handler.listMembers(fileUUID, currentUserId);

	        Map<String, Object> fileInfo = new HashMap<>();
	        Map<String, Object> details = new HashMap<>();
	        details.put("type", fileType);
	        details.put("members", userPermissions);
	        fileInfo.put(fileUUID.toString(), details);

	        response.add(fileInfo);
	    }

	    return response;
	}

	@POST
	@Path("/sharing/share")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Generate a public access‑key (share)",
            description = """
                          Enables the access‑key on a folder (anonymous READ).
                          
                          Database Tables:
                          - folder: Updates access_key and access_key_is_on
                          
                          Edge Cases:
                          - Already shared: Returns existing key
                          
                          Response:
                          - 200 OK: Access key
                          - 401 Unauthorized: Not authenticated, Insufficient permissions
                          - 500 Internal Server Error: Invalid type of file, Shortcut is not supported
                          """
    )
	public Map<UUID,String> shareObject(SharingSimpleRequest request) throws Exception {

	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to share.");
	    }

	    Map<UUID,String> response = new HashMap<>();
	    Map<UUID, FileType> files = request.getFiles();

	    for (Map.Entry<UUID, FileType> file : files.entrySet()) {
			FileType type = file.getValue();
			AbstractFileTypeHandler handler = fileTypeHandlerFactory.getHandler(type);
			String accessKey = handler.enableAccessKey(file.getKey(), userId);
		    response.put(file.getKey(), accessKey);
	    }
	    return response;
	}

	@POST
	@Path("/sharing/unshare")
	@Consumes(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Disable public access‑key (unshare)",
            description = """
                          Disables the access‑key on a folder or a network.
                          
                          Database Tables:
                          - folder: Updates access_key_is_on=false
                          - network: Updates access_key_is_on=false
                          
                          Response:
                          - 204 No Content: Success
                          - 401 Unauthorized: Not authenticated, Insufficient permissions
                          - 500 Internal Server Error: Invalid type of file, Shortcut is not supported
                          """
    )
	public void unshareObject(SharingSimpleRequest request) throws Exception {

	    UUID userId = getLoggedInUserId();
	    if (userId == null) {
	        throw new UnauthorizedOperationException("You must be logged in to unshare.");
	    }

	    Map<UUID, FileType> files = request.getFiles();

	    for (Map.Entry<UUID, FileType> file : files.entrySet()) {
	    	FileType type = file.getValue();
			AbstractFileTypeHandler handler = fileTypeHandlerFactory.getHandler(type);
			handler.disableAccessKey(file.getKey(), userId);
	    }
	    return ;
	}

	@POST
	@Path("/sharing/transfer")
	@Consumes(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Transfer network ownership",
            description = """
                          Transfers ownership of one or more networks to another user. Only the owner of a
                          network can transfer it.

                          Request body:
                          - networks: UUIDs of the networks to transfer.
                          - newOwner: UUID of the user who becomes their owner. **It must be another user.** A
                            request that names the caller is refused with 400 and changes nothing. The caller
                            already owns every network they could transfer, so such a request asks for a
                            transfer to the network's current owner, which has nothing to do. It is refused
                            before any network is looked at, so a request that lists at least one network
                            answers 400 whichever networks they are. A request that lists none is refused
                            first, and still answers 500.
                          
                          Database Tables:
                          - network: Updates owneruuid and owner
                          - user_network_membership: Updates permissions for old and new owners
                          - shortcut: Creates shortcut for old owner, in the folder the network was in. If the
                            old owner can no longer write to that folder, the shortcut is created at the top
                            level of their account instead.
                          
                          Response:
                          - 204 No Content: Success
                          - 400 Bad Request: newOwner is the caller
                          - 401 Unauthorized: Not authenticated, Insufficient permissions
                          - 500 Internal Server Error: No networks specified for transfer, Missing new owner UUID in request
                          """
    )
	public void transferNetworksOwnership(TransferOwnershipRequest request) throws Exception {
		User user = getLoggedInUser();
	    if (user == null || user.getExternalId() == null) {
	        throw new UnauthorizedOperationException("You must be logged in to transfer objects.");
	    }
		UUID currentUserId = user.getExternalId();

	    if (request == null || request.getNetworks() == null || request.getNetworks().isEmpty()) {
	        throw new NdexException("No networks specified for transfer.");
	    }

	    if (request.getNewOwner() == null) {
	        throw new NdexException("Missing new owner UUID in request.");
	    }

		// A transfer to the network's own owner has nothing to do, and is refused, not answered 204.
		// Only the owner can transfer a network, so the caller is that owner for every network this
		// request could move, and newOwner is one value for the whole request: this one comparison
		// covers all of them, before any network is read. Without it the loop below still ran its
		// other steps for such a request, moving the network to the top level and leaving a shortcut
		// to it where it had been (#281). It is a refusal because naming yourself is a mistake the
		// client should hear about, and because a silent no-op would have to check the ownership of
		// each network first, or answer 204 for networks the caller does not own.
		if (request.getNewOwner().equals(currentUserId)) {
			throw new BadRequestException(
					"You cannot transfer a network to yourself: newOwner must be another user.");
		}

		try (NetworkDAO networkDao = Configuration.getInstance().getDAOFactory().getNetworkDAO();
			 ShortcutDAO shortcutDao = Configuration.getInstance().getDAOFactory().getShortcutDAO();
			 UserDAO userDAO = Configuration.getInstance().getDAOFactory().getUserDAO()) {

			// Verify current user is the owner
			for (UUID networkId : request.getNetworks()) {
				if (!networkDao.isAdmin(networkId, currentUserId)) {
					throw new UnauthorizedOperationException("You are not the owner of network " + networkId);
				}
				// Get network info before transfer
				UUID parentId = networkDao.getNetworkFolder(networkId);
				String networkName = networkDao.getNetworkName(networkId);
				User newUser = userDAO.getUserById(request.getNewOwner(), false, false);
				if (newUser == null){
					throw new IllegalArgumentException("No user found with id " + request.getNewOwner() + " to transfer network to.");
				}

				// Transfer ownership (this also sets WRITE permission for old owner)
				networkDao.grantPrivilegeToUser(networkId, request.getNewOwner(), Permissions.ADMIN);

				// Set network's parent to null
				networkDao.setNetworkFolder(networkId, null);
				networkDao.commit();

				// Reindex transferred network with updated ownership
				VisibilityType netVis = networkDao.getNetworkVisibility(networkId);
				createFileIndex(networkId, newUser, netVis, FileType.NETWORK, false, false);

				// Create shortcut for old owner. The network can still be sitting in a shared folder its
				// owner has since lost WRITE on, and a shortcut is a new item: it goes into that folder
				// only if they may write there as it is written, and to their top level otherwise, as a
				// restore from the trash does. The transfer is already committed, so the DAO decides
				// that under a lock on the folder instead of refusing.
				UUID shortcutUUID = NdexUUIDFactory.INSTANCE.createNewNDExUUID();
				shortcutDao.createShortcutWhereWritable(
						shortcutUUID,
						currentUserId,
						parentId,
						networkName,
						networkId,
						FileType.NETWORK
				);
				shortcutDao.commit();

				// Index the new shortcut
				VisibilityType scVis = shortcutDao.getShortcutVisibility(shortcutUUID);
				createFileIndex(shortcutUUID, user, scVis, FileType.SHORTCUT, true);
			}
		}
	}

	@GET
	@Path("/sharing/list")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
    @Operation(
    		summary = "List shared objects",
            description = """
                          Returns the folders and networks that other users have shared directly with the
                          authenticated user ("shared with me"). An item the user can reach only because a folder
                          above it was shared is not listed, and neither is a shortcut.

                          Parameters:
                          - start: Optional. Zero-based index of the first item to return (default: 0). A negative
                            value is rejected with 400.
                          - size: Optional. Maximum number of items to return. **This endpoint defaults to
                            returning every item**, so a call without parameters returns what it always has.
                            Pass -1 (or any non-positive value) to ask for all items explicitly.
                          - A start or size that is not a whole number is rejected with 400.

                          There is no limit parameter. Earlier versions of this document listed one, but it was
                          never applied. limit is ignored. Use start and size to page.

                          Pagination:
                          - Items are ordered by last modification time descending, nulls last, tie-broken by UUID
                            and then by type. Folders and networks are interleaved in that one order, not grouped
                            by type.
                          - Consecutive pages are consecutive windows on that order, so they reproduce the
                            unparameterised listing as long as nothing shared with the user changes between the
                            requests.
                          - A start beyond the last item returns 200 with an empty array, not an error.
                          - The response carries no total.

                          Database Tables:
                          - folder_permission: Queries permissions for folders
                          - user_network_membership: Queries permissions for networks
                          - folder: Joins to get folder information
                          - network: Joins to get network information
                          - ndex_user: Joins to get owner information
                          """
    )
	@ApiResponses(value = {
	        @ApiResponse(responseCode = "200", description = "Items listed. The array is empty when nothing "
	                + "is shared with the user, or when 'start' is past the last item.",
	                content = @Content(array = @ArraySchema(schema = @Schema(implementation = FileItemSummary.class)))),
	        @ApiResponse(responseCode = "400", description = "Invalid pagination parameter: start < 0, "
	                + "or a start or size that is not a whole number"),
	        @ApiResponse(responseCode = "401", description = "Not authenticated")
	})
	public List<FileItemSummary> listSharedObjects(
	    @BeanParam PagingParameters paging
	) throws Exception {

	    UUID currentUserId = getLoggedInUserId();
	    if (currentUserId == null) {
	        throw new UnauthorizedOperationException("You must be logged in.");
	    }

	    paging.validate();
	    // Unbounded unless the caller asks for a page: every existing client calls this endpoint without
	    // start or size, and PagingParameters' own 100 default would silently truncate them.
	    //
	    // There is deliberately no `limit` parameter. This method declared one (default 100) and never
	    // applied it, and at least one client library sends it when its caller passes one, so such a
	    // call returns everything today. Honouring it now would cut that call to `limit` rows with no
	    // offset to reach the rest (issue #167). An unknown query parameter is ignored, which is
	    // exactly what happened to `limit` before.
	    int size = paging.getSize(PagingParameters.UNBOUNDED_SIZE);

	    // One DAO and one statement for both types. Folders and networks used to be listed by two
	    // queries and appended, which gave the result no overall order and nothing to page over.
	    try (FolderDAO dao = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
	        return dao.listSharedItems(currentUserId, paging.getStart(), size);
	    }
	}


	/**
	 * Look up the current visibility for a file by type.
	 */

}