package org.ndexbio.rest.services.v3;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URISyntaxException;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;

import javax.net.ssl.SSLContext;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.apache.solr.client.solrj.SolrServerException;
import org.ndexbio.common.models.dao.postgresql.PostgresNetworkDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.common.persistence.CX2NetworkLoader;
import org.ndexbio.cx2.aspect.element.core.CxAttributeDeclaration;
import org.ndexbio.cx2.aspect.element.core.CxEdge;
import org.ndexbio.cx2.aspect.element.core.CxMetadata;
import org.ndexbio.cx2.aspect.element.core.CxNode;
import org.ndexbio.cx2.aspect.element.core.DeclarationEntry;
import org.ndexbio.cxio.aspects.datamodels.EdgeAttributesElement;
import org.ndexbio.cxio.core.AspectIterator;
import org.ndexbio.cxio.util.CxConstants;
import org.ndexbio.model.errorcodes.NDExError;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.network.query.CXObjectFilter;
import org.ndexbio.model.network.query.FilterCriterion;
import org.ndexbio.model.object.CXSimplePathQuery;
import org.ndexbio.model.object.FileSearchResult;
import org.ndexbio.model.object.SimpleFileQuery;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.model.tools.EdgeFilter;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.filters.BasicAuthenticationFilter;
import org.ndexbio.rest.services.NdexService;
import org.ndexbio.rest.services.SearchServiceV2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.ndexbio.rest.services.QueryEndpointDoc;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.Parameter;
import org.ndexbio.common.models.search.SearchProvider;
import org.ndexbio.common.models.search.SearchProviderFactory;
import org.ndexbio.common.solr.SolrObjectFactory;

@Path("/v3/search")

public class SearchServiceV3 extends NdexService  {

	static Logger accLogger = LoggerFactory.getLogger(BasicAuthenticationFilter.accessLoggerName);
	
	static final HashMap<String,Object> EMPTYOBJECT = new HashMap<>();
	
	private final SolrObjectFactory solrObjectFactory;
	private final SearchProviderFactory searchProviderFactory;

	public SearchServiceV3(@Context HttpServletRequest httpRequest) {
		this(httpRequest, Configuration.getInstance().getSolrObjectFactory(),
				Configuration.getInstance().getSearchProviderFactory());
	}

	/**
	 * Test constructor: supplies the Solr factories instead of taking them from Configuration.
	 * Package-private so RESTEasy only ever sees the public constructor.
	 */
	SearchServiceV3(HttpServletRequest httpRequest, SolrObjectFactory solrObjectFactory,
			SearchProviderFactory searchProviderFactory) {
		super(httpRequest);
		this.solrObjectFactory = solrObjectFactory;
		this.searchProviderFactory = searchProviderFactory;
	}

	
	@PermitAll
	@POST
	@Path("/networks/{networkId}/edges")
	//@Produces("application/json")
	@Operation(summary = "Get Network Edges (CX2)", description = "Returns a filtered set of edges from the network specified by networkId in CX2 format. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")
	public Response getEdges(	@PathParam("networkId") final String networkId,
				@DefaultValue("-1") @QueryParam("size") int limit,
				@DefaultValue("desc") @QueryParam("order") String order,
				@DefaultValue("cx2")  @QueryParam("format") String format,
				@QueryParam("accesskey") String accessKey,
				final FilterCriterion queryParameter) throws SQLException, NdexException, JsonParseException, JsonMappingException, IOException
	{
				
		UUID networkUUID = UUID.fromString(networkId);
	    	
		try (PostgresNetworkDAO dao = new PostgresNetworkDAO()) {
			if ( !dao.isReadable(networkUUID, getLoggedInUserId()) && 
    				! dao.accessKeyIsValid(networkUUID, accessKey)) {
				throw new UnauthorizedOperationException("User doesn't have access to this network.");
			}
			
			String cx2AspectDir = Configuration.getInstance().getNdexRoot() + File.separator + "data" +File.separator + networkId
					+ File.separator + CX2NetworkLoader.cx2AspectDirName+  File.separator;
					
			EdgeFilter filter = new EdgeFilter(queryParameter, limit, order, cx2AspectDir);
			Set<CxEdge> result = filter.filterTopN();
			if (format.equals("cx2"))
				return Response.ok().type(MediaType.APPLICATION_JSON_TYPE).entity(result).build();
			else if ( format.equals("cx")) {
				String aspectFile = Configuration.getInstance().getNdexRoot() + File.separator + "data" +File.separator + networkId
								+ File.separator + CX2NetworkLoader.cx2AspectDirName+  File.separator + CxAttributeDeclaration.ASPECT_NAME;
				File vsFile = new File( aspectFile );
				ObjectMapper om = new ObjectMapper();
				CxAttributeDeclaration[] ds = om.readValue(vsFile, CxAttributeDeclaration[].class); 
						
				Map<String, DeclarationEntry> edgeAttrDecls= 
						ds[0].getDeclarations().get(CxEdge.ASPECT_NAME);
				return Response.ok().type(MediaType.APPLICATION_JSON_TYPE).entity(
								cvtToCXlist(result, edgeAttrDecls)).build();

			} else 
				throw new NdexException ("Invalid value for parameter 'format'.");
			} 
	}
		
