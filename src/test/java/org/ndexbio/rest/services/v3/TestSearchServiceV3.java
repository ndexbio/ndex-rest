package org.ndexbio.rest.services.v3;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.MediaType;

import org.jboss.resteasy.mock.MockDispatcherFactory;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.jboss.resteasy.spi.Dispatcher;
import org.junit.Assert;
import org.junit.Test;
import org.ndexbio.common.models.search.SearchProvider;
import org.ndexbio.common.models.search.SearchProviderFactory;
import org.ndexbio.common.solr.SolrObjectFactory;
import org.ndexbio.common.solr.SolrUnavailableException;
import org.ndexbio.rest.exceptions.mappers.DefaultExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.NdexExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.SolrUnavailableExceptionMapper;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.network.query.CXObjectFilter;
import org.ndexbio.model.object.CXSimplePathQuery;
import org.ndexbio.model.object.SimpleFileQuery;
import org.ndexbio.model.object.network.VisibilityType;

import java.util.HashSet;
import java.util.Set;
import java.net.ConnectException;
import java.util.UUID;

import static org.easymock.EasyMock.*;

public class TestSearchServiceV3 {

    private static final SearchServiceV3 _searchService = new SearchServiceV3(null, null, null);

    /**
     * End to end through RESTEasy dispatch: Solr being unreachable answers 503, even with the
     * NdexException and Throwable catch-all mappers registered alongside the specific one.
     */
    @Test
    public void searchFilesAnswers503WhenSolrIsUnavailable() throws Exception {
        HttpServletRequest httpRequest = createNiceMock(HttpServletRequest.class);
        SearchProvider provider = createMock(SearchProvider.class);
        expect(provider.searchFiles(anyObject(SimpleFileQuery.class), isNull(), isNull(), anyInt(), anyInt()))
                .andThrow(new SolrUnavailableException(new ConnectException("Connection refused")));
        SearchProviderFactory providerFactory = createMock(SearchProviderFactory.class);
        expect(providerFactory.getSearchProvider()).andReturn(provider);
        SolrObjectFactory solrFactory = createMock(SolrObjectFactory.class);
        replay(httpRequest, provider, providerFactory, solrFactory);

        Dispatcher dispatcher = MockDispatcherFactory.createDispatcher();
        dispatcher.getRegistry().addSingletonResource(
                new SearchServiceV3(httpRequest, solrFactory, providerFactory));
        dispatcher.getProviderFactory().registerProvider(SolrUnavailableExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(NdexExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);

        MockHttpRequest request = MockHttpRequest.post("/v3/search/files")
                .content("{\"searchString\":\"brca1\"}".getBytes())
                .contentType(MediaType.APPLICATION_JSON);
        MockHttpResponse response = new MockHttpResponse();
        dispatcher.invoke(request, response);

        Assert.assertEquals(503, response.getStatus());
        Assert.assertTrue(response.getContentAsString(), response.getContentAsString()
                .contains(SolrUnavailableException.MESSAGE));
        verify(provider, providerFactory);
    }

    // ---------- parseUuid: direct unit tests ----------

    @Test
    public void parseUuidValid() throws BadRequestException {
        String input = "550e8400-e29b-41d4-a716-446655440000";
        UUID result = _searchService.parseUuid(input);
        Assert.assertEquals(UUID.fromString(input), result);
    }

    @Test
    public void parseUuidRoundTrip() throws BadRequestException {
        UUID original = UUID.randomUUID();
        UUID result = _searchService.parseUuid(original.toString());
        Assert.assertEquals(original, result);
    }

    @Test(expected = BadRequestException.class)
    public void parseUuidMalformed() throws BadRequestException {
        _searchService.parseUuid("not-a-uuid");
    }

    @Test(expected = BadRequestException.class)
    public void parseUuidEmpty() throws BadRequestException {
        _searchService.parseUuid("");
    }

    // Passes now that the null guard is in place.
    @Test(expected = BadRequestException.class)
    public void parseUuidNull() throws BadRequestException {
        _searchService.parseUuid(null);
    }

    // ---------- controllers: malformed UUID must be rejected before any DAO work ----------

    @Test(expected = BadRequestException.class)
    public void queryNetworkAsCXRejectsBadUuid() throws Exception {
        _searchService.queryNetworkAsCX("not-a-uuid", null, false, false, validPathQuery());
    }

    @Test(expected = BadRequestException.class)
    public void interconnectQueryRejectsBadUuid() throws Exception {
        _searchService.interconnectQuery("not-a-uuid", null, false, false, validPathQuery());
    }

    @Test(expected = BadRequestException.class)
    public void getNodeAttributesRejectsBadUuid() throws Exception {
        _searchService.getNodeAttributes("not-a-uuid", null, filterWithOneAttr());
    }

    // ---------- controllers: a VALID uuid is NOT rejected as malformed ----------
    // A valid UUID gets past parseUuid and then fails downstream (no DB/Configuration
    // in unit-test context -> NullPointerException). Any non-BadRequestException proves
    // parsing accepted the UUID, which is what we're asserting here.

    @Test
    public void queryNetworkAsCXAcceptsValidUuid() {
        try {
            _searchService.queryNetworkAsCX(UUID.randomUUID().toString(), null, false, false, validPathQuery());
        } catch (BadRequestException e) {
            Assert.fail("Valid UUID should not be rejected as a bad request: " + e.getMessage());
        } catch (Exception expectedDownstream) {
            // DAO/Configuration failure is expected: proves we got past parseUuid.
        }
    }

    @Test
    public void interconnectQueryAcceptsValidUuid() {
        try {
            _searchService.interconnectQuery(UUID.randomUUID().toString(), null, false, false, validPathQuery());
        } catch (BadRequestException e) {
            Assert.fail("Valid UUID should not be rejected as a bad request: " + e.getMessage());
        } catch (Exception expectedDownstream) {
            // expected
        }
    }

    @Test
    public void getNodeAttributesAcceptsValidUuid() {
        try {
            // Non-empty attributeNames so the only possible BadRequestException
            // would be from the UUID itself (which is valid here).
            _searchService.getNodeAttributes(UUID.randomUUID().toString(), null, filterWithOneAttr());
        } catch (BadRequestException e) {
            Assert.fail("Valid UUID should not be rejected as a bad request: " + e.getMessage());
        } catch (Exception expectedDownstream) {
            // expected
        }
    }

    // ---------- Swagger @Operation doc (F6/F3) ----------

    @Test
    public void searchFilesOperationDocReflectsMultiTypeAndAuthRules() throws Exception {
        java.lang.reflect.Method m = SearchServiceV3.class.getMethod(
                "searchFiles",
                org.ndexbio.model.object.SimpleFileQuery.class,
                org.ndexbio.model.object.network.VisibilityType.class,
                PagingParameters.class);
        io.swagger.v3.oas.annotations.Operation op =
                m.getAnnotation(io.swagger.v3.oas.annotations.Operation.class);
        Assert.assertNotNull("searchFiles must carry an @Operation doc", op);
        String desc = op.description();

        // Multi-type search is documented; the stale "networks only" text is gone.
        Assert.assertTrue("doc should mention folders", desc.toLowerCase().contains("folder"));
        Assert.assertTrue("doc should mention shortcuts", desc.toLowerCase().contains("shortcut"));
        Assert.assertFalse("stale 'only supports searching networks' text should be gone",
                desc.toLowerCase().contains("only supports searching networks"));

        // visibility semantics + the PRIVATE/UNLISTED auth requirement live on the @Parameter
        // (rendered in the Parameters table), not in the operation description.
        // Parameter order: (0) query, (1) visibility, (2) paging.
        io.swagger.v3.oas.annotations.Parameter visibilityParam = findParameterAnnotation(m, 1);
        Assert.assertNotNull("visibility must carry an @Parameter doc", visibilityParam);
        String vdesc = visibilityParam.description();
        Assert.assertTrue("visibility doc should mention PRIVATE", vdesc.contains("PRIVATE"));
        Assert.assertTrue("visibility doc should state the auth requirement",
                vdesc.toLowerCase().contains("authentic") || vdesc.toLowerCase().contains("credential"));
        Assert.assertTrue("visibility doc should note UNLISTED is not a valid search mode",
                vdesc.contains("UNLISTED"));

        // Omitting the parameter is the request most callers want and the one that changed, so the
        // doc has to say what each kind of caller gets rather than leaving anonymous to inference.
        Assert.assertTrue("visibility doc should say what omitting it returns: " + vdesc,
                vdesc.toLowerCase().contains("omit"));
        Assert.assertTrue("visibility doc should spell out the anonymous case: " + vdesc,
                vdesc.toLowerCase().contains("anonymous caller gets"));

        // A permission on the query is the other half of who-sees-what, and an anonymous WRITE or
        // ADMIN search returning nothing is surprising enough that it belongs in the contract.
        Assert.assertTrue("the operation doc should describe the permission field: " + desc,
                desc.toLowerCase().contains("permission"));
        Assert.assertTrue("the operation doc should state that anonymous WRITE/ADMIN finds nothing: " + desc,
                desc.toLowerCase().contains("empty result set"));
    }

    @Test
    public void searchFilesDocumentsTheResponsesItCanReturn() throws Exception {
        java.lang.reflect.Method m = SearchServiceV3.class.getMethod(
                "searchFiles",
                org.ndexbio.model.object.SimpleFileQuery.class,
                org.ndexbio.model.object.network.VisibilityType.class,
                PagingParameters.class);
        io.swagger.v3.oas.annotations.responses.ApiResponses responses =
                m.getAnnotation(io.swagger.v3.oas.annotations.responses.ApiResponses.class);
        Assert.assertNotNull("searchFiles must document its responses", responses);

        java.util.Set<String> codes = new java.util.HashSet<>();
        for (io.swagger.v3.oas.annotations.responses.ApiResponse r : responses.value()) {
            codes.add(r.responseCode());
        }
        // Both rejections are reachable from the visibility parameter alone, so a client needs them
        // documented to tell a bad request from a missing credential.
        Assert.assertTrue("200 must be documented, got " + codes, codes.contains("200"));
        Assert.assertTrue("400 (UNLISTED) must be documented, got " + codes, codes.contains("400"));
        Assert.assertTrue("401 (anonymous PRIVATE) must be documented, got " + codes, codes.contains("401"));
    }

    /**
     * Omitting visibility is a request for one ranked result set spanning every partition the caller may
     * see, so it has to pass the guards that reject a visibility rather than be defaulted to one. The
     * call still fails further on, where the search provider is resolved — that is infrastructure this
     * test has no business standing up, and it is not a rejection of the request.
     */
    @Test
    public void searchFilesAcceptsAnOmittedVisibility() throws Exception {
        try {
            _searchService.searchFiles(new SimpleFileQuery(), null, new PagingParameters());
        } catch (BadRequestException | UnauthorizedOperationException e) {
            Assert.fail("an omitted visibility must not be rejected: " + e);
        } catch (Exception reachedTheSearchProvider) {
            // expected: the guards let it through
        }
    }

    @Test(expected = BadRequestException.class)
    public void searchFilesRejectsUnlistedVisibility() throws Exception {
        // UNLISTED is not a valid search mode; rejected before the auth lookup.
        _searchService.searchFiles(new SimpleFileQuery(), VisibilityType.UNLISTED, new PagingParameters());
    }

    // ---------- the query endpoints: what a caller cannot guess from the signature ----------

    private static java.lang.reflect.Method queryEndpoint(String name) throws Exception {
        return SearchServiceV3.class.getMethod(name, String.class, String.class, boolean.class, boolean.class,
                org.ndexbio.model.object.CXSimplePathQuery.class);
    }

    private static java.util.Map<String, String> documentedResponses(java.lang.reflect.Method m) {
        io.swagger.v3.oas.annotations.responses.ApiResponses responses =
                m.getAnnotation(io.swagger.v3.oas.annotations.responses.ApiResponses.class);
        Assert.assertNotNull(m.getName() + " must document its responses", responses);
        java.util.Map<String, String> byCode = new java.util.HashMap<>();
        for (io.swagger.v3.oas.annotations.responses.ApiResponse r : responses.value()) {
            byCode.put(r.responseCode(), r.description());
        }
        return byCode;
    }

    /**
     * Status 200 is sent before the query has run, so a result that failed part-way or was stopped at
     * the edge limit has it too. A caller who trusts the status shows an incomplete network.
     */
    @Test
    public void theQueryEndpointsSayThatStatus200IsNotASuccess() throws Exception {
        for (String name : new String[] {"queryNetworkAsCX", "interconnectQuery"}) {
            java.lang.reflect.Method m = queryEndpoint(name);
            String desc = m.getAnnotation(io.swagger.v3.oas.annotations.Operation.class).description();
            Assert.assertTrue(name + " should say that a query can fail and still answer 200: " + desc,
                    desc.contains("A query can fail part-way and still answer 200"));
            Assert.assertTrue(name + " should say why: the result is built and sent piece by piece: " + desc,
                    desc.contains("builds it piece by piece and sends each piece as it is ready"));
            Assert.assertTrue(name + " should tell the caller to check the last element: " + desc,
                    desc.contains("Check the last element of the result every time"));
            Assert.assertTrue(name + " should say what makes a result valid: " + desc,
                    desc.contains("valid only if that element is the status aspect with `success` true"));
            // A failed CX2 result has no status aspect, so a client that looks for one finds none.
            Assert.assertTrue(name + " should say that an incomplete CX2 result has no status aspect: " + desc,
                    desc.contains("does not end with a status aspect"));
            // In CX2 the failed element is not inside a status list, unlike the one of a success.
            Assert.assertTrue(name + " should show the failed element of a CX2 result: " + desc,
                    desc.contains("{\"success\":false,\"error\":\"...\"}"));
            Assert.assertTrue(name + " should name the error of the edge limit: " + desc,
                    desc.contains("EdgeLimitExceeded"));
            Assert.assertTrue("the 200 of " + name + " should say it can be a failed result",
                    documentedResponses(m).get("200").contains("`success` is false"));
        }
    }

    @Test
    public void theInterconnectEndpointSaysWhatItReturns() throws Exception {
        String desc = queryEndpoint("interconnectQuery")
                .getAnnotation(io.swagger.v3.oas.annotations.Operation.class).description();
        Assert.assertTrue("which nodes an interconnect query adds: " + desc,
                desc.contains("directly connected to two or more different starting nodes"));
        Assert.assertTrue("that a larger depth does not reach further: " + desc,
                desc.contains("above 2 does not reach further"));
        // The description it had. An interconnect result also has the edges between the nodes it added.
        Assert.assertFalse("it is not 'all paths' between the query nodes: " + desc,
                desc.contains("all paths start and end"));
    }

    @Test
    public void theQueryEndpointsDescribeTheCoordinatesParameter() throws Exception {
        for (String name : new String[] {"queryNetworkAsCX", "interconnectQuery"}) {
            // (0) networkId, (1) accesskey, (2) save, (3) preserveCoordinates, (4) the query
            io.swagger.v3.oas.annotations.Parameter coordinates = findParameterAnnotation(queryEndpoint(name), 3);
            Assert.assertNotNull("preserveCoordinates of " + name + " must carry an @Parameter doc", coordinates);
            Assert.assertTrue(coordinates.description(), coordinates.description().contains("coordinates"));
            Assert.assertTrue("it should say what the default does: " + coordinates.description(),
                    coordinates.description().contains("By default they are left out"));
        }
    }

    @Test
    public void theQueryEndpointsDocumentTheResponsesTheyCanReturn() throws Exception {
        for (String name : new String[] {"queryNetworkAsCX", "interconnectQuery"}) {
            java.util.Map<String, String> responses = documentedResponses(queryEndpoint(name));
            for (String code : new String[] {"200", "400", "401", "404", "500", "503"}) {
                Assert.assertTrue(name + " should document " + code + ", it documents " + responses.keySet(),
                        responses.containsKey(code));
            }
            // An error of the query service arrives as 500, whatever it was there.
            Assert.assertTrue(responses.get("500").contains("query service"));
        }
    }

    /**
     * interconnectquery refuses to save, and has done so since it was written. Its documentation
     * promised a 201 all the same.
     */
    @Test
    public void interconnectQueryRefusesToSaveAndSaysSo() throws Exception {
        try {
            _searchService.interconnectQuery(UUID.randomUUID().toString(), null, true, false, validPathQuery());
            Assert.fail("save=true should be refused");
        } catch (org.ndexbio.model.exceptions.NdexException e) {
            Assert.assertEquals("Saving CX2 result is not implemented yet.", e.getMessage());
        }

        java.lang.reflect.Method m = queryEndpoint("interconnectQuery");
        Assert.assertFalse("a 201 that cannot happen should not be documented",
                documentedResponses(m).containsKey("201"));
        io.swagger.v3.oas.annotations.Parameter save = findParameterAnnotation(m, 2);
        Assert.assertNotNull("the save parameter must say that it is not available", save);
        Assert.assertTrue(save.description(), save.description().contains("Not available"));
        Assert.assertTrue("it should quote the message a caller gets: " + save.description(),
                save.description().contains("Saving CX2 result is not implemented yet."));
    }

    /** query does not refuse save=true, so its documentation has to be what keeps a caller from it. */
    @Test
    public void theQueryEndpointWarnsAgainstSave() throws Exception {
        io.swagger.v3.oas.annotations.Parameter save = findParameterAnnotation(queryEndpoint("queryNetworkAsCX"), 2);
        Assert.assertNotNull("the save parameter must carry an @Parameter doc", save);
        Assert.assertTrue(save.description(), save.description().startsWith("Do not use"));
        Assert.assertTrue(save.description(), save.description().contains("not implemented"));
    }

    private static io.swagger.v3.oas.annotations.Parameter findParameterAnnotation(
            java.lang.reflect.Method m, int paramIndex) {
        for (java.lang.annotation.Annotation a : m.getParameterAnnotations()[paramIndex]) {
            if (a instanceof io.swagger.v3.oas.annotations.Parameter) {
                return (io.swagger.v3.oas.annotations.Parameter) a;
            }
        }
        return null;
    }

    // ---------- PagingParameters (reusable @BeanParam model) ----------

    @Test
    public void pagingParametersDefaults() throws Exception {
        PagingParameters p = new PagingParameters();
        Assert.assertEquals(0, p.getStart());
        Assert.assertEquals(100, p.getSize());
    }

    @Test
    public void pagingParametersRoundTrip() throws Exception {
        PagingParameters p = new PagingParameters(50, 25);
        Assert.assertEquals(50, p.getStart());
        Assert.assertEquals(25, p.getSize());
        p.setStart(5);
        p.setSize(10);
        Assert.assertEquals(5, p.getStart());
        Assert.assertEquals(10, p.getSize());
    }

    /**
     * What the OpenAPI document says about start and size, read the way the server builds it.
     *
     * <p>Both are bound as strings so that a malformed value can be answered with a 400 (see
     * PagingParameters), and swagger-core types a bean parameter from its Java property. This pins
     * that they are still published as integers, which is what a generated client relies on.</p>
     *
     * <p>size has no minimum. It used to declare 1, with a test here asserting it so that 0 would not
     * be advertised as an ordinary page size. But -1 is the documented way to ask a listing for
     * every row, and a client that validates its request against the document refused that request
     * before sending it. The description is what says a non-positive value is special; the schema
     * now only says what the server accepts. An upper bound is a separate decision (issue #266).</p>
     */
    @Test
    public void pagingParametersAreDocumentedAsIntegersAndSizeHasNoMinimum() {
        io.swagger.v3.oas.models.Operation searchFiles =
                new io.swagger.v3.jaxrs2.Reader(new io.swagger.v3.oas.models.OpenAPI())
                        .read(SearchServiceV3.class).getPaths().get("/v3/search/files").getPost();

        io.swagger.v3.oas.models.parameters.Parameter start = null;
        io.swagger.v3.oas.models.parameters.Parameter size = null;
        for (io.swagger.v3.oas.models.parameters.Parameter parameter : searchFiles.getParameters()) {
            if ("start".equals(parameter.getName())) start = parameter;
            if ("size".equals(parameter.getName())) size = parameter;
        }
        Assert.assertNotNull("start must be documented", start);
        Assert.assertNotNull("size must be documented", size);

        Assert.assertEquals("query", start.getIn());
        Assert.assertEquals("integer", start.getSchema().getType());
        Assert.assertEquals("int32", start.getSchema().getFormat());
        // A zero offset is valid, and a negative one is refused wherever validate() is called.
        Assert.assertEquals(0, java.math.BigDecimal.ZERO.compareTo(start.getSchema().getMinimum()));
        Assert.assertEquals("0", String.valueOf(start.getSchema().getDefault()));

        Assert.assertEquals("query", size.getIn());
        Assert.assertEquals("integer", size.getSchema().getType());
        Assert.assertEquals("int32", size.getSchema().getFormat());
        Assert.assertNull("size=-1 is accepted and documented, so the schema must not exclude it",
                size.getSchema().getMinimum());
        Assert.assertTrue("size description should mention the default (100)",
                size.getDescription().contains("100"));
        Assert.assertTrue("size description should say what a non-positive value means",
                size.getDescription().contains("non-positive"));
    }

    /**
     * File search does not return every match for a non-positive size: Solr is asked for
     * DefaultMaxSearchResultRows rows (NFSIndexManager.configureQuery, pinned by the
     * testConfigureQuery_ZeroOrNegativeLimit_UsesDefault tests). The description of size is shared
     * with the listings, where a non-positive value does return everything, and it used to promise
     * "every matching row" here as well. A client that believed it could take a cut-off result for
     * the whole of it. So the shared text must leave room for a limit, and this endpoint must state
     * its own and say how to tell that more remains. Only the document is checked: what search does
     * with a non-positive size is a decision for issue #266.
     *
     * <p>How to read every match is checked as well, because two earlier wordings got it wrong.</p>
     * <ul>
     * <li>The first said to ask for more whenever numFound exceeded the number of files on the page.
     * That holds on the first page only: with 150 matches, start=100 returns the last 50, and 150 is
     * still more than 50.</li>
     * <li>The second counted the offset, but advanced by the number of files returned and stopped on
     * an empty page. start and numFound count Solr hits, while the files are only the hits
     * PostgreSQL can still return, so a page can be short or empty before the end (pinned by
     * TestNFSSearchProvider.testSearchFiles_PageCanBeEmptyWhileHitsRemain). That rule could stop
     * early, and asked for some hits twice.</li>
     * </ul>
     * <p>The rule that holds counts in size: a positive size, start advanced by it, and the end when
     * the next start reaches numFound.</p>
     */
    @Test
    public void searchFilesDocumentsThatANonPositiveSizeIsLimited() {
        io.swagger.v3.oas.models.Operation searchFiles =
                new io.swagger.v3.jaxrs2.Reader(new io.swagger.v3.oas.models.OpenAPI())
                        .read(SearchServiceV3.class).getPaths().get("/v3/search/files").getPost();

        String sizeDescription = null;
        for (io.swagger.v3.oas.models.parameters.Parameter parameter : searchFiles.getParameters()) {
            if ("size".equals(parameter.getName())) sizeDescription = parameter.getDescription();
        }
        Assert.assertNotNull("size must be documented", sizeDescription);
        Assert.assertTrue("the shared size description must not promise every row on every endpoint: "
                + sizeDescription,
                sizeDescription.contains("unless the endpoint's description states a limit"));

        String description = searchFiles.getDescription();
        Assert.assertTrue("search must say a non-positive size does not return every match: " + description,
                description.contains("non-positive size") && description.contains("does not return every match"));
        Assert.assertTrue("search must name the setting that limits it: " + description,
                description.contains("DefaultMaxSearchResultRows"));
        Assert.assertTrue("search must say where the total is, so a caller can tell more remains: "
                + description, description.contains("numFound"));
        // The description is a text block, so its line breaks are part of the string.
        String flowed = description.replaceAll("\\s+", " ");
        Assert.assertTrue("the rule must ask for a positive size: " + flowed,
                flowed.contains("request a positive size"));
        Assert.assertTrue("the rule must advance by size: " + flowed,
                flowed.contains("advance start by that size after each page"));
        Assert.assertTrue("the rule must end on numFound: " + flowed,
                flowed.contains("stop when the next start reaches or exceeds `numFound`"));
        Assert.assertTrue("the description must say a page can be short or empty before the end: " + flowed,
                flowed.contains("fewer files than size, or none at all, without being the last page"));
        // The two rules that were wrong must not come back.
        Assert.assertFalse("an empty page is not the end: " + flowed,
                flowed.contains("A page with no files also ends the listing"));
        Assert.assertFalse("advancing by the files returned repeats hits: " + flowed,
                flowed.contains("add the number of files returned to start"));
    }

    /**
     * A start that is not a number used to fail inside JAX-RS, before the method ran, and the
     * application's catch-all mapper turned that into a 500. Dispatched here with that mapper
     * registered, as the application has it: without it the mock dispatcher answers 404 for the old
     * failure and the difference from production disappears.
     */
    @Test
    public void searchFilesAnswers400ForAStartThatIsNotANumber() throws Exception {
        HttpServletRequest httpRequest = createNiceMock(HttpServletRequest.class);
        // No search may be run for a request that is refused.
        SearchProvider provider = createMock(SearchProvider.class);
        SearchProviderFactory providerFactory = createNiceMock(SearchProviderFactory.class);
        expect(providerFactory.getSearchProvider()).andReturn(provider).anyTimes();
        SolrObjectFactory solrFactory = createMock(SolrObjectFactory.class);
        replay(httpRequest, provider, providerFactory, solrFactory);

        Dispatcher dispatcher = MockDispatcherFactory.createDispatcher();
        dispatcher.getRegistry().addSingletonResource(
                new SearchServiceV3(httpRequest, solrFactory, providerFactory));
        dispatcher.getProviderFactory().registerProvider(
                org.ndexbio.rest.exceptions.mappers.BadRequestExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(NdexExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);

        for (String query : new String[] { "start=abc", "size=abc", "size=2147483648" }) {
            MockHttpRequest request = MockHttpRequest.post("/v3/search/files?" + query)
                    .content("{\"searchString\":\"brca1\"}".getBytes())
                    .contentType(MediaType.APPLICATION_JSON);
            MockHttpResponse response = new MockHttpResponse();
            dispatcher.invoke(request, response);
            Assert.assertEquals(query + ": " + response.getContentAsString(), 400, response.getStatus());
        }
        verify(provider);
    }

    // ---------- helpers ----------

    private static CXSimplePathQuery validPathQuery() {
        CXSimplePathQuery q = new CXSimplePathQuery();
        q.setSearchString("test");
        q.setSearchDepth(1);
        return q;
    }

    private static CXObjectFilter filterWithOneAttr() {
        CXObjectFilter f = new CXObjectFilter();
        Set<String> names = new HashSet<>();
        names.add("name");
        f.setAttributeNames(names);
        return f;
    }
}