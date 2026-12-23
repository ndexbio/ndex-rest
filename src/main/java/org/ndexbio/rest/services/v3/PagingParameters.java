package org.ndexbio.rest.services.v3;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.QueryParam;

import org.ndexbio.model.exceptions.BadRequestException;

/**
 * Reusable pagination query parameters (a zero-based start offset and a page size)
 * for v3 list/search endpoints.
 *
 * <p>Bind it with {@code @BeanParam} on a resource method so every endpoint exposes,
 * documents, and defaults pagination identically:
 * <pre>{@code
 *   public Response listThings(@BeanParam PagingParameters paging) { ... }
 * }</pre>
 * This class carries the JAX-RS {@code @QueryParam} bindings and the OpenAPI {@code @Parameter}
 * documentation, so the generated Swagger shows consistent {@code start}/{@code size} query
 * parameters wherever it is used.
 *
 * <p><b>The default page size belongs to the endpoint, not to this class.</b> JAX-RS has no
 * per-injection-site {@code @DefaultValue} override — the annotation lives on the field and applies to
 * every {@code @BeanParam} binding — so {@code size} carries no {@code @DefaultValue} and stays null
 * when the request omits it. {@link #getSize()} then applies {@link #DEFAULT_SIZE}, while an endpoint
 * that wants a different default calls {@link #getSize(int)}; a listing that must stay unbounded for
 * backward compatibility passes {@link #UNBOUNDED_SIZE}. Each endpoint states its own default in its
 * own {@code @Operation} description.
 *
 * <p><b>The values are bound as strings, and this class converts them.</b> Bound as {@code int}, a
 * value that is not a number ({@code start=abc}) or does not fit ({@code size=2147483648}) fails
 * inside JAX-RS before the resource method runs. That failure is a JAX-RS {@code NotFoundException},
 * which the application's catch-all mapper reports as a 500, so the caller's mistake came back as a
 * server error. Converting here raises NDEx's own {@link BadRequestException} instead, which is a
 * 400. The values accepted are exactly those {@link Integer#parseInt(String)} accepts, as before; an
 * empty value counts as the parameter left out, which is what an empty {@code size} already meant.
 *
 * <p><b>That is why the binding and the documentation sit on different members.</b> swagger-core
 * takes a bean parameter's type from the Java type of the property and ignores a {@code type} or
 * {@code implementation} given in {@code @Schema}, so documenting the string fields would publish
 * {@code start} and {@code size} as strings. The fields {@link #rawStart} and {@link #rawSize} are
 * therefore named so that they are not bean properties: JAX-RS still injects them, and the document
 * generator does not see them. The {@code start} and {@code size} properties it does see are the
 * {@code int} setters below, which carry the {@code @Parameter} text and no JAX-RS annotation.
 *
 * <p><b>{@code @JsonPropertyOrder} fixes the order the two are documented in.</b> swagger-core lists
 * a bean's parameters in the order Jackson finds its properties. Now that the properties come from
 * methods, that is the order of {@link Class#getDeclaredMethods()}, which Java leaves unspecified and
 * which differs between JVM builds: the same code published {@code start, size} on one JDK 17 and
 * {@code size, start} on another. This class is never serialized as JSON; the annotation is there
 * only because it is what that lookup obeys. Removing it makes the document depend on the JVM again.
 */
@JsonPropertyOrder({"start", "size"})
public class PagingParameters {

	/** Page size applied by {@link #getSize()} when the request omits {@code size}. */
	public static final int DEFAULT_SIZE = 100;

	/**
	 * A {@code size} meaning "no cap — return every matching row". Any non-positive value means this
	 * on the listings. File search is the exception: there a non-positive value asks Solr for
	 * {@code DefaultMaxSearchResultRows} rows, which its own description states.
	 */
	public static final int UNBOUNDED_SIZE = -1;

	@QueryParam("start")
	@DefaultValue("0")
	private String rawStart = "0";