	private static List<Map<String,Object>> cvtToCXlist(Set<CxEdge> cx2Set, Map<String, DeclarationEntry> edgeAttrDecls) {
		List<Map<String,Object>> result = new ArrayList<>(cx2Set.size());
			
		for ( CxEdge e : cx2Set) {
			HashMap<String, Object> m = new HashMap<>(2);
			m.put("e", e.getCX1Edge(edgeAttrDecls));
			List<EdgeAttributesElement> attrs = e.getAttributesAsCX1List(edgeAttrDecls);
			if ( !attrs.isEmpty())
				m.put("a", attrs);
			result.add(m);
		}
		return result;
	}

	
	@PermitAll
	@POST
	@Path("/networks/{networkId}/query")
	@Operation(summary = "Query Network (CX2)", description = "Runs a neighborhood or adjacent query on the network specified by networkId and returns the result as a CX2 network."
			+ QueryEndpointDoc.NEIGHBORHOOD + QueryEndpointDoc.START_NODES + QueryEndpointDoc.CHECK_STATUS_CX2
			+ " The nodes the query started from are flagged with the node attribute `querynode`; if the network already has a `querynode` attribute, it is renamed to `querynode(N)`, where N is the first unused number."
			+ " If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network."
			+ QueryEndpointDoc.SERVICE)
	@ApiResponse(responseCode = "200", description = QueryEndpointDoc.OK_CX2)
	@ApiResponse(responseCode = "201", description = "`save` is true: a network was created for the result, and the body holds its URL. Saving a CX2 result is not implemented, see the `save` parameter")
	@ApiResponse(responseCode = "400", description = "The network id is not a UUID, or `save` is true and the caller is not signed in")
	@ApiResponse(responseCode = "401", description = QueryEndpointDoc.UNAUTHORIZED)
	@ApiResponse(responseCode = "404", description = QueryEndpointDoc.NOT_FOUND)
	@ApiResponse(responseCode = "500", description = QueryEndpointDoc.SERVER_ERROR)
	@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	@Produces("application/json")
	public Response queryNetworkAsCX(
			@PathParam("networkId") final String networkIdStr,
			@QueryParam("accesskey") String accessKey,
			@Parameter(description = "Do not use. Saving a CX2 result is not implemented (ndexbio/ndex-rest#292). This endpoint does not refuse true, as `interconnectquery` does: it answers 201 and hands its CX2 result to the routine of the v2 endpoints, which reads a result as CX.")
			@DefaultValue("false") @QueryParam("save") boolean saveAsNetwork,
			@Parameter(description = QueryEndpointDoc.PRESERVE_COORDINATES)
			@DefaultValue("false") @QueryParam("preserveCoordinates") boolean preserveNodeCoordinates,			
			final CXSimplePathQuery queryParameters
			) throws NdexException, SQLException, URISyntaxException, SolrServerException, IOException   {
		
		accLogger.info("[data]\t[depth:"+ queryParameters.getSearchDepth() + "][query:" + queryParameters.getSearchString() + "]" );		
		
		if ( queryParameters.getSearchDepth() <1) {
			queryParameters.setSearchDepth(1);
		}
		UUID networkId = parseUuid(networkIdStr);

		UUID userId = getLoggedInUserId();
		if (  saveAsNetwork) {
			if (userId == null)
				throw new BadRequestException("Only authenticated users can save query results.");
			try (UserDAO dao = new UserDAO()) {
				   dao.checkDiskSpace(userId);
			}
		}
		
		String networkName;
		try (PostgresNetworkDAO dao = new PostgresNetworkDAO())  {
			if ( !dao.isReadable(networkId, userId) && !dao.accessKeyIsValid(networkId, accessKey)) {
				throw new UnauthorizedOperationException ("Unauthorized access to network " + networkId);
			}
			networkName = dao.getNetworkName(networkId);
			solrObjectFactory.getSingleNetworkSolrIdxManager(networkId.toString()).ensureReady(dao.getNodeCount(networkId));
			
		}   
/*		ProvenanceEntity ei = new ProvenanceEntity();
		ei.setUri(Configuration.getInstance().getHostURI()  + 
	            Configuration.getInstance().getRestAPIPrefix()+"/network/"+ networkIdStr + "/summary" );
		ei.addProperty("dc:title", networkName); */
	
		if (networkName == null)
			networkName = "Neighborhood query result on unnamed network";
		else
			networkName = "Neighborhood query result on network - " + networkName;
		
		SSLContext sslContext;
		try {
			sslContext = SSLContext.getInstance("TLS");
			sslContext.init(null, null, null);
		} catch (NoSuchAlgorithmException | KeyManagementException e) {
			throw new NdexException("Failed to initialize HTTP client: " + e.getMessage());
		}
		Client client = ClientBuilder.newBuilder().sslContext(sslContext).build();
		
		String prefix = Configuration.getInstance().getProperty("NeighborhoodQueryURL");
		String param = preserveNodeCoordinates ? "&preserveCoordinates=true" : "";
        WebTarget target = client.target(prefix + networkId + "/query?outputCX2=true" + param);
        Response response = target.request().post(Entity.entity(queryParameters, "application/json"));
        
        if ( response.getStatus()!=200) {
        	NDExError obj = response.readEntity(NDExError.class);
        		throw new NdexException(obj.getMessage());
        }
        
		InputStream in = response.readEntity(InputStream.class);

        if (saveAsNetwork) {
        /*		ProvenanceEntity entity = new ProvenanceEntity();
        		ProvenanceEvent evt = new ProvenanceEvent("Neighborhood query",new Timestamp(Calendar.getInstance().getTimeInMillis()));
        		evt.addProperty("Query terms", queryParameters.getSearchString());
        		evt.addProperty("Query depth", String.valueOf(queryParameters.getSearchDepth()));
     		evt.addProperty( "user name", this.getLoggedInUser().getUserName());
        		evt.addInput(ei);
        		entity.setCreationEvent(evt); */
        		return SearchServiceV2.saveQueryResult(networkName, userId, getLoggedInUser().getUserName(), in);
        }  
        
        	return Response.ok().entity(in).build();
        
	}
	
