package org.ndexbio.rest.services;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;
import org.ndexbio.model.object.CXSimplePathQuery;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

/**
 * What {@code POST /v2/search/network/{networkId}/query} and {@code .../interconnectquery} promise
 * their callers.
 *
 * <p>These endpoints pass the request to the NDEx Neighborhood Query service and send its answer on
 * as it comes in. Two things about that answer cannot be guessed from the signature, and a caller
 * who gets them wrong shows a wrong network: status 200 is sent before the query has run, so a
 * failed or cut-off result also has it, and the interconnect query is not "the paths between the
 * query nodes". The description is the only place a client learns either.</p>
 */
public class TestSearchServiceV2Doc {

	private static Method method(String name) throws Exception {
		return SearchServiceV2.class.getMethod(name, String.class, String.class, boolean.class,
				CXSimplePathQuery.class);
	}

	private static String description(String name) throws Exception {
		Operation op = method(name).getAnnotation(Operation.class);
		Assert.assertNotNull(name + " must carry an @Operation doc", op);
		return op.description();
	}

	private static ApiResponse response(String name, String code) throws Exception {
		ApiResponses responses = method(name).getAnnotation(ApiResponses.class);
		Assert.assertNotNull(name + " must document its responses", responses);
		for (ApiResponse r : responses.value()) {
			if (code.equals(r.responseCode())) {
				return r;
			}
		}
		return null;
	}

	@Test
	public void bothEndpointsSayThatStatus200IsNotASuccess() throws Exception {
		for (String name : new String[] { "queryNetworkAsCX", "interconnectQuery" }) {
			String desc = description(name);
			Assert.assertTrue(name + " should say that a query can fail and still answer 200: " + desc,
					desc.contains("A query can fail part-way and still answer 200"));
			Assert.assertTrue(name + " should say why: the result is built and sent piece by piece: " + desc,
					desc.contains("builds it piece by piece and sends each piece as it is ready"));
			Assert.assertTrue(name + " should tell the caller to check the last element: " + desc,
					desc.contains("Check the last element of the result every time"));
			Assert.assertTrue(name + " should say what makes a result valid: " + desc,
					desc.contains("valid only if that element is the status aspect with `success` true"));
			Assert.assertTrue(name + " should show what a failed result ends with: " + desc,
					desc.contains("\"success\":false"));
			Assert.assertTrue(name + " should name the error of the edge limit: " + desc,
					desc.contains("EdgeLimitExceeded"));

			ApiResponse ok = response(name, "200");
			Assert.assertNotNull(name + " must document 200", ok);
			Assert.assertTrue("the 200 of " + name + " should say it can be a failed result: " + ok.description(),
					ok.description().contains("`success` is false"));
			Assert.assertTrue("the 200 of " + name + " should say that it is not a success: " + ok.description(),
					ok.description().contains("This status does not say that the query worked"));
		}
	}

	@Test
	public void theQueryEndpointNamesBothOfItsQueries() throws Exception {
		String desc = description("queryNetworkAsCX");
		Assert.assertTrue("neighborhood: " + desc, desc.contains("neighborhood query"));
		Assert.assertTrue("adjacent, and what asks for it: " + desc,
				desc.contains("adjacent query") && desc.contains("`directOnly`"));
	}

	@Test
	public void theInterconnectEndpointSaysWhatItReturns() throws Exception {
		String desc = description("interconnectQuery");
		Assert.assertTrue("the direct query: " + desc, desc.contains("direct query"));
		Assert.assertTrue("which nodes an interconnect query adds: " + desc,
				desc.contains("directly connected to two or more different starting nodes"));
		Assert.assertTrue("that a larger depth does not reach further: " + desc,
				desc.contains("above 2 does not reach further"));
		// The description it had. An interconnect result also has the edges between the nodes it added.
		Assert.assertFalse("it is not 'all the paths' between the query nodes: " + desc,
				desc.contains("all the paths must start and end"));
	}

	@Test
	public void bothEndpointsSayHowTheStartingNodesAreGiven() throws Exception {
		for (String name : new String[] { "queryNetworkAsCX", "interconnectQuery" }) {
			String desc = description(name);
			Assert.assertTrue(name + ": " + desc,
					desc.contains("When `nodeIds` is given, `searchString` is not used"));
			Assert.assertTrue(name + " should say what this server does to the depth: " + desc,
					desc.contains("below 1 is taken as 1"));
		}
	}

	@Test
	public void bothEndpointsDocumentTheResponsesTheyCanReturn() throws Exception {
		for (String name : new String[] { "queryNetworkAsCX", "interconnectQuery" }) {
			ApiResponses responses = method(name).getAnnotation(ApiResponses.class);
			Set<String> codes = new HashSet<>();
			for (ApiResponse r : responses.value()) {
				codes.add(r.responseCode());
			}
			for (String code : new String[] { "200", "201", "400", "401", "404", "500", "503" }) {
				Assert.assertTrue(name + " should document " + code + ", it documents " + codes, codes.contains(code));
			}
			// An error of the query service arrives as 500, whatever it was there.
			Assert.assertTrue(response(name, "500").description().contains("query service"));
		}
	}

	@Test
	public void bothEndpointsDescribeTheSaveParameter() throws Exception {
		for (String name : new String[] { "queryNetworkAsCX", "interconnectQuery" }) {
			Parameter save = null;
			// (0) networkId, (1) accesskey, (2) save, (3) the query
			for (Annotation a : method(name).getParameterAnnotations()[2]) {
				if (a instanceof Parameter) {
					save = (Parameter) a;
				}
			}
			Assert.assertNotNull("the save parameter of " + name + " must carry an @Parameter doc", save);
			Assert.assertTrue(save.description(), save.description().contains("201"));
			Assert.assertTrue(save.description(), save.description().contains("signed in"));
		}
	}
}
