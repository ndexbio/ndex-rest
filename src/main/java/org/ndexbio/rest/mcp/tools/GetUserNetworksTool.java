package org.ndexbio.rest.mcp.tools;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.NetworkSummary;
import org.ndexbio.rest.mcp.McpSchema;
import org.ndexbio.rest.mcp.ToolsService;
import org.ndexbio.rest.services.UserServiceV2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.JsonSchema;
import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * MCP tool: get_user_networks
 *
 * Delegates to UserServiceV2.getNetworkSummariesForMyAccountPage() via direct in-process call.
 * That v2 function lists networks only (owned, plus shared directly with the user) and pages the
 * whole list; it does not read the shortcut or folder tables. The tool description says so because
 * an agent would otherwise expect shortcut targets here, as earlier 3.x builds returned them.
 * The endpoint enforces that the requested user UUID matches the logged-in user, so the tool
 * derives the UUID from the authenticated User attribute — no userId input is accepted.
 * Authentication is required; the caller can only retrieve their own networks.
 */
public class GetUserNetworksTool {

    private static final Logger logger = LoggerFactory.getLogger(GetUserNetworksTool.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final String TOOL_NAME = "get_user_networks";

    private static final String TOOL_DESCRIPTION =
        "Retrieve the list of network summaries for the currently authenticated user's account page: " +
        "the networks the caller owns and the networks shared directly with the caller, most " +
        "recently modified first. Use when enumerating the caller's networks — for example, to " +
        "discover a network UUID before performing an update, download, or sharing operation. " +
        "Read-only; authentication is required and returns a 401 Unauthorized error if the caller " +
        "is not authenticated.\n\n" +
        "Networks only. This tool is built on a deprecated v2 function, and v2 has no concept of " +
        "folders or shortcuts: the result never contains a folder or a shortcut, and a shortcut is " +
        "not followed to the network it points at. A network the caller owns is listed whichever " +
        "folder it is in. A network the caller can reach only through a shortcut, or only because " +
        "a folder was shared with them, is not listed. Use get_folder (mode 'browse', folderId " +
        "'home' for the top level) to see folders and shortcuts.\n\n" +
        "offset and limit apply to the whole list. The total is networkCount from get_user_info; " +
        "with a limit, an offset at or past the total returns an empty list. Without a limit " +
        "(omitted or 0) every network is returned and offset is ignored.\n\n" +
        "## Examples\n\n" +
        "Example 1 — List all networks (no pagination):\n" +
        "Prompt: 'Show me all my networks'\n" +
        "{}\n\n" +
        "Example 2 — First page of 20 networks:\n" +
        "Prompt: 'Get my first 20 networks'\n" +
        "{\"limit\": 20}\n\n" +
        "Example 3 — Second page of 20 networks:\n" +
        "Prompt: 'Get the next 20 networks after the first 20'\n" +
        "{\"offset\": 20, \"limit\": 20}";

    static final String INPUT_SCHEMA = McpSchema.toJson(
        McpSchema.InputSchema.builder()
            .property("offset", new McpSchema.InputProperty("integer",
                "Optional. Zero-based start index for paginating through the network list. " +
                "Pass 0 (or omit) to start from the beginning.\n\n" +
                "Examples: 0, 10, 50"))
            .property("limit", new McpSchema.InputProperty("integer",
                "Optional. Maximum number of network summaries to return. " +
                "Use 0 (or omit) to return all networks with no cap.\n\n" +
                "Examples: 0, 20, 100"))
            .build());

    static final String OUTPUT_SCHEMA = McpSchema.toSchemaJson(GetUserNetworksResponse.class);

    private static final Tool TOOL;
    static {
        try {
            TOOL = Tool.builder()
                .name(TOOL_NAME)
                .description(TOOL_DESCRIPTION)
                .inputSchema(MAPPER.readValue(INPUT_SCHEMA, JsonSchema.class))
                .outputSchema(MAPPER.readValue(OUTPUT_SCHEMA,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}))
                .build();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final ToolsService toolsService;

    public GetUserNetworksTool(ToolsService toolsService) {
        this.toolsService = toolsService;
    }

    public McpServerFeatures.SyncToolSpecification toSpec() {
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(TOOL)
                .callHandler(this::handle)
                .build();
    }

    private CallToolResult handle(McpSyncServerExchange exchange, CallToolRequest req) {
        try {
            HttpServletRequest httpReq = (HttpServletRequest)
                    exchange.transportContext().get("ndexRequest");

            User user = (User) httpReq.getAttribute("User");
            if (user == null) return toolsService.unauthorizedResult();

            GetUserNetworksRequest input =
                    MAPPER.convertValue(req.arguments(), GetUserNetworksRequest.class);

            int offset = input.offset() != null ? input.offset() : 0;
            int limit  = input.limit()  != null ? input.limit()  : 0;
            String userId = user.getExternalId().toString();

            List<NetworkSummary> result =
                    new UserServiceV2(httpReq)
                            .getNetworkSummariesForMyAccountPage(userId, offset, limit);

            return CallToolResult.builder()
                    .structuredContent(new GetUserNetworksResponse(result.size(), result))
                    .build();

        } catch (UnauthorizedOperationException | SecurityException e) {
            return toolsService.unauthorizedResult();
        } catch (Throwable e) {
            logger.error("get_user_networks failed", e);
            return CallToolResult.builder()
                    .isError(true)
                    .addTextContent("get_user_networks failed: " + e.getMessage())
                    .build();
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record GetUserNetworksResponse(

        @JsonPropertyDescription("Number of network summary objects returned in this response.")
        @JsonProperty("count")
        Integer count,

        @JsonPropertyDescription(
            "Array of NetworkSummary objects for the authenticated user's account page. " +
            "Each entry contains the network UUID (externalId), name, description, visibility, " +
            "owner, node/edge counts, creation/modification timestamps, and other metadata. " +
            "Also includes shortcut-linked networks that do not already appear in the direct results.")
        @JsonProperty("networks")
        List<NetworkSummary> networks
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GetUserNetworksRequest(
        @JsonProperty("offset") Integer offset,
        @JsonProperty("limit")  Integer limit
    ) {}
}