	@PermitAll
	@POST
	@Path("/networks/{networkId}/interconnectquery")
	@Operation(summary = "Interconnect Query (CX2)", description = "Runs a direct or interconnect query on the network specified by networkId and returns the result as a CX2 network."
			+ QueryEndpointDoc.INTERCONNECT + QueryEndpointDoc.START_NODES + QueryEndpointDoc.CHECK_STATUS_CX2
			+ " The nodes the query started from are flagged with the node attribute `querynode`; if the network already has a `querynode` attribute, it is renamed to `querynode(N)`, where N is the first unused number."
			+ " If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network."
			+ QueryEndpointDoc.SERVICE)
	@ApiResponse(responseCode = "200", description = QueryEndpointDoc.OK_CX2)
	@ApiResponse(responseCode = "400", description = "The network id is not a UUID")
	@ApiResponse(responseCode = "401", description = QueryEndpointDoc.UNAUTHORIZED)
	@ApiResponse(responseCode = "404", description = QueryEndpointDoc.NOT_FOUND)
	@ApiResponse(responseCode = "500", description = QueryEndpointDoc.SERVER_ERROR + " So is `save` set to true, which this endpoint does not implement.")
	@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	@Produces("application/json")
	public Response interconnectQuery(
			@PathParam("networkId") final String networkIdStr,
			@QueryParam("accesskey") String accessKey,
			@Parameter(description = "Not available on this endpoint (ndexbio/ndex-rest#292). true is refused with status 500 and the message `Saving CX2 result is not implemented yet.`")
			@DefaultValue("false") @QueryParam("save") boolean saveAsNetwork,
			@Parameter(description = QueryEndpointDoc.PRESERVE_COORDINATES)
			@DefaultValue("false") @QueryParam("preserveCoordinates") boolean preserveNodeCoordinates,
			final CXSimplePathQuery queryParameters
			) throws NdexException, SQLException, URISyntaxException, SolrServerException, IOException   {
		
		if ( saveAsNetwork )
			throw new NdexException("Saving CX2 result is not implemented yet.");
		
		accLogger.info("[data]\t[depth:"+ queryParameters.getSearchDepth() + "][query:" + queryParameters.getSearchString() + "]" );		
		
		if ( queryParameters.getSearchDepth() <1) {
			queryParameters.setSearchDepth(1);
		}

		UUID networkId = parseUuid(networkIdStr);
		UUID userId = getLoggedInUserId();
		if (  saveAsNetwork) {
			if (userId == null)
				throw new BadRequestException("Only authenticated users can save query results.");
			try (UserDAO dao = new UserDAO()) {
				   dao.checkDiskSpace(userId);
			}
		}
		
		String networkName;

		try (PostgresNetworkDAO dao = new PostgresNetworkDAO())  {
			if ( !dao.isReadable(networkId, userId) && !dao.accessKeyIsValid(networkId, accessKey)) {
				throw new UnauthorizedOperationException ("Unauthorized access to network " + networkId);
			}
			solrObjectFactory.getSingleNetworkSolrIdxManager(networkId.toString()).ensureReady(dao.getNodeCount(networkId));
			networkName = dao.getNetworkName(networkId);
			
		}   
		
/*		ProvenanceEntity ei = new ProvenanceEntity();
		ei.setUri(Configuration.getInstance().getHostURI()  + 
	            Configuration.getInstance().getRestAPIPrefix()+"/network/"+ networkIdStr + "/summary" );
		ei.addProperty("dc:title", networkName); */
		
		if (networkName == null)
			networkName = "Interconnect query result on unnamed network";
		else
			networkName = "Interconnect query result on network - " + networkName;
				
		SSLContext sslContext;
		try {
			sslContext = SSLContext.getInstance("TLS");
			sslContext.init(null, null, null);
		} catch (NoSuchAlgorithmException | KeyManagementException e) {
			throw new NdexException("Failed to initialize HTTP client: " + e.getMessage());
		}
		Client client = ClientBuilder.newBuilder().sslContext(sslContext).build();
		
		/*Map<String, Object> queryEntity = new TreeMap<>();
		queryEntity.put("terms", queryParameters.getSearchString());
		queryEntity.put("searchDepth", queryParameters.getSearchDepth());
		queryEntity.put("edgeLimit", queryParameters.getEdgeLimit());
		queryEntity */
		String prefix = Configuration.getInstance().getProperty("NeighborhoodQueryURL");
		String param = preserveNodeCoordinates ? "&preserveCoordinates=true" : "";
        WebTarget target = client.target(prefix + networkId + "/interconnectquery?outputCX2=true" + param);
        Response response = target.request().post(Entity.entity(queryParameters, "application/json"));
        
        if ( response.getStatus()!=200) {
        		NDExError obj = response.readEntity(NDExError.class);
        		throw new NdexException(obj.getMessage());
        }
        
      //     String value = response.readEntity(String.class);
       //    response.close();  
        InputStream in = response.readEntity(InputStream.class);
        if (saveAsNetwork) {
    	/*		ProvenanceEntity entity = new ProvenanceEntity();
        		ProvenanceEvent evt = new ProvenanceEvent("Interconnect query",new Timestamp(Calendar.getInstance().getTimeInMillis()));
        		evt.addProperty("Query terms", queryParameters.getSearchString());
     		evt.addProperty( "user name", this.getLoggedInUser().getUserName());
        		evt.addInput(ei);
        		entity.setCreationEvent(evt); */
    			return SearchServiceV2.saveQueryResult(networkName, userId, getLoggedInUser().getUserName(), in);
        }  
        return Response.ok().entity(in).build();
		
	}
	
	
	@PermitAll
	@POST
	@Path("/networks/{networkId}/nodes")
	@Produces("application/json")
	@Operation(summary = "Get Node Attributes", description = "Returns node attributes for matching nodes in the network specified by networkId. If the network is not public, an optional `accesskey` grants anonymous read access when it matches an enabled access key on the network itself, on any ancestor folder in its folder hierarchy, or on a folder holding a same-owner shortcut to the network.")
	public Response getNodeAttributes (@PathParam("networkId") final String networkIdStr,
			@QueryParam("accesskey") String accessKey,
			final CXObjectFilter filterObject) throws SQLException, IOException, NdexException {
		
		if(filterObject.getAttributeNames().size()==0) {
			throw new BadRequestException("At least one attribute name is required in the 'attributeNames' field.");
		}
		UUID networkId = parseUuid(networkIdStr);
		try (PostgresNetworkDAO dao = new PostgresNetworkDAO())  {
			UUID userId = getLoggedInUserId();
			if ( dao.isReadable(networkId, userId) || dao.accessKeyIsValid(networkId, accessKey)) {
				List<CxMetadata> md = dao.getCx2MetaDataList(networkId);
			
				String pathPrefix = Configuration.getInstance().getNdexRoot() + "/data/" + networkIdStr + "/aspects_cx2/";
			
				// get attribute declaration
				CxAttributeDeclaration decl= null;
				if (!md.stream().anyMatch(m -> m.getName().equals(CxNode.ASPECT_NAME))) 
					return Response.ok().type(MediaType.APPLICATION_JSON_TYPE)
							.entity(CxConstants.EMPTYOBJECT).build();

			
				if (md.stream().anyMatch(m -> m.getName().equals(CxAttributeDeclaration.ASPECT_NAME))) {
					try (AspectIterator<CxAttributeDeclaration> ei = new AspectIterator<>( pathPrefix + CxAttributeDeclaration.ASPECT_NAME, CxAttributeDeclaration.class)) {
						while (ei.hasNext()) {
							decl = ei.next();
							break;
						}
					}
				}
				if ( decl == null) {
					decl = new CxAttributeDeclaration();
				}	
				
				//check if the attributes exists
				Map<String, DeclarationEntry> nodeAttrDecl = decl.getAttributesInAspect(CxNode.ASPECT_NAME);
				if ( nodeAttrDecl == null)
					throw new ObjectNotFoundException("This network has no attributes on nodes.");
				
				for (String attrName : filterObject.getAttributeNames()) {
					if (nodeAttrDecl.get(attrName)==null)
						throw new ObjectNotFoundException("Node attribute '"+attrName+"' is not found in this network.");
				}
				
				PipedInputStream in = new PipedInputStream();
				 
				PipedOutputStream out;

				try {
					out = new PipedOutputStream(in);
				} catch (IOException e) {
					in.close();
					throw new NdexException("IOExcetion when creating the piped output stream: "+ e.getMessage());
				}
				
				new NodeAttrsFilterThread(out,filterObject, nodeAttrDecl, pathPrefix).start();
				return Response.ok().type(MediaType.APPLICATION_JSON_TYPE).entity(in).build();
			
			}
			
			throw new UnauthorizedOperationException ("Unauthorized access to network " + networkId);
		}
	}

