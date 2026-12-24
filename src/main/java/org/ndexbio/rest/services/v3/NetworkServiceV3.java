package org.ndexbio.rest.services.v3;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;

import org.apache.commons.io.FileUtils;
import org.apache.solr.client.solrj.SolrServerException;
import org.jboss.resteasy.plugins.providers.multipart.InputPart;
import org.jboss.resteasy.plugins.providers.multipart.MultipartFormDataInput;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.common.persistence.CX2NetworkLoader;
import org.ndexbio.common.util.NdexUUIDFactory;
import org.ndexbio.common.util.Util;
import org.ndexbio.cx2.aspect.element.core.CxAspectElement;
import org.ndexbio.cx2.aspect.element.core.CxAttributeDeclaration;
import org.ndexbio.cx2.aspect.element.core.CxEdge;
import org.ndexbio.cx2.aspect.element.core.CxMetadata;
import org.ndexbio.cx2.aspect.element.core.CxNode;
import org.ndexbio.cx2.aspect.element.core.DeclarationEntry;
import org.ndexbio.cx2.io.CX2AspectWriter;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.network.NetworkSummaryV3;
import org.ndexbio.model.object.network.NetworkSummary;
import org.ndexbio.model.object.network.NetworkSummaryFormat;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.filters.BasicAuthenticationFilter;
import org.ndexbio.rest.services.NdexService;
import org.ndexbio.rest.services.v3.files.FolderWriteGuard;
import org.ndexbio.task.CX2NetworkLoadingTask;
import org.ndexbio.task.NdexServerQueue;
import org.ndexbio.task.SolrTaskDeleteFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

@Path("/v3/networks")
public class NetworkServiceV3  extends NdexService {
	protected static Logger accLogger = LoggerFactory.getLogger(BasicAuthenticationFilter.accessLoggerName);
	
	static private final String readOnlyParameter = "readOnly";

	public NetworkServiceV3(@Context HttpServletRequest httpRequest
			) {
		super(httpRequest);
	}

	
	@PermitAll
	@GET
	@Path("/{networkid}")
	@Operation(summary = "Get Network in CX2 format", description = "Returns the specified network in CX2 format. This is performed as a monolithic operation, so it is typically advisable for applications to first use the getNetworkSummary method to check the node and edge counts for a network before retrieving the network. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")

	public Response getCX2Network(	@PathParam("networkid") final String networkId,
			@QueryParam("download") boolean isDownload,
			@QueryParam("accesskey") String accessKey,
			@QueryParam("id_token") String id_token,
			@QueryParam("auth_token") String auth_token)
			throws Exception {
    	
    	String title = null;
    	try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
    		UUID networkUUID = UUID.fromString(networkId);
    		if ( !dao.hasCX2(networkUUID)) {
    			throw new ObjectNotFoundException("CX2 network is not available for this network. ");
    		}
     		UUID userId = getLoggedInUserId();
    		if ( userId == null ) {
    			if ( auth_token != null) {
    				userId = getUserIdFromBasicAuthString(auth_token);
    			} else if ( id_token !=null) {
    				if ( getOAuthAuthenticator() == null)
    					throw new UnauthorizedOperationException("Google OAuth is not enabled on this server.");
    				userId = getOAuthAuthenticator().getUserUUIDByIdToken(id_token);
    			}
    		}
    		if ( ! dao.isReadable(networkUUID, userId) && (!dao.accessKeyIsValid(networkUUID, accessKey))) 
                throw new UnauthorizedOperationException("User doesn't have read access to this network.");
    		
    		title = dao.getNetworkName(networkUUID);
    	}
  
		String cxFilePath = Configuration.getInstance().getNdexRoot() + "/data/" + networkId + "/"+ CX2NetworkLoader.cx2NetworkFileName;

