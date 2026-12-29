package org.ndexbio.rest.exceptions.mappers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.jboss.resteasy.mock.MockDispatcherFactory;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.jboss.resteasy.spi.Dispatcher;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.ndexbio.rest.NdexRestApi;
import org.ndexbio.rest.TestConfigHelper;

@RunWith(JUnit4.class)
public class TestNotFoundExceptionMapper {

	@Test
	public void unknownPathIsNotFoundWithTheNdexErrorBody() throws Exception {
		TestConfigHelper.initIfNeeded();
		Dispatcher dispatcher = MockDispatcherFactory.createDispatcher();
		for (Object provider : new NdexRestApi().getSingletons()) {
			dispatcher.getProviderFactory().registerProviderInstance(provider);
		}

		for (String path : new String[] { "/v2/nosuchthing", "/v3/nosuchthing" }) {
			MockHttpResponse response = new MockHttpResponse();
			dispatcher.invoke(MockHttpRequest.get(path), response);

			assertEquals(path, 404, response.getStatus());
			assertEquals("application/json", response.getOutputHeaders().getFirst("Content-Type").toString());
			assertTrue(response.getContentAsString(), response.getContentAsString().contains("NDEx_Object_Not_Found_Exception"));
		}
	}
}