	UUID parseUuid(String uuidStr) throws BadRequestException {
		if (uuidStr == null) {
			throw new BadRequestException("Network UUID is required.");
		}
		UUID networkId;
		try {
			networkId = UUID.fromString(uuidStr);
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("'" + uuidStr + "' is not a valid network UUID.");
		}
		return networkId;
	}
	protected class NodeAttrsFilterThread extends Thread {
		
		private PipedOutputStream out;
		private Set<Long> ids;
		private String pathPrefix;
		private Set<String> attrNames;
		private Map<String, DeclarationEntry> decls;
		
		
		public NodeAttrsFilterThread(PipedOutputStream out, 
				CXObjectFilter filterObject, Map<String, DeclarationEntry> nodeAttrDecl,
				String pathPrefix) {
			this.out = out;
			ids = filterObject.getIds();
			this.attrNames = filterObject.getAttributeNames();
			this.pathPrefix= pathPrefix;
			this.decls = nodeAttrDecl;

		}
		
		@Override
		public void run() {
			
			int count = 0;

			JsonFactory factory = new JsonFactory();
		    JsonGenerator generator;
			try {
				generator = factory.createGenerator(out);
		        generator.writeStartObject(); // Start the object
		        generator.setCodec(new ObjectMapper());
		        
		        //iterate throw the node aspect and return the filtered result
		        try (AspectIterator<CxNode> ei = new AspectIterator<>( pathPrefix + CxNode.ASPECT_NAME, CxNode.class)) {
		        	while (ei.hasNext()) {
		        		if ( count == ids.size())
		        			break;
					
		        		CxNode n = ei.next();
		        		if ( ids.contains(n.getId())) {
		        			Map<String,Object> attrs = new HashMap<>();
		        			for (String attrName : attrNames) {
		        				attrs.put(attrName, n.getWelldoneAttributeValue(attrName, decls.get(attrName)));
		        			}		        	        
		        	        generator.writeFieldName(n.getId().toString());
		    		        generator.writeObject(attrs);
		        	        count ++;
		        		}
		        	}
		            generator.writeEndObject(); // End the object
		            generator.close();
		        } catch (JsonProcessingException e) {
		        	// TODO Auto-generated catch block
		        	e.printStackTrace();
		        } catch (NdexException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}	
			} catch (IOException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			} finally {		
				try {
					out.flush();
					out.close();
				} catch (IOException e) {
					e.printStackTrace();
				}
			}
		}
	}
	
/*	
	@PermitAll
	@POST
	@Path("/networks/{networkId}/filteredDirectQuery")
	@Produces("application/json")
	
	public Response filteredDirectQuery(
			@PathParam("networkId") final String networkIdStr,
			@QueryParam("accesskey") String accessKey,
			@DefaultValue("false") @QueryParam("preserveCoordinates") boolean preserveNodeCoordinates,
			final FilteredDirectQuery queryObject
			) throws NdexException, SQLException, URISyntaxException, SolrServerException, IOException   {
		

		UUID networkId = UUID.fromString(networkIdStr);

		UUID userId = getLoggedInUserId();
		
		String networkName;

		try (NetworkDAO dao = new NetworkDAO())  {
			if ( !dao.isReadable(networkId, userId) && !dao.accessKeyIsValid(networkId, accessKey)) {
				throw new UnauthorizedOperationException ("Unauthorized access to network " + networkId);
			}
//			SearchServiceV2.getSolrIdxReady(networkId, dao);
			//TODO: get the modification time.
			networkName = dao.getNetworkName(networkId);
			
			
		}   
	
		SSLContext sslContext;
		try {
			sslContext = SSLContext.getInstance("TLS");
			sslContext.init(null, null, null);
		} catch (NoSuchAlgorithmException | KeyManagementException e) {
			throw new NdexException("Failed to initialize HTTP client: " + e.getMessage());
		}
		Client client = ClientBuilder.newBuilder().sslContext(sslContext).build();
		
		
		String prefix = Configuration.getInstance().getProperty("NeighborhoodQueryURL");
		String param = preserveNodeCoordinates ? "&preserveCoordinates=true" : "";
        WebTarget target = client.target(prefix + networkId + "/interconnectquery?outputCX2=true" + param);
        Response response = target.request().post(Entity.entity(queryParameters, "application/json"));
        
        if ( response.getStatus()!=200) {
        		NDExError obj = response.readEntity(NDExError.class);
        		throw new NdexException(obj.getMessage());
        }
        
      //     String value = response.readEntity(String.class);
       //    response.close();  
        InputStream in = response.readEntity(InputStream.class);
        if (saveAsNetwork) {
  
    			return SearchServiceV2.saveQueryResult(networkName, userId, getLoggedInUser().getUserName(), in);
        }  
        return Response.ok().entity(in).build();
		
	}
*/

