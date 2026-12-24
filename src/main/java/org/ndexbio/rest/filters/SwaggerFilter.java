package org.ndexbio.rest.filters;

import io.swagger.v3.core.filter.AbstractSpecFilter;
import io.swagger.v3.core.model.ApiDescription;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.servers.ServerVariable;
import io.swagger.v3.oas.models.servers.ServerVariables;
import java.io.IOException;
import java.time.Year;
import java.util.ArrayList;
import java.util.Arrays;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import org.ndexbio.rest.Configuration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Filters swagger open api documentation based on configuration passed into
 * this App
 * @author churas
 */
public class SwaggerFilter extends AbstractSpecFilter {
	
    static Logger _logger = LoggerFactory.getLogger(SwaggerFilter.class.getSimpleName());
    
	/**
	 * Provides alternate open api config with information pulled from configuration
	 * 
	 * @param openAPI
	 * @param params
	 * @param cookies
	 * @param headers
	 * @return 
	 */
    @Override
    public Optional<OpenAPI> filterOpenAPI(OpenAPI openAPI, Map<String,
            List<String>> params, Map<String, String> cookies,
            Map<String, List<String>> headers) {
        
        Info info = openAPI.getInfo();
		if (info == null){
			info = new Info();
		}
        String desc = getSwaggerDescription();
        if (desc != null){
            info.setDescription(desc);
        }
        
        String title = getSwaggerTitle();
        if (title != null){
            info.setTitle(title);
        }
        
        String version = getVersion();
        if (version != null){
            info.setVersion(version);
        }
      
        Server ndexServer = new Server();
		ndexServer.setDescription("NDEx public server");
		ndexServer.setUrl(getServerUrl());
		
		Server customServer = new Server();
		customServer.setDescription("The host server URL can be overriden.\n");
		customServer.setUrl("{Host}");
		ServerVariables serverVariables = new ServerVariables();
		ServerVariable hostVariable = new ServerVariable();
		hostVariable.setDefault(getServerUrl());
		
		serverVariables.addServerVariable("Host", hostVariable);
		customServer.setVariables(serverVariables);
		
		openAPI.setServers(Arrays.asList(ndexServer, customServer));
        
        openAPI.setInfo(info);

        describeRequestSchemas(openAPI);
        restrictSearchFilesVisibilityValues(openAPI);

        return Optional.of(openAPI);
    }

    /**
     * Narrows the {@code visibility} query parameter of the POST /…/search/files operation to the
     * two values it actually accepts (PUBLIC, PRIVATE). The parameter is typed as the shared
     * VisibilityType enum, which also carries UNLISTED; UNLISTED is not a valid search mode there and
     * is rejected with 400 by the handler, so it is removed from this operation's enum only. Other
     * endpoints that legitimately accept UNLISTED are left untouched.
     */
    protected static void restrictSearchFilesVisibilityValues(OpenAPI openAPI) {
        if (openAPI.getPaths() == null) {
            return;
        }
        for (Map.Entry<String, PathItem> entry : openAPI.getPaths().entrySet()) {
            if (!entry.getKey().endsWith("/search/files") || entry.getValue().getPost() == null) {
                continue;
            }
            List<Parameter> parameters = entry.getValue().getPost().getParameters();
            if (parameters == null) {
                continue;
            }
            for (Parameter parameter : parameters) {
                if ("visibility".equals(parameter.getName())
                        && parameter.getSchema() != null
                        && parameter.getSchema().getEnum() != null) {
                    parameter.getSchema().setEnum(new ArrayList<>(List.of("PUBLIC", "PRIVATE")));
                }
            }
        }
    }

