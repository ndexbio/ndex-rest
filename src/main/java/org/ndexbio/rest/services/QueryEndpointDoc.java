package org.ndexbio.rest.services;

/**
 * What the Swagger descriptions of the four endpoints that run a query on a network have in
 * common: {@code query} and {@code interconnectquery}, in v2 and in v3. The text is here once so
 * that the four cannot come to say different things.
 *
 * <p>The queries are run by the NDEx Neighborhood Query service, to which these endpoints pass the
 * request body. So this text describes what that service does, and has to be kept in step with it.
 * Its API reference is the full description:
 * https://github.com/ndexbio/ndex-neighborhood-query-java/blob/develop/docs/api.md
 *
 * <p>The descriptions of the fields of the request body are in
 * {@link org.ndexbio.rest.filters.SwaggerFilter#describeRequestSchemas}, and the written
 * specification is {@code docs/specifications/SEARCH_SPECIFICATION.md}.
 */
public final class QueryEndpointDoc {

	private QueryEndpointDoc() {
	}

	/** What {@code query} returns. */
	public static final String NEIGHBORHOOD =
			" The result has every node within `searchDepth` steps of a node the query starts from."
			+ " By default it is a neighborhood query, which returns every edge between two of those"
			+ " nodes. With `directOnly` set to true it is an adjacent query, which returns only the"
			+ " edges that were followed to reach them.";

	/** What {@code interconnectquery} returns. */
	public static final String INTERCONNECT =
			" With `searchDepth` 1 it is a direct query: the result has the nodes the query starts"
			+ " from and every edge between two of them. With `searchDepth` 2 or more it is an"
			+ " interconnect query: the result also has every node that is directly connected to two"
			+ " or more different starting nodes, and every edge between two of the nodes returned."
			+ " A `searchDepth` above 2 does not reach further, and `directOnly` is not used.";

	/** How the request body says where to start, and what this server does to the depth. */
	public static final String START_NODES =
			" The nodes to start from are given in the request body: as `nodeIds`, or as a"
			+ " `searchString` that is looked up in the node index of the network. When `nodeIds` is"
			+ " given, `searchString` is not used. A `searchDepth` below 1 is taken as 1.";

	/**
	 * Why a 200 is not a success. The same for both formats, and the reason a caller has to look at
	 * the end of every result.
	 */
	public static final String FAILS_WITH_200 =
			" **A query can fail part-way and still answer 200.** The result network is not built"
			+ " first and sent afterwards: the server builds it piece by piece and sends each piece as"
			+ " it is ready. So status 200 has gone out when the query starts, and nothing that goes"
			+ " wrong later can change it.";

	/** What to check in a CX result. */
	public static final String CHECK_STATUS_CX = FAILS_WITH_200
			+ " **Check the last element of the result every time: it is valid only if that element is"
			+ " the status aspect with `success` true,** `{\"status\":[{\"error\":\"\",\"success\":true}]}`."
			+ " A result that ends with `\"success\":false` is incomplete and must not be used: the"
			+ " query failed while it ran, or it found more edges than `edgeLimit` while"
			+ " `errorWhenLimitIsOver` was true, and `error` is then `EdgeLimitExceeded`. With"
			+ " `errorWhenLimitIsOver` false, which is the default, a result that passed the limit is"
			+ " cut down to it, ends with success, and has the network attribute `EdgeLimitExceeded`.";

	/** What to check in a CX2 result. */
	public static final String CHECK_STATUS_CX2 = FAILS_WITH_200
			+ " **Check the last element of the result every time: it is valid only if that element is"
			+ " the status aspect with `success` true,** `{\"status\":[{\"success\":true}]}`. A result"
			+ " that is incomplete does not end with a status aspect. It ends with"
			+ " `{\"success\":false,\"error\":\"...\"}`, and must not be used: the query failed while"
			+ " it ran, or it found more edges than `edgeLimit` while `errorWhenLimitIsOver` was true,"
			+ " and `error` is then `EdgeLimitExceeded`. With `errorWhenLimitIsOver` false, which is"
			+ " the default, a result that passed the limit is cut down to it, ends with success, and"
			+ " has the network attribute `EdgeLimitExceeded`.";

	/** Where the full description is. */
	public static final String SERVICE =
			" The query is run by the NDEx Neighborhood Query service, and its"
			+ " [API reference](https://github.com/ndexbio/ndex-neighborhood-query-java/blob/develop/docs/api.md)"
			+ " describes the result in full.";

	/** The 200 response of a CX result. */
	public static final String OK_CX =
			"The query started, and the body is its result as CX. This status does not say that the"
			+ " query worked: the result is built and sent piece by piece, so a query that fails"
			+ " part-way, or that passes the edge limit with `errorWhenLimitIsOver` true, answers 200"
			+ " as well. The result is valid only if its last element is the status aspect with"
			+ " `success` true. In an incomplete result `success` is false.";

	/** The 200 response of a CX2 result. */
	public static final String OK_CX2 =
			"The query started, and the body is its result as CX2. This status does not say that the"
			+ " query worked: the result is built and sent piece by piece, so a query that fails"
			+ " part-way, or that passes the edge limit with `errorWhenLimitIsOver` true, answers 200"
			+ " as well. The result is valid only if its last element is the status aspect with"
			+ " `success` true. In an incomplete result `success` is false.";

	public static final String UNAUTHORIZED =
			"The caller may not read the network, and no valid `accesskey` was given";

	public static final String NOT_FOUND = "There is no network with this id";

	/** The 500 response, which is also how an error of the query service arrives. */
	public static final String SERVER_ERROR =
			"Server error. An error of the query service is answered this way too, with its message:"
			+ " for example a search string that the node index cannot parse, or a network whose data"
			+ " is not on the server in the format of the result.";

	public static final String SAVE =
			"true saves the result as a new network of the caller in place of returning it, and"
			+ " answers 201 with the URL of that network. The caller has to be signed in.";

	public static final String PRESERVE_COORDINATES =
			"true keeps the coordinates of the nodes in the result. By default they are left out.";
}