	@POST
	@PermitAll
	@Path("/files")
	@Operation(
		summary = "Search Files",
		description = """
			Searches NDEx files — networks, folders, and shortcuts — and returns the matching files
			along with the total hit count of the search. Every result is filtered by the requesting
			caller's access rights.

			Provide the query in the request body (see the request payload schema and example below).

			Visibility, start and size are query parameters, documented below.

			Paging:
			- size defaults to 100 when the request omits it.
			- **A non-positive size (for example -1) does not return every match on this endpoint.**
			  It returns at most the number of rows the server is configured with (the
			  `DefaultMaxSearchResultRows` setting, 100,000 unless the server sets another value).
			- start and `numFound` count hits in the search index. `numFound` is the total of the
			  whole search, not the number on the page.
			- `files` holds only the hits of the page whose file can still be read. A hit whose file
			  is gone, for example a network deleted since the index was last updated, is counted
			  but left out. So a page can hold fewer files than size, or none at all, without being
			  the last page.
			- To read every match, request a positive size, advance start by that size after each
			  page, and stop when the next start reaches or exceeds `numFound`. Do not advance by
			  the number of files returned, and do not take a short or empty page for the end. With
			  a non-positive size the caller cannot tell how many hits a page covered.

			An optional `permission` in the request body narrows results to the files the caller
			holds at least that level on. Omit it, or send READ, for everything they can read; send
			WRITE or ADMIN for what they can change. An anonymous caller holds no permission on
			anything, so a WRITE or ADMIN search returns an empty result set.
			"""
	)
	@ApiResponses(value = {
			@ApiResponse(responseCode = "200", description = "The matching files and the total hit count"),
			@ApiResponse(responseCode = "400", description = "Invalid parameters, including visibility=UNLISTED"),
			@ApiResponse(responseCode = "401", description = "visibility=PRIVATE without user credentials"),
			@ApiResponse(responseCode = "500", description = "Server error"),
			@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	})
	@Produces("application/json")
	@Consumes("application/json")
	public FileSearchResult searchFiles(
			final SimpleFileQuery query,
			@Parameter(description = "Optional filter narrowing results to one data set: PUBLIC or "
					+ "PRIVATE. Omit it to search everything the caller may see, returned as one "
					+ "ranked result set: an authenticated caller gets public files together with "
					+ "their own private and unlisted files and everything shared with them, "
					+ "interleaved by relevance rather than grouped by visibility; an anonymous "
					+ "caller gets public files, which is the whole of their access. PUBLIC returns "
					+ "public files plus the caller's own unlisted ones. PRIVATE requires "
					+ "authentication with user credentials; an anonymous PRIVATE request is "
					+ "rejected. UNLISTED is not a valid search mode and is rejected with 400.")
			@QueryParam("visibility") VisibilityType visibilityType,
			@BeanParam PagingParameters paging)
		throws SQLException, Exception {

		accLogger.info("[data]\t[acc:"+ query.getAccountName() + "]\t[query:" +query.getSearchString() + "]" );
		// A null visibility is left null: it means "everything this caller may see", returned as one
		// ranked result set. It used to default to PUBLIC, which forced a caller wanting both their
		// public and private files to ask twice and merge two incomparable relevance scales.
		if (visibilityType == VisibilityType.UNLISTED) {
			throw new BadRequestException("Invalid 'visibility' value: UNLISTED. Use PUBLIC or PRIVATE.");
		}
		User user = getLoggedInUser();
		//todo allow non logged in user?
		if (user == null && visibilityType == VisibilityType.PRIVATE) {
			throw new UnauthorizedOperationException("You must be logged in to search private files.");
		}
    	if(query.getAccountName() != null)
    		query.setAccountName(	query.getAccountName().toLowerCase());

		SearchProvider search = searchProviderFactory.getSearchProvider();
		// A non-positive size is passed on as it is, and Solr is then asked for
		// DefaultMaxSearchResultRows rows rather than for every match. The description above says so.
		// Whether to refuse such a size instead is undecided (issue #266), so it is left alone here.
		return search.searchFiles(query, visibilityType, user, paging.getStart(), paging.getSize());
	}
}
