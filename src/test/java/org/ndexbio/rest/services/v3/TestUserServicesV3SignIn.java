package org.ndexbio.rest.services.v3;

import static org.easymock.EasyMock.createMock;
import static org.easymock.EasyMock.expect;
import static org.easymock.EasyMock.replay;
import static org.easymock.EasyMock.verify;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.jboss.resteasy.mock.MockDispatcherFactory;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.jboss.resteasy.spi.Dispatcher;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.ndexbio.model.object.User;
import org.ndexbio.rest.exceptions.mappers.BadRequestExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.DefaultExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.NdexExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.NotSupportedExceptionMapper;
import org.ndexbio.rest.services.NdexService;
import org.ndexbio.security.OAuthAuthenticator;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.jaxrs2.Reader;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;

/**
 * The media type of the {@code POST /v3/users/signin} request body (issue #170).
 *
 * <p>The endpoint reads a JSON object, but its documentation did not say so, and the OpenAPI
 * document listed the body as {@code *}{@code /*}. Swagger UI builds its request from that document
 * and sent {@code Content-Type: *}{@code /*}, which the server tried to read as a multipart form and
 * answered with a 500.</p>
 *
 * <p>The fix is in the document only. These tests check both halves of that: the document now leads
 * a caller to a request that signs the user in, and the server still reads every request it read
 * before, including JSON sent under a media type the document does not list.</p>
 */
public class TestUserServicesV3SignIn {

	private static final String ID_TOKEN = "<YOUR TOKEN>";
	private static final String SIGN_IN_BODY = "{\"idToken\": \"" + ID_TOKEN + "\"}";

	private Dispatcher dispatcher;
	private OAuthAuthenticator authenticator;
	private OAuthAuthenticator authenticatorBeforeTest;

	private record Reply(int status, String body) {}

