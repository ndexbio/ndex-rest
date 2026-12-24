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
package org.ndexbio.rest.services;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.jboss.resteasy.plugins.providers.multipart.InputPart;
import org.jboss.resteasy.plugins.providers.multipart.MultipartFormDataInput;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.RestoredFile;
import org.ndexbio.common.models.dao.ShortcutDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.common.util.NdexUUIDFactory;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.exceptions.ForbiddenOperationException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.NetworkConcurrentModificationException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.filters.BasicAuthenticationFilter;
import org.ndexbio.security.GoogleOpenIDAuthenticator;
import org.ndexbio.security.OAuthAuthenticator;
import org.ndexbio.task.NdexServerQueue;
import org.ndexbio.task.NdexSystemTask;
import org.ndexbio.task.SolrTaskDeleteFile;
import org.ndexbio.task.SolrTaskDeleteFiles;
import org.ndexbio.task.SolrTaskRebuildFileIdx;
import org.ndexbio.task.SolrTaskRebuildNetworkIdx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class NdexService
{
	public static final String NdexZipFlag = "NdexZipped";

	/**
	 * Swagger description shared by every endpoint of the removed group feature, v1 and v2, in
	 * whichever service it lives. One constant so they cannot drift apart: a reader landing on any of
	 * them has to learn both that the call answers 501 and where the group's data went.
	 *
	 * <p>It says REMOVED, not deprecated, on purpose. A deprecated endpoint (a network set one, say)
	 * still does its job; these do nothing but answer 501. OpenAPI has no "removed" flag, so the
	 * operations carry {@code deprecated = true} and the summary and this text say the rest.</p>
	 */
	protected static final String GROUPS_REMOVED_DESC =
			"**REMOVED, not just deprecated.** The NDEx group feature no longer exists, and this call "
			+ "always answers HTTP 501 (Not Implemented) whatever is sent to it. It stays registered only "
			+ "so that an old client gets a 501 instead of a 404. Every legacy group has been "
			+ "migrated to a **folder** with the same UUID, so a stored group id is a valid folder id. The "
			+ "folder holds a shortcut to each network the group could access. Use the v3 API functions to "
			+ "access it: GET /v3/files/folders/{folderid} for the folder, "
			+ "GET /v3/files/folders/{folderid}/list for its contents, and the /v3/files/sharing endpoints "
			+ "for who it is shared with.";
	
    protected HttpServletRequest _httpRequest;
    private static OAuthAuthenticator oauthAuthenticator = null;
    
	static Logger logger = LoggerFactory.getLogger(NdexService.class);

    
    /**************************************************************************
    * Injects the HTTP request into the base class to be used by
    * getLoggedInUser(). 
    * 
    * @param httpRequest The HTTP request injected by RESTEasy's context.
    **************************************************************************/
    public NdexService(HttpServletRequest httpRequest) {
        _httpRequest = httpRequest;
        
    }
    
  
    /**************************************************************************
    * Gets the authenticated user that made the request.
    * 
    * @return The authenticated user, or null if anonymous.
    **************************************************************************/
    protected User getLoggedInUser()
    {
        final Object user = _httpRequest.getAttribute("User");
        if (user != null)
            return (org.ndexbio.model.object.User)user;
        
        return null;
    }
    
    protected UUID getLoggedInUserId()
    {
        final Object user = _httpRequest.getAttribute("User");
        if (user != null)
            return ((org.ndexbio.model.object.User)user).getExternalId();
        
        return null;
    }
    
    protected void setZipFlag() {
    	_httpRequest.setAttribute(NdexZipFlag, Boolean.TRUE);
    }

    /**
     * Builds an HTTP 501 (Not Implemented) response in NDEx's standard JSON error shape.
     * Returned (not thrown) so callers can {@code throw notImplemented(...)} from methods
     * of any return type. Used by the retired group endpoints.
     */
    protected jakarta.ws.rs.WebApplicationException notImplemented(String message) {
    	NdexException e = new NdexException(message);
    	return new jakarta.ws.rs.WebApplicationException(
    			jakarta.ws.rs.core.Response.status(jakarta.ws.rs.core.Response.Status.NOT_IMPLEMENTED)
    				.entity(e.getNdexExceptionInJason())
    				.type("application/json").build());
    }

    protected InputStream getInputStreamFromRequest() throws IOException {
    		return _httpRequest.getInputStream();
    }
    
    public static OAuthAuthenticator getOAuthAuthenticator() {return oauthAuthenticator;}
    public static void setOAuthAuthenticator(OAuthAuthenticator a) {
    	oauthAuthenticator = a;
    }
    
	protected static UUID getUserIdFromBasicAuthString(String encodedAuthInfo) throws Exception {
		final String decodedAuthInfo = new String(Base64.getDecoder().decode(encodedAuthInfo));
		int idx = decodedAuthInfo.indexOf(":");
		if (idx == -1)
			throw new UnauthorizedOperationException("Malformed authorization value received.");

		String username = decodedAuthInfo.substring(0, idx);
		String password = decodedAuthInfo.substring(idx + 1);

		if (BasicAuthenticationFilter.getLDAPAuthenticator() != null) {
			if (!BasicAuthenticationFilter.getLDAPAuthenticator().authenticateUser(username, password)) {
				throw new UnauthorizedOperationException("Invalid username or password for AD authentication.");
			}
			try (UserDAO dao = new UserDAO()) {
				return dao.getUserByAccountName(username.toLowerCase(), true, true).getExternalId();
			}
		}
		try (UserDAO dao = new UserDAO()) {
			 return dao.authenticateUser(username.toLowerCase(), password).getExternalId();
		}

	}
	
	   protected static UUID storeRawNetworkFromStream(InputStream in, String fileName) throws IOException {
		   
		   UUID uuid = NdexUUIDFactory.INSTANCE.createNewNDExUUID();
		   String pathPrefix = Configuration.getInstance().getNdexRoot() + "/data/" + uuid.toString();
		   
		   //Create dir
		   java.nio.file.Path dir = Paths.get(pathPrefix);
		   Set<PosixFilePermission> perms =
				    PosixFilePermissions.fromString("rwxrwxr-x");
				FileAttribute<Set<PosixFilePermission>> attr =
				    PosixFilePermissions.asFileAttribute(perms);
		   Files.createDirectory(dir,attr);
		   
		   //write content to file
		   String cxFilePath = pathPrefix + "/" + fileName;
		   
		   try (OutputStream outputStream = new FileOutputStream(cxFilePath)) {
			   IOUtils.copy(in, outputStream);
			   outputStream.close();
		   } 
		   return uuid;
	   }

	   
	   protected static UUID storeRawNetworkFromMultipart (MultipartFormDataInput input, String fileName) throws IOException, BadRequestException {
		   Map<String, List<InputPart>> uploadForm = input.getFormDataMap();
	       			       
		   //Get file data to save
		   List<InputPart> inputParts = uploadForm.get("CXNetworkStream");
		   if (inputParts == null)
			   throw new BadRequestException("Field CXNetworkStream is not found in the POSTed Data.");
			 
		   byte[] bytes = new byte[8192];
		   UUID uuid = NdexUUIDFactory.INSTANCE.createNewNDExUUID();
		   String pathPrefix = Configuration.getInstance().getNdexRoot() + "/data/" + uuid.toString();
				   
		   //Create dir
		   java.nio.file.Path dir = Paths.get(pathPrefix);
		   Set<PosixFilePermission> perms =
						    PosixFilePermissions.fromString("rwxrwxr-x");
		   FileAttribute<Set<PosixFilePermission>> attr =
						    PosixFilePermissions.asFileAttribute(perms);
		   Files.createDirectory(dir,attr);
				   
		   //write content to file
		   String cxFilePath = pathPrefix + "/" + fileName;
		   try (FileOutputStream out = new FileOutputStream (cxFilePath ) ){     
			   for (InputPart inputPart : inputParts) {
				     // convert the uploaded file to inputstream and write it to disk
				   org.jboss.resteasy.plugins.providers.multipart.MultipartInputImpl.PartImpl p =
				        	(org.jboss.resteasy.plugins.providers.multipart.MultipartInputImpl.PartImpl) inputPart;
				   try (InputStream inputStream = p.getBody()) {
				              
				       int read = 0;
				       while ((read = inputStream.read(bytes)) != -1) {
				            out.write(bytes, 0, read);
				       }
				   }
				               
			   }
		   }
		   return uuid; 
	   }
	   
	   
	   /**
	    * Caller should put this function in a try () ressource statement so that the NetworkDAO object can be 
	    * closed properly when an exception was thrown. 
	    * @param networkId
	    * @return
	 * @throws Exception 
	    */
	   protected NetworkDAO lockNetworkForUpdate(UUID networkId) throws Exception {
		   
			try (UserDAO dao = new UserDAO()) {
				   dao.checkDiskSpace(getLoggedInUserId());
			}
	    	
	        @SuppressWarnings("resource")
			NetworkDAO daoNew = Configuration.getInstance().getDAOFactory().getNetworkDAO() ;
	        User user = getLoggedInUser();
	           
		  	   if( daoNew.isReadOnly(networkId)) {
		  		    daoNew.close();
					throw new ForbiddenOperationException ("Error: Unable to update a read-only network.");				
				} 
				
				if ( !daoNew.isWriteable(networkId, user.getExternalId())) {
					daoNew.close();
			        throw new UnauthorizedOperationException("You do not have write permissions for this network.");
				} 
				
				if ( daoNew.networkIsLocked(networkId)) {
					daoNew.close();
					throw new NetworkConcurrentModificationException ();
			   } 
				
			try {
				daoNew.lockNetwork(networkId);
			} catch (SQLException sqlErr) {
				daoNew.close();
				throw new NdexException("Failed to lock network " + networkId.toString() + 
						". Cause: " + sqlErr.getMessage());
			} catch (NetworkConcurrentModificationException e) {
				daoNew.close();
				throw e;
			}
			
			return daoNew;
		   
	   }
	/**
	 * Index or reindex a file (folder, shortcut, or network) in Solr.
	 * @param fileId       UUID of the file
	 * @param user         the user performing the action (owner info for indexing)
	 * @param visibility   written onto the indexed document as its visibility field
	 * @param fileType     FOLDER, SHORTCUT, or NETWORK
	 * @param createOnly   if true, only create (no delete of old record first)
	 */
	protected void createFileIndex(UUID fileId, User user, VisibilityType visibility,
							 FileType fileType, boolean createOnly) throws SQLException, NdexException, IOException {

		createFileIndex(fileId, user.getExternalId(), user.getUserName(), visibility, fileType, createOnly, false);
	}
	protected void createFileIndex(UUID fileId, User user, VisibilityType visibility,
								   FileType fileType, boolean createOnly, boolean ignoreCxFiles) throws SQLException, NdexException, IOException {

		createFileIndex(fileId, user.getExternalId(), user.getUserName(), visibility, fileType, createOnly, ignoreCxFiles);
	}

	protected void createFileIndex(UUID fileId, UUID userId, String username, VisibilityType visibility,
							 FileType fileType, boolean createOnly, boolean ignoreCxFiles) throws SQLException, NdexException, IOException {
		NdexServerQueue.INSTANCE.addSystemTask(new SolrTaskRebuildFileIdx(
				fileId, userId, username, visibility, fileType, createOnly, ignoreCxFiles));
	}

	/**
	 * The task {@link #createFileIndex} queues for a file, built but neither stored nor queued.
	 *
	 * <p>{@code createFileIndex} stores its task on a connection of its own, after the request's
	 * change has been committed. If that insert fails the change stands, the request answers with an
	 * error, and nothing records that the file still has to be indexed. A request that must not be
	 * left like that builds its tasks with this, stores them in the transaction that makes the change
	 * ({@code NetworkDAO.storeTask}), and hands them over with {@link #queueStoredTasks} after the
	 * commit (issue #236).</p>
	 */
	protected NdexSystemTask newFileIndexTask(UUID fileId, User user, VisibilityType visibility,
			FileType fileType, boolean createOnly, boolean ignoreCxFiles) {
		return new SolrTaskRebuildFileIdx(fileId, user.getExternalId(), user.getUserName(), visibility, fileType,
				createOnly, ignoreCxFiles);
	}

	/**
	 * Hands tasks whose rows are already committed to the in-memory queue the task runner reads.
	 *
	 * <p>Call it only after the commit: the runner looks the task's row up by its id. Each task is
	 * handed over on its own. One that cannot be queued is logged and does not keep the others from
	 * being queued, and it does not fail the request, whose change is committed by then. Its row
	 * stays in the task table with the status QUEUED.</p>
	 */
	protected void queueStoredTasks(List<? extends NdexSystemTask> tasks) {
		for (NdexSystemTask task : tasks) {
			try {
				NdexServerQueue.INSTANCE.addSystemTaskToQueue(task);
			} catch (RuntimeException e) {
				logger.error("Task {} is stored but could not be handed to the task queue", task.getTaskId(), e);
			}
		}
	}
	/**
	 * Queues a search re-index for each file a trash operation brought back to life. Each document is
	 * rebuilt as its own owner, not as the caller: a restored folder can hold shortcuts and subfolders
	 * that belong to collaborators, and those documents record their owner's name.
	 */
	protected void reindexRestoredFiles(Collection<RestoredFile> files)
			throws SQLException, NdexException, IOException {
		for (RestoredFile f : files) {
			// createOnly=false: a large network's per-network query core was dropped when it was
			// trashed, and a core that somehow survived must be replaced rather than appended to.
			createFileIndex(f.id(), f.ownerId(), f.ownerName(), f.visibility(), f.type(), false, false);
		}
	}

	/**
	 * Removes the data directories of networks whose rows have been permanently deleted.
	 *
	 * <p>Called after the delete is committed: a failure here leaves files nothing refers to any more,
	 * which is recoverable, whereas removing the files first could leave a live row with no data. For
	 * the same reason a directory that cannot be removed is logged and skipped rather than failing a
	 * request whose database work is already done.</p>
	 */
	protected static void deleteNetworkFiles(Collection<UUID> networkIds) {
		String dataRoot = Configuration.getInstance().getNdexRoot() + "/data/";
		for (UUID networkId : networkIds) {
			try {
				FileUtils.deleteDirectory(new File(dataRoot + networkId.toString()));
			} catch (IOException | RuntimeException e) {
				logger.error("Failed to delete the data directory of permanently deleted network {}",
						networkId, e);
			}
		}
	}

	/**
	 * Finishes a permanent delete from the trash once its transaction is committed: the search
	 * documents and network files of what was removed, and a re-index of any network handed back to
	 * its owner. Shared by the trash endpoints and the retention sweep, so the three cannot drift.
	 *
	 * @param taskResource the id recorded on the queued index task — the purged item, or the user for
	 *                     a whole-bin purge
	 */
	protected void finishPurge(UUID taskResource, PurgeResult result) throws Exception {
		// Purging rows does not touch Solr, so clear the docs of everything removed or they linger
		// as unreachable hits forever (nothing will ever re-index over a deleted UUID).
		if (!result.purged().isEmpty()) {
			NdexServerQueue.INSTANCE.addSystemTask(new SolrTaskDeleteFiles(taskResource, result.purged()));
		}
		deleteNetworkFiles(result.purged().networks());
		reindexRestoredFiles(result.released());
	}

	protected void deleteFileIndex(UUID fileId) throws SQLException, NdexException, IOException {

		NdexServerQueue.INSTANCE.addSystemTask(new SolrTaskDeleteFile(fileId));
	}
	protected void deleteFileIndex(UUID fileId, boolean globalIdxOnly,
								   FileType fileType) throws SQLException, NdexException, IOException {

		NdexServerQueue.INSTANCE.addSystemTask(new SolrTaskDeleteFile(fileId, globalIdxOnly, fileType));
	}

	protected VisibilityType getVisibilityForFile(UUID fileId, FileType fileType) throws Exception {
		switch (fileType) {
			case FOLDER:
				try (FolderDAO dao = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
					return dao.getFolderVisibility(fileId);
				}
			case NETWORK:
				try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
					return dao.getNetworkVisibility(fileId);
				}
			case SHORTCUT:
				try (ShortcutDAO dao = Configuration.getInstance().getDAOFactory().getShortcutDAO()) {
					return dao.getShortcutVisibility(fileId);
				}
			default:
				throw new NdexException("Unknown file type: " + fileType);
		}
	}

}