	// No @DefaultValue, so an omitted `size` is distinguishable from an explicit one: the default is
	// the endpoint's to choose via getSize(int). See the class javadoc.
	@QueryParam("size")
	private String rawSize;

	public PagingParameters() {
	}

	public PagingParameters(int start, int size) {
		setStart(start);
		setSize(size);
	}

	/**
	 * Rejects a page window that cannot be honoured: a {@code start} or {@code size} that is not a
	 * whole number, and a negative {@code start}. A non-positive {@code size} is not an error — it
	 * requests every row — so only {@code start} is range-checked.
	 */
	public void validate() throws BadRequestException {
		if (getStart() < 0) {
			throw new BadRequestException("'start' must be >= 0.");
		}
		// Read here too, so a malformed size is refused before the endpoint has done any work rather
		// than at whichever later line happens to ask for it.
		getSize();
	}

	/** @throws BadRequestException if the request's {@code start} is not a whole number */
	public int getStart() throws BadRequestException {
		return wholeNumber("start", rawStart, 0);
	}

	@Parameter(name = "start", in = ParameterIn.QUERY,
			description = "Zero-based index of the first result to return (pagination offset).",
			schema = @Schema(defaultValue = "0", minimum = "0"))
	public void setStart(int start) {
		this.rawStart = Integer.toString(start);
	}

	/**
	 * The requested page size, or {@link #DEFAULT_SIZE} when the request omitted {@code size}.
	 *
	 * @throws BadRequestException if the request's {@code size} is not a whole number
	 */
	public int getSize() throws BadRequestException {
		return getSize(DEFAULT_SIZE);
	}

	/**
	 * The requested page size, or {@code defaultWhenAbsent} when the request omitted {@code size}.
	 *
	 * @param defaultWhenAbsent the endpoint's own default; {@link #UNBOUNDED_SIZE} for a listing that
	 *        returns everything unless the caller asks for a page.
	 * @throws BadRequestException if the request's {@code size} is not a whole number
	 */
	public int getSize(int defaultWhenAbsent) throws BadRequestException {
		return wholeNumber("size", rawSize, defaultWhenAbsent);
	}

	// No `minimum` in the schema. It used to say 1, while the description, and every endpoint that
	// lists everything by default, tells the caller to pass -1 for "all rows": a client validating
	// its request against the document refused a request the server accepts. An upper bound is a
	// separate decision (issue #266).
	//
	// "Unless the endpoint's description states a limit" is there for file search. This text is
	// published on every endpoint that binds this class, and POST /v3/search/files does not return
	// every match for a non-positive size: Solr is asked for DefaultMaxSearchResultRows rows. The
	// search description states that limit. Without the qualifier the document promised every match
	// there, and a client could take a cut-off result for the whole of it.
	@Parameter(name = "size", in = ParameterIn.QUERY,
			description = "Maximum number of results to return per page. When the request omits it, "
			+ "the endpoint's own default applies (100 unless its description says otherwise). "
			+ "A non-positive value requests every matching row, unless the endpoint's description "
			+ "states a limit for it.")
	public void setSize(int size) {
		this.rawSize = Integer.toString(size);
	}

	/**
	 * Converts a query value. Strict on purpose: no trimming and nothing beyond what
	 * {@link Integer#parseInt(String)} takes, so the set of accepted values is the one JAX-RS accepted
	 * when it did this conversion. The message does not repeat the value, which is arbitrary input.
	 */
	private static int wholeNumber(String name, String raw, int whenAbsent) throws BadRequestException {
		if (raw == null || raw.isEmpty()) {
			return whenAbsent;
		}
		try {
			return Integer.parseInt(raw);
		} catch (NumberFormatException e) {
			throw new BadRequestException("'" + name + "' must be a whole number between "
					+ Integer.MIN_VALUE + " and " + Integer.MAX_VALUE + ".");
		}
	}
}