    /**
     * Attaches human-readable descriptions to request-payload schema properties whose DTOs live in
     * the separately-versioned ndex-object-model artifact and are intentionally left un-annotated.
     * Documenting them here (rather than on the DTO) keeps the OpenAPI text in ndex-rest.
     */
    protected static void describeRequestSchemas(OpenAPI openAPI) {
        if (openAPI.getComponents() == null || openAPI.getComponents().getSchemas() == null) {
            return;
        }
        Map<String, Schema> schemas = openAPI.getComponents().getSchemas();

        String searchStringDesc = "Search text. Matches name, description, owner and other indexed "
                + "metadata (not just name). Use \"*:*\" to match everything.";

        setPropertyDescription(schemas, "SimpleFileQuery", "searchString", searchStringDesc);
        setPropertyDescription(schemas, "SimpleFileQuery", "type",
                "Optional file-type filter: NETWORK, FOLDER, or SHORTCUT. When omitted, all types are "
                + "returned; when set, shortcuts pointing at that type are also included.");
        setPropertyDescription(schemas, "SimpleFileQuery", "accountName",
                "Optional. Restrict results to files owned by this account.");
        setPropertyDescription(schemas, "SimpleFileQuery", "permission",
                "Optional. Filter to files the caller has at least this access level on: READ, WRITE, or ADMIN.");

        // searchString is inherited from SimpleQuery; swagger-core may keep it on a separate schema
        // rather than flattening it into SimpleFileQuery.
        setPropertyDescription(schemas, "SimpleQuery", "searchString", searchStringDesc);

        describePathQuery(schemas);
    }

    /**
     * The request body of the query and interconnectquery endpoints, v2 and v3. The NDEx Neighborhood
     * Query service runs these queries and gives the fields their meaning, so this text follows its
     * API reference and has to be kept in step with it:
     * https://github.com/ndexbio/ndex-neighborhood-query-java/blob/develop/docs/api.md
     * What the endpoints themselves do is described on them, with the text in
     * {@link org.ndexbio.rest.services.QueryEndpointDoc}.
     */
    @SuppressWarnings("rawtypes")
    private static void describePathQuery(Map<String, Schema> schemas) {
        String pathQuery = "CXSimplePathQuery";

        setPropertyDescription(schemas, pathQuery, "nodeIds",
                "Ids of the nodes to start the query from. When this is given, `searchString` is not "
                + "used. An empty list starts from no node, and the result is an empty network.");
        setPropertyDescription(schemas, pathQuery, "searchString",
                "Search terms for the nodes to start from, used when `nodeIds` is not given. They are "
                + "looked up in the node index of the network, in the fields `nodeName`, `represents`, "
                + "`alias` and `text`. A comma outside double quotes counts as a space. If no node "
                + "matches, the result is an empty network.");
        setPropertyDescription(schemas, pathQuery, "searchDepth",
                "Number of steps. In `query` it is how far from the starting nodes the result reaches. "
                + "In `interconnectquery` it chooses the query: 1 is a direct query and 2 or more an "
                + "interconnect query, and a number above 2 makes no difference. A value below 1, which "
                + "includes leaving the field out, is taken as 1.");
        setPropertyDescription(schemas, pathQuery, "edgeLimit",
                "Largest number of edges in the result. 0, the default, means no limit. What happens "
                + "when a query finds more is up to `errorWhenLimitIsOver`.");
        setPropertyDescription(schemas, pathQuery, "errorWhenLimitIsOver",
                "What to do when the query finds more edges than `edgeLimit`. false, the default: "
                + "return the result cut down to the limit, with the network attribute "
                + "`EdgeLimitExceeded`. true: end the result with a failed status whose error is "
                + "`EdgeLimitExceeded`. The HTTP status does not tell the two apart: it is the same "
                + "either way, 200, or 201 when `save` is true.");
        setPropertyDescription(schemas, pathQuery, "directOnly",
                "Used by `query` only. true asks for the adjacent query: the same nodes as the "
                + "neighborhood query, with only the edges that were followed to reach them. "
                + "`interconnectquery` does not use it.");
        setPropertyDescription(schemas, pathQuery, "aspects",
                "Not used. It has no effect on the result.");
    }