    	try {
			FileInputStream in = new FileInputStream(cxFilePath)  ;
		
		//	setZipFlag();
			ResponseBuilder r = Response.ok();
			if (isDownload) {
				if (title == null || title.length() < 1) {
					title = networkId;
				}
				title.replace('"', '_');
				r.header("Content-Disposition", "attachment; filename=\"" + title + ".cx2\"");
				r.header("Access-Control-Expose-Headers", "Content-Disposition");
			}
			return 	r.type(isDownload ? MediaType.APPLICATION_OCTET_STREAM_TYPE : MediaType.APPLICATION_JSON_TYPE)
					.entity(in).build();
		} catch (IOException e) {
			throw new NdexException ("Ndex server IO error: " + e.getMessage());
		}
		
	}  
	
	
	
	@PermitAll
	@GET
	@Path("/{networkid}/aspects")
	@Produces("application/json")
	@Operation(summary = "Get Network CX2 Aspect Metadata", description = "Returns the CX2 aspect metadata for the network specified by networkid. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")
	public List<CxMetadata>  getCX2Metadata(	@PathParam("networkid") final String networkId,
			@QueryParam("accesskey") String accessKey)
			throws Exception {

    	UUID networkUUID = UUID.fromString(networkId);

		try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO() ) {
			if ( dao.isReadable(networkUUID, getLoggedInUserId()) || dao.accessKeyIsValid(networkUUID, accessKey)) {
				List<CxMetadata> mdc = dao.getCx2MetaDataList(networkUUID);
		    	return mdc;
		}
			throw new UnauthorizedOperationException("User doesn't have access to this network.");
		}
	}
	
	@PermitAll
	@GET
	@Path("/{networkid}/aspects/edges")
	@Operation(summary = "Get Network Edges (CX2)", description = "Returns the edge aspect of the network specified by networkid in CX2 format. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")
	public Response getEdges (
			@PathParam("networkid") final String networkId,
			@DefaultValue("first") @QueryParam("method") String method,
			@DefaultValue("-1") @QueryParam("size") int limit,
			@QueryParam("accesskey") String accessKey ) throws Exception {
		if ( method.equalsIgnoreCase("first"))
			return getAspectElements(networkId, CxEdge.ASPECT_NAME, limit, accessKey);
		else if ( !method.equalsIgnoreCase("random"))
			throw new NdexException ("Method " + method + " is not supported in this function.");
		else {
			if ( limit <=0)
				throw new NdexException ("size parameter has to be greater than 0 when getting random edges.");
			
			UUID networkUUID = UUID.fromString(networkId);
	    	
	    	try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
	    		if ( !dao.isReadable(networkUUID, getLoggedInUserId()) && 
	    				! dao.accessKeyIsValid(networkUUID, accessKey)) {
	    			throw new UnauthorizedOperationException("User doesn't have access to this network.");
	    		}
	    		long edgeCount = dao.getNetworkEdgeCount(networkUUID);
	    		TreeSet<Long> positions = Util.generateRandomId(limit, edgeCount);
	    		
	    		File cx2AspectDir = new File (Configuration.getInstance().getNdexRoot() + "/data/" + networkId 
	    				+ "/" + CX2NetworkLoader.cx2AspectDirName);

	    		FileInputStream in = null;
				try {
					in = new FileInputStream(cx2AspectDir + "/" + CxEdge.ASPECT_NAME);
					   
					PipedInputStream pin = new PipedInputStream();
					PipedOutputStream out;
							
					try {
						out = new PipedOutputStream(pin);
					} catch (IOException e) {
						try {
							pin.close();
							in.close();
						} catch (IOException e1) {
							e1.printStackTrace();
						}
						throw new NdexException("IOExcetion when creating the piped output stream: "+ e.getMessage());
					}
							
						new CX2RandomEdgeWriterThread(out,in, positions).start();
					//	logger.info("[end: Return get one aspect in network {}]", networkId);
						return 	Response.ok().type(MediaType.APPLICATION_JSON_TYPE).entity(pin).build();
					
				} catch (@SuppressWarnings("unused") FileNotFoundException e) {
						throw new ObjectNotFoundException("Aspect edges is not found in this network.");
				}
	    	}	
		}
	}

	
	@PermitAll
	@GET
	@Path("/{networkid}/aspects/{aspectname}")
	@Operation(summary = "Get a Network Aspect (CX2)", description = "Returns the elements of the specified aspect from the network specified by networkid in CX2 format. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")
	public Response getAspectElements(	@PathParam("networkid") final String networkId,
			@PathParam("aspectname") final String aspectName,
			@DefaultValue("-1") @QueryParam("size") int limit,
			@QueryParam("accesskey") String accessKey ) throws Exception
		 {

    	UUID networkUUID = UUID.fromString(networkId);
    	
    	try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
    		if ( !dao.isReadable(networkUUID, getLoggedInUserId()) && 
    				! dao.accessKeyIsValid(networkUUID, accessKey)) {
    			throw new UnauthorizedOperationException("User doesn't have access to this network.");
    		}
    		
    		File cx2AspectDir = new File (Configuration.getInstance().getNdexRoot() + "/data/" + networkId 
    				+ "/" + CX2NetworkLoader.cx2AspectDirName);
    		
			FileInputStream in = null;
			try {
				in = new FileInputStream(cx2AspectDir + "/" + aspectName);
				if ( limit <= 0) {
						return 	Response.ok().type(MediaType.APPLICATION_JSON_TYPE).entity(in).build();
			    } 
				   
				PipedInputStream pin = new PipedInputStream();
				PipedOutputStream out;
						
				try {
					out = new PipedOutputStream(pin);
				} catch (IOException e) {
					try {
						pin.close();
						in.close();
					} catch (IOException e1) {
						e1.printStackTrace();
					}
					throw new NdexException("IOExcetion when creating the piped output stream: "+ e.getMessage());
				}
						
					new CX2AspectElementsWriterThread(out,in, aspectName, limit).start();
				//	logger.info("[end: Return get one aspect in network {}]", networkId);
					return 	Response.ok().type(MediaType.APPLICATION_JSON_TYPE).entity(pin).build();
				
			} catch (FileNotFoundException e) {
					throw new ObjectNotFoundException("Aspect "+ aspectName + " is not found in this network.");
			}
		
    	}

	}  

	private class CX2AspectElementsWriterThread extends Thread {
		private OutputStream o;
	//	private String networkId;
		private FileInputStream in;
		private String aspect;
		private int limit;
		public CX2AspectElementsWriterThread (OutputStream out, FileInputStream inputStream, String aspectName, int limit) {
			o = out;
		//	this.networkId = networkId;
			aspect = aspectName;
			this.limit = limit;
			in = inputStream;
		}
		
		@Override
		public void run() {

			try {
				ObjectMapper om = new ObjectMapper();
				Iterator<CxAspectElement<?>> it = om.readerFor(CxAspectElement.getCxClassFromAspectName(aspect)).readValues(in);
				
				try (CX2AspectWriter<CxAspectElement<?>> wtr = new CX2AspectWriter<>(o)) {
					for ( int i = 0 ; i < limit && it.hasNext() ; i++) {
						wtr.writeCXElement(it.next());
					}
				}
			} catch (IOException e) {
				accLogger.error("IOException in CX2AspectElementWriterThread: " + e.getMessage());
			} catch (Exception e1) {
				accLogger.error("Ndex exception: " + e1.getMessage());
			} finally {
				try {
					o.flush();
					o.close();
				} catch (IOException e) {
					accLogger.error("Failed to close outputstream in CX2ElementWriterWriterThread");
					e.printStackTrace();
				}
			} 
		}
		
	}


	private class CX2RandomEdgeWriterThread extends Thread {
		private OutputStream o;
	//	private String networkId;
		private FileInputStream in;
		private TreeSet<Long> positions;
		public CX2RandomEdgeWriterThread (OutputStream out, FileInputStream inputStream, TreeSet<Long> positions) {
			o = out;
		//	this.networkId = networkId;
			this.positions = positions;
			in = inputStream;
		}
		
		@Override
		public void run() {

			try {
				ObjectMapper om = new ObjectMapper();
				Iterator<CxEdge> it = om.readerFor(CxEdge.class).readValues(in);
				
				Long currentPosition = positions.pollFirst();
				long counter = 0;
				try (CX2AspectWriter<CxEdge> wtr = new CX2AspectWriter<>(o)) {
					while ( it.hasNext()) {
						CxEdge currentEdge = it.next();
						if ( currentPosition.longValue() == counter) {
							wtr.writeCXElement(currentEdge);
							if (positions.size() ==0)
								break;
							
							currentPosition = positions.pollFirst();
						}
						counter ++;						
					}
				}
			} catch (IOException e) {
				accLogger.error("IOException in CX2AspectElementWriterThread: " + e.getMessage());
			} catch (Exception e1) {
				accLogger.error("Ndex exception: " + e1.getMessage());
			} finally {
				try {
					o.flush();
					o.close();
				} catch (IOException e) {
					accLogger.error("Failed to close outputstream in CX2ElementWriterWriterThread");
					e.printStackTrace();
				}
			} 
		}
		
	}
	
	
	
	   @POST	   
	   @Path("")
	   @Produces("application/json")
	   @Consumes(MediaType.APPLICATION_JSON)
	   @Operation(summary = "Creates CX2 network",
			      description = "Submits request to create [CX2](https://cytoscape.org/cx/cx2/specification/cytoscape-exchange-format-specification-(version-2)/) Network on server.<br/> "
						  + "The [CX2](https://cytoscape.org/cx/cx2/specification/cytoscape-exchange-format-specification-(version-2)/) Network "
						  + "should be passed as body of this request in [CX2 JSON format](https://cytoscape.org/cx/cx2/specification/cytoscape-exchange-format-specification-(version-2)/)<br/><br/>"
						  + "**NOTE:** Network may not be accessible while server performs validation and indexing.<br/>To check status call *v3/networks/{networkid}/summary*",
				  requestBody = @RequestBody(description="CX2 Network in JSON format", required=true, 
						                     content=@Content(mediaType="application/json",
													          schema = @Schema(example="[{\"CXVersion\": \"2.0\", \"hasFragments\": false}, {\"metaData\": [{\"elementCount\": 1, \"name\": \"attributeDeclarations\"}, {\"elementCount\": 2, \"name\": \"nodes\"}, {\"elementCount\": 1, \"name\": \"edges\"}]}, {\"attributeDeclarations\": [{\"nodes\": {\"name\": {\"d\": \"string\"}, \"age\": {\"d\": \"integer\"}}, \"edges\": {\"weight\": {\"d\": \"double\"}}}]}, {\"nodes\": [{\"id\": 0, \"v\": {\"name\": \"node 1\", \"age\": 5}}, {\"id\": 1, \"v\": {\"name\": \"node 2\", \"age\": 10}}]}, {\"edges\": [{\"id\": 0, \"s\": 0, \"t\": 1, \"v\": {\"weight\": 0.3}}]}, {\"status\": [{\"error\": \"\", \"success\": true}]}]"))),
				  responses = {
					  @ApiResponse(responseCode = "201", description = "CX2 Network created successfully",
							       headers = @Header(name = "location", description = "URL containing resource generated by this request"),
							       content = @Content(mediaType = "application/json", 
										              schema = @Schema(implementation = NdexObjectUpdateStatus.class)))
				  })
	   public Response createNetworkJson( 
			   @Parameter(description="Can be set to **PUBLIC** (visible to all) or **PRIVATE** (visibile to only user and is default if not set)", example="PUBLIC") @QueryParam("visibility") String visibilityStr,
			   @Parameter(description="Additional fields to index on network. **DO NOT USE, NOT IMPLEMENTED YET**") @QueryParam("indexedfields") String fieldListStr, // comma separated list
			   @Parameter(description="UUID of the parent folder. If provided, the network will be created in this folder. You must own the folder or hold WRITE on it, granted on the folder itself or inherited from a folder above it; otherwise the request is refused with 401. A folder that does not exist or is in the trash is refused the same way, including one moved to the trash while the upload is running; a refused upload stores nothing.") @QueryParam("folderId") String folderIdStr
			   ) throws Exception
	   {
	   
		   VisibilityType visibility = null;
		   if ( visibilityStr !=null) {
			   visibility = VisibilityType.valueOf(visibilityStr);
		   }
		   
		   Set<String> extraIndexOnNodes = null;
		   if ( fieldListStr != null) {
			   extraIndexOnNodes = new HashSet<>(10);
			   for ( String f: fieldListStr.split("\\s*,\\s*") ) {
				   extraIndexOnNodes.add(f);
			   }
		   }
		   try (UserDAO dao = Configuration.getInstance().getDAOFactory().getUserDAO()) {
			   dao.checkDiskSpace(getLoggedInUserId());
		   }

		   // Authorize the destination before storing anything, so a rejected request creates no network.
		   UUID folderId = resolveWritableTargetFolder(folderIdStr);

		   try (InputStream in = this.getInputStreamFromRequest()) {
			   UUID uuid = storeRawNetworkFromStream(in, CX2NetworkLoader.cx2NetworkFileName);
			   return processRawCX2Network(visibility, extraIndexOnNodes, uuid, folderId);

		   }

	   	}
	   
	   /**
	    * Rejects placement into a folder the caller may not write to.
	    *
	    * <p>Previously {@code ?folderId=} was applied with no authorization at all, so a network could be
	    * planted in any folder by UUID — including a stranger's. The rule is the one every route that
	    * puts an item into a folder applies: see {@link FolderWriteGuard}.</p>
	    *
	    * <p>Called before the network is created so an unauthorized request leaves nothing behind.</p>
	    *
	    * @return the parsed folder id, or null when no placement was requested
	    */
	   private UUID resolveWritableTargetFolder(String folderIdStr) throws Exception {
		   if (folderIdStr == null || folderIdStr.isEmpty())
			   return null;

		   UUID folderId;
		   try {
			   folderId = UUID.fromString(folderIdStr);
		   } catch (IllegalArgumentException e) {
			   throw new BadRequestException("Invalid folderId: " + folderIdStr);
		   }

		   FolderWriteGuard.requireWritable(folderId, getLoggedInUserId());
		   return folderId;
	   }

	   /**
	    * Creates the database entry for an uploaded CX2 network whose file is already stored, and
	    * puts it in {@code folderId}, in one transaction.
	    *
	    * <p>The folder was authorized before the upload was stored
	    * ({@link #resolveWritableTargetFolder}), and storing takes long enough for the folder to have
	    * been moved to the trash, or the caller's access to it withdrawn, since. So the answer is
	    * established again here and the folder is locked until the commit. That comes first because
	    * inserting the network locks the owner's row through the storage trigger, and a forced
	    * delete of the folder takes those two locks folder first.</p>
	    *
	    * <p>The entry and its folder used to be two commits, so a network could be left at the top
	    * level of the account when the second failed.</p>
	    *
	    * <p>The stored upload is removed whenever this method fails before its commit, whatever the
	    * reason: the folder check, the connection, or any statement. The transaction is rolled back
	    * then, so no network would refer to the file. It used to be removed only when the folder
	    * check answered no, and every other failure left it on disk (issue #241). If the commit
	    * itself fails the file is kept, because it is then not known whether the row was written.
	    * Copying a network follows the same rule
	    * ({@code NetworkFileTypeHandler.createNetworkEntryAndFiles}).</p>
	    *
	    * <p>Because a failure here deletes {@code data/<uuid>}, this method and
	    * {@link #processRawCX2Network} must only ever be given the UUID that
	    * {@code storeRawNetworkFromStream} or {@code storeRawNetworkFromMultipart} returned to the
	    * same request. Those create the directory and fail if it exists, so it holds this upload
	    * and nothing else. With the UUID of an existing network the insert fails on the duplicate
	    * key and the cleanup would delete that network's files. Both methods are private for that
	    * reason. A public {@code processRawCX2Network(visibility, extraIndexOnNodes, uuid)} that
	    * took the UUID from its caller was removed with this change; nothing called it.</p>
	    *
	    * @param uuid the UUID the upload was stored under by this request; see above
	    * @param folderId the folder to create the network in, or null for the top level
	    * @throws UnauthorizedOperationException if the folder can no longer be written to. Nothing is
	    *         created and the stored upload is removed.
	    */
	   private NdexObjectUpdateStatus createNetworkEntryInFolder(UUID uuid, long fileSize, UUID folderId)
			   throws Exception {
		   User user = getLoggedInUser();

		   NetworkDAO opened;
		   try {
			   opened = Configuration.getInstance().getDAOFactory().getNetworkDAO();
		   } catch (Exception e) {
			   // No connection, so no network row will ever refer to the stored upload.
			   discardStoredUpload(uuid);
			   throw e;
		   }

		   try (NetworkDAO dao = opened) {
			   NdexObjectUpdateStatus status;
			   try {
				   if (!dao.lockFolderIfWritable(folderId, user.getExternalId())) {
					   throw FolderWriteGuard.denied();
				   }
				   status = dao.CreateEmptyNetworkEntry(uuid, user.getExternalId(),
						   user.getUserName(), fileSize, null, CX2NetworkLoader.cx2Format);
				   if (folderId != null) {
					   dao.setNetworkFolder(uuid, folderId);
				   }
			   } catch (Exception e) {
				   // Nothing is committed yet: the network row goes when this transaction is rolled
				   // back, so the stored upload would belong to no network.
				   discardStoredUpload(uuid);
				   throw e;
			   }
			   // Outside the cleanup above on purpose. If the commit itself fails it is not known
			   // whether the row was written, and a file nothing refers to is recoverable where a
			   // network with no file is not.
			   dao.commit();
			   return status;
		   }
	   }

	   /** Removes the data directory of an upload whose network entry will not be committed. */
	   private static void discardStoredUpload(UUID uuid) {
		   FileUtils.deleteQuietly(new File(Configuration.getInstance().getNdexRoot() + "/data/" + uuid));
	   }

	   private Response processRawCX2Network(VisibilityType visibility, Set<String> extraIndexOnNodes, UUID uuid, UUID folderId)
				throws SQLException, NdexException, IOException, ObjectNotFoundException, JsonProcessingException,
				URISyntaxException, Exception {
		   
		   String uuidStr = uuid.toString();
			   accLogger.info("[data]\t[uuid:" +uuidStr + "]" );
		   
		   String urlStr = Configuration.getInstance().getHostURI() +"/v3/networks/"+ uuidStr;
		   
		   String cxFileName = Configuration.getInstance().getNdexRoot() + "/data/" + uuidStr + "/" + CX2NetworkLoader.cx2NetworkFileName;
		   long fileSize = new File(cxFileName).length();

		   // create entry in db. 
		   NdexObjectUpdateStatus status = createNetworkEntryInFolder(uuid, fileSize, folderId);
	       
	       NdexServerQueue.INSTANCE.addSystemTask(new CX2NetworkLoadingTask(uuid, false, visibility, extraIndexOnNodes));		   
		   URI l = new URI (urlStr);
		   ObjectMapper om = new ObjectMapper();

		   return Response.created(l).header("Access-Control-Expose-Headers", "Location")
				   .entity(om.writeValueAsString(status)).build();
		}
		
		
		@POST

		@Path("")
		@Produces("application/json")
		@Consumes("multipart/form-data")
		public Response createCX2Network(MultipartFormDataInput input, @QueryParam("visibility") String visibilityStr,
				@QueryParam("indexedfields") String fieldListStr, // comma seperated list
				@QueryParam("folderId") String folderIdStr
		) throws Exception {

			VisibilityType visibility = null;
			if (visibilityStr != null) {
				visibility = VisibilityType.valueOf(visibilityStr);
			}

			Set<String> extraIndexOnNodes = null;
			if (fieldListStr != null) {
				extraIndexOnNodes = new HashSet<>(10);
				for (String f : fieldListStr.split("\\s*,\\s*")) {
					extraIndexOnNodes.add(f);
				}
			}
			try (UserDAO dao = Configuration.getInstance().getDAOFactory().getUserDAO()) {
				dao.checkDiskSpace(getLoggedInUserId());
			}

			// Authorize the destination before storing anything, so a rejected request creates no network.
			UUID folderId = resolveWritableTargetFolder(folderIdStr);

			UUID uuid = storeRawNetworkFromMultipart(input, CX2NetworkLoader.cx2NetworkFileName);
			return processRawCX2Network(visibility, extraIndexOnNodes, uuid, folderId);

		}
		
		
	    @PUT
	    @Path("/{networkid}")
		@Operation(summary = "Update a Network", description = "Update the specified network with new content, based on CX2 data. If the content type is multipart/form-data, the CX2 data is in the CXNetworkStream field of PUTed multipart/form-data.  If the content type is application/json, the CX data is in the payload. Errors if the CX data is not provided Errors if the UUID does not correspond to an existing network on the NDEx Server for which the authenticated user owns or for which they have WRITE permission.")
	    @Consumes(MediaType.APPLICATION_JSON)
	    @Produces("application/json")

    public NdexObjectUpdateStatus updateNetworkJson(final @PathParam("networkid") String networkIdStr,
    		 @QueryParam("visibility") String visibilityStr,
		 @QueryParam("extranodeindex") String fieldListStr // comma seperated list
    		) throws Exception
    {
        return updateNetworkFromInputStream(networkIdStr, getInputStreamFromRequest(), visibilityStr, fieldListStr);
    }
	    
	    
	    @PUT
	    @Path("/{networkid}")
	    @Consumes("multipart/form-data")
	    @Produces("application/json")

    public NdexObjectUpdateStatus updateCX2Network(final @PathParam("networkid") String networkIdStr,
    		 @QueryParam("visibility") String visibilityStr,
		 @QueryParam("extranodeindex") String fieldListStr, // comma seperated list
    		MultipartFormDataInput input) throws Exception
    {
        List<InputPart> parts = input.getFormDataMap().get("CXNetworkStream");
        if (parts == null || parts.isEmpty())
            throw new BadRequestException("Field CXNetworkStream is not found in the POSTed Data.");

        List<InputStream> streams = new ArrayList<>();
        for (InputPart part : parts)
            streams.add(part.getBody(InputStream.class, null));

        InputStream reassembled = new SequenceInputStream(Collections.enumeration(streams));
        return updateNetworkFromInputStream(networkIdStr, reassembled, visibilityStr, fieldListStr);
    }



	public NdexObjectUpdateStatus updateNetworkFromInputStream(
			String networkIdStr,
			InputStream cx2Stream,
			String visibilityStr,
			String fieldListStr) throws Exception {

		VisibilityType visibility = visibilityStr != null ? VisibilityType.valueOf(visibilityStr) : null;

		Set<String> extraIndexOnNodes = null;
		if (fieldListStr != null) {
			extraIndexOnNodes = new HashSet<>(10);
			for (String f : fieldListStr.split("\\s*,\\s*"))
				extraIndexOnNodes.add(f);
		}

		UUID networkId = UUID.fromString(networkIdStr);
		NdexObjectUpdateStatus s;
		try (NetworkDAO daoNew = lockNetworkForUpdate(networkId)) {
			try (InputStream in = cx2Stream) {
				UUID tmpNetworkId = storeRawNetworkFromStream(in, CX2NetworkLoader.cx2NetworkFileName);
				s = updateCx2NetworkFromSavedFile(networkId, daoNew, tmpNetworkId);
			} catch (SQLException | NdexException | IOException e) {
				daoNew.rollback();
				daoNew.unlockNetwork(networkId);
				throw e;
			}
		}
		NdexServerQueue.INSTANCE.addSystemTask(new CX2NetworkLoadingTask(networkId, true, visibility, extraIndexOnNodes));
		return s;
	}

	public NdexObjectUpdateStatus createNetworkFromInputStream(
			InputStream cx2Stream,
			String visibilityStr,
			String extraNodeIndexStr,
			String folderIdStr) throws Exception {

		VisibilityType visibility = visibilityStr != null ? VisibilityType.valueOf(visibilityStr) : null;

		Set<String> extraIndexOnNodes = null;
		if (extraNodeIndexStr != null) {
			extraIndexOnNodes = new HashSet<>(10);
			for (String f : extraNodeIndexStr.split("\\s*,\\s*"))
				extraIndexOnNodes.add(f);
		}

		try (UserDAO dao = Configuration.getInstance().getDAOFactory().getUserDAO()) {
			dao.checkDiskSpace(getLoggedInUserId());
		}

		// Authorize the destination before storing anything, so a rejected request creates no network.
		UUID targetFolderId = resolveWritableTargetFolder(folderIdStr);

		UUID uuid = storeRawNetworkFromStream(cx2Stream, CX2NetworkLoader.cx2NetworkFileName);
		String uuidStr = uuid.toString();
		accLogger.info("[data]\t[uuid:" + uuidStr + "]");

		String cxFileName = Configuration.getInstance().getNdexRoot() + "/data/" + uuidStr
				+ "/" + CX2NetworkLoader.cx2NetworkFileName;
		long fileSize = new File(cxFileName).length();

		NdexObjectUpdateStatus status = createNetworkEntryInFolder(uuid, fileSize, targetFolderId);

		NdexServerQueue.INSTANCE.addSystemTask(
				new CX2NetworkLoadingTask(uuid, false, visibility, extraIndexOnNodes));
		return status;
	}

		private static NdexObjectUpdateStatus updateCx2NetworkFromSavedFile(UUID networkId, NetworkDAO daoNew,
				UUID tmpNetworkId) throws SQLException, NdexException, IOException, JsonParseException,
				JsonMappingException, ObjectNotFoundException {
			String cxFileName = Configuration.getInstance().getNdexRoot() + "/data/" + tmpNetworkId.toString()
					+ "/" + CX2NetworkLoader.cx2NetworkFileName;
			long fileSize = new File(cxFileName).length();

			NdexObjectUpdateStatus status = daoNew.clearNetworkSummary(networkId, fileSize);

			java.nio.file.Path src = Paths
					.get(Configuration.getInstance().getNdexRoot() + "/data/" + tmpNetworkId);
			java.nio.file.Path tgt = Paths
					.get(Configuration.getInstance().getNdexRoot() + "/data/" + networkId);
			FileUtils.deleteDirectory(
					new File(Configuration.getInstance().getNdexRoot() + "/data/" + networkId));
			Files.move(src, tgt, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

			daoNew.commit();
			return status;
		}

		
		@PermitAll
		@GET
		@Path("/{networkid}/export")
		@Operation(summary = "Export nodes or edges in TSV format", description = "Returns the nodes or edges of this network specified by networkid in TSV format. Content type of the response is text/tab-separated-values. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")

		public Response exportTSVText( 
				@PathParam("networkid") final String networkId,
				@QueryParam("accesskey") String accessKey,
				@DefaultValue("node")  @QueryParam("type") String type,
				@DefaultValue("true")  @QueryParam("header") boolean includeHeader,
				@DefaultValue(",")  @QueryParam("listdelimiter") String listDelimiter,
				@DefaultValue("id")  @QueryParam("nodekey") String nodeKey,
				@QueryParam("nodeattributes") String nodeAttrStr,
				@QueryParam("edgeattributes") String edgeAttrStr,
				@DefaultValue("false")  @QueryParam("quotestringinlist") boolean quoteStringInList
				) throws Exception {
			
			if  (!type.equals("node") && !type.equals("edge") )
				throw new BadRequestException("Parameter \"type\" can only be 'node' or 'edge'.");	
			
			UUID networkUUID = UUID.fromString(networkId);
	    	
	    	try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
	    		if ( !dao.isReadable(networkUUID, getLoggedInUserId()) && 
	    				! dao.accessKeyIsValid(networkUUID, accessKey)) {
	    			throw new UnauthorizedOperationException("User doesn't have access to this network.");
	    		}
	    		
	    		CxAttributeDeclaration attrDecls = Utilities.getAttributeDecls( networkUUID);
		 		String[] nodeAttrs = ( nodeAttrStr == null ) ? null : nodeAttrStr.split(",");
	    		String[] edgeAttrs = edgeAttrStr == null? null: edgeAttrStr.split(",");
	    		
	    		//Check if all attributes are valid, and check if listDelimiter contains '"'.
	    		if ( nodeAttrs !=null) {
	    			if ( attrDecls == null)
	    				throw new UnauthorizedOperationException("This network doesn't have node attributes");
	    			
	    			Map<String,DeclarationEntry> decls = attrDecls.getAttributesInAspect(CxNode.ASPECT_NAME);
	    			if ( decls == null)
	    				throw new UnauthorizedOperationException("This network doesn't have node attributes");
	    			for ( String nAttr : nodeAttrs) {
	    				if ( !decls.containsKey(nAttr))
	    					throw new UnauthorizedOperationException( CxNode.ASPECT_NAME + " aspect doesn't have attribute " + nAttr);
	    			}
	    		}
	    		if ( edgeAttrs !=null) {
	    			if ( attrDecls == null)
	    				throw new UnauthorizedOperationException("This network doesn't have edge attributes");
	    		
	    			Map<String,DeclarationEntry> decls = attrDecls.getAttributesInAspect(CxEdge.ASPECT_NAME);
	    			if ( decls == null)
	    				throw new UnauthorizedOperationException("This network doesn't have edge attributes");
	    			for ( String eAttr : edgeAttrs) {
	    				if ( !decls.containsKey(eAttr))
	    					throw new UnauthorizedOperationException( CxEdge.ASPECT_NAME + " aspect doesn't have attribute " + eAttr);
	    			}
	    		}
	    		
	    		if ( listDelimiter.indexOf('"') != -1)
	    			throw new UnauthorizedOperationException("listdelimiter parameter can't contain '\"'\".");
	    		
	    		if ( !nodeKey.equals("id")) {
	    			if ( attrDecls == null )
	    				throw new UnauthorizedOperationException("This network doesn't have node attributes");
	    			Map<String,DeclarationEntry> decls = attrDecls.getAttributesInAspect(CxNode.ASPECT_NAME);
	    			if ( decls == null)
	    				throw new UnauthorizedOperationException("This network doesn't have node attributes");
	    			if ( !decls.containsKey(nodeKey))
	    				throw new UnauthorizedOperationException( CxNode.ASPECT_NAME + " aspect doesn't have attribute " + nodeKey);
	    		}
	    		
				PipedInputStream in = new PipedInputStream();
				 
				PipedOutputStream out;
				
		 		try {
					out = new PipedOutputStream(in);
				} catch (IOException e) {
					in.close();
					throw new NdexException("IOExcetion when creating the piped output stream: "+ e.getMessage());
				}
		 		
		 		
	    		new TSVWriterThread(out, networkUUID, attrDecls, type, includeHeader, listDelimiter, nodeKey, 
	    				nodeAttrs, edgeAttrs, quoteStringInList).start();
	    		
	    		return Response.ok().type("text/tab-separated-values").entity(in).build();

	    	} 	
		}
		
		
		
		@PermitAll
		@GET
		@Path("/{networkid}/summary")
		@Operation(summary = "Get a Network Summary", description = "Retrieves a NetworkSummary JSON object based on the network specified by networkId. A NetworkSummary object is a subset of a network object. It is used to convey basic information about a network in this API. NOTE: If value of 'completed' is False this result may not contain all attributes below (name, description, version might be missing, nodeCount and edgeCount will be zero, properties will be empty, etc…) If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")
		@Produces("application/json")
		
		public NetworkSummaryV3 getNetworkSummaryV3(
				@PathParam("networkid") final String networkIdStr ,
				@QueryParam("accesskey") String accessKey ,
				@DefaultValue("FULL") @QueryParam("format") String format
				/*@Context org.jboss.resteasy.spi.HttpResponse response*/ )

				throws Exception {
			
			try {
			NetworkSummaryFormat fmt = NetworkSummaryFormat.valueOf(format.toUpperCase());
					
			try (NetworkDAO dao = Configuration.getInstance().getDAOFactory().getNetworkDAO())  {
				UUID userId = getLoggedInUserId();
				UUID networkId = UUID.fromString(networkIdStr);
				if ( dao.isReadable(networkId, userId) || dao.accessKeyIsValid(networkId, accessKey)) {
					NetworkSummaryV3 summary = dao.getNetworkMetadataById(networkId,fmt);
					return summary;	
				}
					
				throw new UnauthorizedOperationException ("Unauthorized access to network " + networkId);
			}  	
			} catch(IllegalArgumentException e) {
				throw new BadRequestException("Format " + format + " is unsupported. Error message: " + e.getMessage());
			}
		} 
		
		@DELETE
		@Path("/{networkid}")
		@Operation(summary = "Delete a Network", description = """
				Deletes the network specified by networkId. The caller must be the network's owner.

				By default the network is moved to the owner's trash. It is listed by GET /v3/files/trash, can be
				restored with POST /v3/files/trash/restore, and is removed from search. It is not kept forever: the
				server permanently deletes trash that is older than its retention period (30 days by default).

				If permanent is true the network is deleted immediately, together with its files. This cannot be undone.
				""")
		@Produces("application/json")
		public void deleteNetwork(
		    @PathParam("networkid") final String id,
		    @QueryParam("permanent") @DefaultValue("false") boolean permanent
		) throws Exception {
		    try (NetworkDAO networkDao = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
		        UUID networkId = UUID.fromString(id);
		        UUID userId = getLoggedInUser().getExternalId();

		        if (!networkDao.isAdmin(networkId, userId)) {
		            throw new UnauthorizedOperationException("Only network owner can delete a network.");
		        }
		        
		        if (networkDao.isReadOnly(networkId)) {
		            throw new NdexException("Can't delete a read-only network.");
		        }
		        
		        if (networkDao.networkIsLocked(networkId)) {
		            throw new NdexException("Network is locked by another updating process. Please try again.");
		        }
				VisibilityType visibilityType = networkDao.getNetworkVisibility(networkId);


				if (permanent) {
		            // Perform permanent deletion
		            networkDao.deleteNetworkPermanently(networkId, userId);
		            networkDao.commit();

		            // Delete network files from filesystem
		            String pathPrefix = Configuration.getInstance().getNdexRoot() + "/data/" + networkId.toString();
		            try {
		                FileUtils.deleteDirectory(new File(pathPrefix));
		            } catch (IOException e) {
		                throw new NdexException("Failed to delete network files. Error: " + e.getMessage());
		            }
		            
			        // Update search index -- TODO: does it need to be done with soft delete?
			        //NdexServerQueue.INSTANCE.addSystemTask(new SolrTaskDeleteNetwork(networkId));
		        } else {
		            // Perform soft deletion
		            networkDao.deleteNetworkLogical(networkId, userId);
		            networkDao.commit();
		        }
				NdexServerQueue.INSTANCE.addSystemTask(new SolrTaskDeleteFile(networkId, false, FileType.NETWORK));

			}
		}
}