	@Before
	public void setup() {
		authenticatorBeforeTest = NdexService.getOAuthAuthenticator();
		authenticator = createMock(OAuthAuthenticator.class);
		NdexService.setOAuthAuthenticator(authenticator);

		dispatcher = MockDispatcherFactory.createDispatcher();
		dispatcher.getRegistry().addSingletonResource(new UserServicesV3(createMock(HttpServletRequest.class)));
		// The mappers the deployed application registers for the outcomes exercised here.
		dispatcher.getProviderFactory().registerProvider(NdexExceptionMapper.class);
		dispatcher.getProviderFactory().registerProvider(BadRequestExceptionMapper.class);
		dispatcher.getProviderFactory().registerProvider(NotSupportedExceptionMapper.class);
		dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);
	}

	@After
	public void restoreAuthenticator() {
		NdexService.setOAuthAuthenticator(authenticatorBeforeTest);
	}

	/** The authenticator knows one token and the user it belongs to. */
	private void expectSignInOf(String idToken) throws Exception {
		expectSignInsOf(idToken, 1);
	}

	private void expectSignInsOf(String idToken, int times) throws Exception {
		User user = new User();
		user.setExternalId(UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"));
		user.setUserName("tester");
		expect(authenticator.getUserByIdToken(idToken)).andReturn(user).times(times);
		replay(authenticator);
	}

	/** @param contentType the Content-Type header to send, or null to send none */
	private Reply signIn(String contentType, String body) throws Exception {
		MockHttpRequest request = MockHttpRequest.post("/v3/users/signin")
				.content(body.getBytes(StandardCharsets.UTF_8));
		if (contentType != null)
			request.header("Content-Type", contentType);
		try (MockHttpResponse response = new MockHttpResponse()) {
			dispatcher.invoke(request, response);
			return new Reply(response.getStatus(), response.getContentAsString());
		}
	}

	private static Content documentedSignInBody() {
		OpenAPI document = new Reader(new OpenAPI()).read(UserServicesV3.class);
		return document.getPaths().get("/v3/users/signin").getPost().getRequestBody().getContent();
	}

	@Test
	public void theOpenApiDocumentListsTheSignInBodyAsJsonOnly() {
		assertEquals("Swagger UI sends the media type the document lists, so it must list JSON and nothing else",
				Collections.singleton("application/json"), documentedSignInBody().keySet());
	}

	@Test
	public void theOpenApiDocumentDeclaresIdTokenAsARequiredString() {
		// An example alone tells a person what to send. A generated client or a schema validator
		// reads the declared properties, so the field has to be declared too.
		Schema<?> body = documentedSignInBody().get("application/json").getSchema();

		assertEquals("object", body.getType());
		assertEquals(Collections.singletonList("idToken"), body.getRequired());
		assertNotNull("idToken should be a declared property", body.getProperties());
		Schema<?> idToken = (Schema<?>) body.getProperties().get("idToken");
		assertNotNull("idToken should be a declared property", idToken);
		assertEquals("string", idToken.getType());
	}

	@Test
	public void theRequestSwaggerUiBuildsFromTheDocumentSignsTheUserIn() throws Exception {
		Content documented = documentedSignInBody();
		String contentType = documented.keySet().iterator().next();
		MediaType body = documented.get(contentType);
		assertNotNull("the document should carry an example body to fill in", body.getSchema().getExample());
		String exampleBody = new ObjectMapper().writeValueAsString(body.getSchema().getExample());

		expectSignInOf(ID_TOKEN);
		Reply reply = signIn(contentType, exampleBody);

		assertEquals(reply.body(), 200, reply.status());
		assertTrue(reply.body(), reply.body().contains("\"userName\":\"tester\""));
		verify(authenticator);
	}

	@Test
	public void aJsonBodyWithACharsetParameterSignsTheUserIn() throws Exception {
		// What the ndex2 Python client sends; browsers and axios send plain application/json.
		expectSignInOf(ID_TOKEN);

		Reply reply = signIn("application/json;charset=UTF-8", SIGN_IN_BODY);

		assertEquals(reply.body(), 200, reply.status());
		verify(authenticator);
	}

	@Test
	public void jsonSentUnderAnotherJsonMediaTypeStillSignsTheUserIn() throws Exception {
		// The server read these as JSON before the document was fixed, and a caller may rely on it.
		// Declaring @Consumes("application/json") on the endpoint would refuse both with 415.
		String[] otherJsonTypes = { "text/json", "application/vnd.example+json" };
		expectSignInsOf(ID_TOKEN, otherJsonTypes.length);

		for (String contentType : otherJsonTypes) {
			Reply reply = signIn(contentType, SIGN_IN_BODY);

			assertEquals("Content-Type " + contentType + ": " + reply.body(), 200, reply.status());
		}
		verify(authenticator);
	}

	@Test
	public void aBodyNotSentAsJsonIsRefusedWith415() throws Exception {
		replay(authenticator); // no expectations: a refused request must not reach the authenticator

		// curl -d sends a form by default; the last one sends no Content-Type header at all.
		for (String contentType : new String[] { "application/x-www-form-urlencoded", "text/plain", null }) {
			Reply reply = signIn(contentType, SIGN_IN_BODY);

			assertEquals("Content-Type " + contentType + ": " + reply.body(), 415, reply.status());
			assertTrue(reply.body(), reply.body().contains("NDEx_Unsupported_Media_Type"));
		}
		verify(authenticator);
	}

	@Test
	public void aJsonBodyWithoutIdTokenIsRefusedWith400() throws Exception {
		// What the document's "required" promises: the field is not optional on the server either.
		replay(authenticator); // no expectations: without a token there is nothing to authenticate

		Reply reply = signIn("application/json", "{\"id_token\": \"" + ID_TOKEN + "\"}");

		assertEquals(reply.body(), 400, reply.status());
		assertTrue(reply.body(), reply.body().contains("idToken is missing"));
		verify(authenticator);
	}
}