    /**
     * Null-safe: sets the description on {@code schemas[schemaName].properties[propertyName]} if that
     * schema and property exist; otherwise leaves the spec unchanged.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    protected static void setPropertyDescription(Map<String, Schema> schemas, String schemaName,
            String propertyName, String description) {
        Schema schema = schemas.get(schemaName);
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        Object property = schema.getProperties().get(propertyName);
        if (property instanceof Schema) {
            ((Schema) property).setDescription(description);
        }
    }

    protected String getServerUrl(){
		return Configuration.getInstance().getHostURI();
    }
    
    protected String getSwaggerDescription(){
		String currentYear = Year.now().toString();
		return "This [OpenAPI Specification](https://github.com/OAI/OpenAPI-Specification) document defines the **N**etwork **D**ata **Ex**change (**NDEx**) REST API which is used to communicate with NDEx public and private servers.\n"
				+ "\nThis document and all references to the NDEx REST API, source code and ancillary documentation are copyrighted: *© 2013-"
				+ currentYear + ", The Regents of the University of California, The Cytoscape Consortium.  All rights reserved.*  "
				+ "Please abide with the [Terms of Use, Licensing and Sources](https://home.ndexbio.org/disclaimer-license/). "
				+ "Likewise, the [Swagger-UI](https://github.com/swagger-api/swagger-ui) document reader that displays "
				+ "this OpenAPI document is copyrighted by *Smartbear Software*. Its open-source software license is "
				+ "found [here](https://github.com/swagger-api/swagger-ui/blob/master/LICENSE).\n\nGoogle's "
				+ "OAuth2 (OpenID Connect) login is not currently supported.  Basic Authentication and all other "
				+ "API endpoints are supported.";
    }
    
    protected String getSwaggerTitle(){
		return "NDEx " + getVersion() + " REST API";
    }

	/**
	 * Only allow v2 and v3 endpoints through and add a tag V2/V3 - (group)
	 * @param operation
	 * @param api
	 * @param params
	 * @param cookies
	 * @param headers
	 * @return 
	 */
	@Override
	public Optional<Operation> filterOperation(Operation operation, ApiDescription api, Map<String, List<String>> params, Map<String, String> cookies, Map<String, List<String>> headers) {
		String apiVersion = null;
		if (api.getPath().startsWith("/v2")){
			apiVersion = "V2";
		} else if (api.getPath().startsWith("/v3")) {
			apiVersion = "V3";
		}
		
		if (apiVersion != null){
			String[] splitPath = api.getPath().split("/");
			String group = "";
			if (splitPath.length >= 3){
				group = " - " + splitPath[2];
			}
			String theTag = apiVersion + group;
			boolean addTag = true;
			if (operation.getTags() != null){
				for (String tagsItem : operation.getTags()){
					if (theTag.equalsIgnoreCase(tagsItem)){
						addTag = false;
					}
				}
			}
			if (addTag == true){
				operation.addTagsItem(theTag);
			}
			return Optional.of(operation);
		}
		return Optional.empty();
	}	
    
    /**
     * Reads /META-INFO/MANIFEST.MF for version and build information
     * setting _version and _buildNumber to those values if found.
     */
    protected String getVersion(){
        String jarPath = SwaggerFilter.class.getProtectionDomain().getCodeSource().getLocation().getPath();

        JarFile jar = null;
        try {
            jar = new JarFile(jarPath);
            Manifest manifest = jar.getManifest();
            Attributes aa = manifest.getMainAttributes();	
            return aa.getValue("NDEx-Version");
           
        } catch (IOException e) {
            _logger.error("failed to read MANIFEST.MF", e);
        } finally {
            
            if (jar != null){
                try {
                    jar.close();
                } catch(IOException io){
                    _logger.warn("Not a show stopper, but caught IOException closing jar", io);
                }
            }
        }
        return null;
    }
}