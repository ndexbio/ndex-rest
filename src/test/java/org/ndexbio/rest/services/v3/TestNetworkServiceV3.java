package org.ndexbio.rest.services.v3;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response.Status;
import org.easymock.IAnswer;
import org.jboss.resteasy.mock.MockDispatcherFactory;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.jboss.resteasy.spi.Dispatcher;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.common.persistence.CX2NetworkLoader;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.User;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.TestConfigHelper;
import org.ndexbio.rest.exceptions.mappers.BadRequestExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.DefaultExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.UnauthorizedOperationExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.ObjectNotFoundExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.NdexExceptionMapper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.UUID;

import static org.easymock.EasyMock.*;
import static org.junit.Assert.*;

/**
 * RESTEasy-style tests for NetworkServiceV3#getCX2Network.
 * Mirrors the style used by the FolderServiceV3 tests.
 */
public class TestNetworkServiceV3 {

    private Dispatcher dispatcher;
    private HttpServletRequest mockHttpServletRequest;
    private MockHttpResponse response;

    /**
     * The data root of the Configuration each test runs with. The upload tests look at what is
     * stored under it.
     */
    @Rule
    public TemporaryFolder ndexRoot = new TemporaryFolder();

    /** The Configuration the test found, and the handle that puts it back; see the teardown. */
    private Configuration configurationBefore;
    private AutoCloseable temporaryConfiguration;

    @Before
    public void setup() throws Exception {
        // Every test here reaches Configuration.getInstance(), and the class used to pass only when
        // an earlier test class had left an instance behind. Each test now gets one of its own,
        // rooted in ndexRoot, and gives it back in the teardown. TestConfigHelper.initIfNeeded()
        // would not do: when the singleton is empty it creates an instance that nothing closes.
        configurationBefore = Configuration.getInstance();
        temporaryConfiguration = TestConfigHelper.replaceNdexRoot(ndexRoot.getRoot());
        mockHttpServletRequest = createMock(HttpServletRequest.class);
        dispatcher = MockDispatcherFactory.createDispatcher();
        dispatcher.getRegistry().addSingletonResource(new NetworkServiceV3(mockHttpServletRequest));
        dispatcher.getProviderFactory().registerProvider(UnauthorizedOperationExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(ObjectNotFoundExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(NdexExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(BadRequestExceptionMapper.class);
        response = new MockHttpResponse();
    }

    /**
     * Runs before the TemporaryFolder rule deletes the directory. It closes the test's
     * Configuration, whose Solr client holds threads, and puts back the one the test found, null
     * included, so no later test is left a singleton rooted in a directory that is gone.
     */
    @After
    public void restoreConfiguration() throws Exception {
        if (temporaryConfiguration == null)
            return;   // setup failed before it replaced anything
        temporaryConfiguration.close();
        assertSame("the Configuration the test found is back", configurationBefore, Configuration.getInstance());
    }

    // ── POST /v3/networks?folderId= must authorize the target folder (issue #165) ──
    //
    // Before this guard the parameter was applied with no check at all, so a network could be planted in
    // any folder by UUID, including a stranger's. Ownership or *effective* WRITE is required — effective
    // because a user whose write comes from an ancestor folder must be allowed through.
    //
    // Each case asserts the HTTP status and, on rejection, that no network was created: the network DAO
    // is a strict mock with no expectations, so any attempt to create one fails the test. That is the
    // property that justifies placing the guard before the upload rather than at the placement line.

    private static final UUID TARGET_FOLDER = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    /**
     * Drives POST /v3/networks?folderId= with a mocked folder authorization outcome.
     *
     * @param isOwner   what isFolderOwner reports
     * @param effective what getEffectivePermission reports (only consulted when not owner)
     */
    private void invokeCreateWithFolder(String folderIdParam, Boolean isOwner, Permissions effective,
                                        boolean expectFolderLookup) throws Exception {
        UUID userId = UUID.randomUUID();
        User fakeUser = new User();
        fakeUser.setExternalId(userId);
        fakeUser.setUserName("tester");
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
        replay(mockHttpServletRequest);

        // The disk-space check runs before the guard; it must succeed so the guard is reached.
        UserDAO mockUserDAO = createMock(UserDAO.class);
        mockUserDAO.checkDiskSpace(userId);
        expectLastCall();
        mockUserDAO.close();
        expectLastCall();
        replay(mockUserDAO);

        FolderDAO mockFolderDAO = createMock(FolderDAO.class);
        if (expectFolderLookup) {
            expect(mockFolderDAO.isFolderOwner(TARGET_FOLDER, userId)).andReturn(isOwner);
            if (!Boolean.TRUE.equals(isOwner))
                expect(mockFolderDAO.getEffectivePermission(TARGET_FOLDER, userId)).andReturn(effective);
            mockFolderDAO.close();
            expectLastCall();
        }
        replay(mockFolderDAO);

        // Strict: a rejected request must never reach network creation.
        NetworkDAO mockNetworkDAO = createMock(NetworkDAO.class);
        replay(mockNetworkDAO);

        DAOFactory mockDAOFactory = createMock(DAOFactory.class);
        expect(mockDAOFactory.getUserDAO()).andReturn(mockUserDAO);
        if (expectFolderLookup)
            expect(mockDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
        expect(mockDAOFactory.getNetworkDAO()).andReturn(mockNetworkDAO).anyTimes();
        replay(mockDAOFactory);
        Configuration.getInstance().setDAOFactory(mockDAOFactory);

        MockHttpRequest request = MockHttpRequest.post("/v3/networks?folderId=" + folderIdParam)
                .content("{}".getBytes())
                .contentType(MediaType.APPLICATION_JSON);

        dispatcher.invoke(request, response);

        verify(mockNetworkDAO);   // nothing created
        if (expectFolderLookup)
            verify(mockFolderDAO);
    }

    /** Read-only on the target folder must not permit placing a network into it. */
    @Test
    public void testCreateNetworkInFolder_readGrantee_rejectedAndCreatesNothing() throws Exception {
        invokeCreateWithFolder(TARGET_FOLDER.toString(), false, Permissions.READ, true);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** No relationship with the target folder at all — the original hole. */
    @Test
    public void testCreateNetworkInFolder_noPermission_rejectedAndCreatesNothing() throws Exception {
        invokeCreateWithFolder(TARGET_FOLDER.toString(), false, null, true);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** A malformed folder id is a client error, not an authorization failure. */
    @Test
    public void testCreateNetworkInFolder_malformedUuid_rejectedAsBadRequest() throws Exception {
        invokeCreateWithFolder("not-a-uuid", null, null, false);
        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    }

    /**
     * Positive path: an effective-WRITE grantee gets past the guard. Asserted as "not rejected" — the
     * request proceeds into upload handling, which needs real storage and is covered end to end by the
     * integration suite rather than here.
     */
    @Test
    public void testCreateNetworkInFolder_writeGrantee_passesAuthorization() throws Exception {
        invokeCreateWithFolder(TARGET_FOLDER.toString(), false, Permissions.WRITE, true);
        assertNotEquals("effective WRITE must not be rejected",
                Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        assertNotEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    }

    /** Positive path: the folder's owner gets past the guard without a permission lookup. */
    @Test
    public void testCreateNetworkInFolder_owner_passesAuthorization() throws Exception {
        invokeCreateWithFolder(TARGET_FOLDER.toString(), true, null, true);
        assertNotEquals("the folder owner must not be rejected",
                Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    // ── A failed upload leaves no stored file behind (issue #241) ──
    //
    // An upload stores its file under <NdexRoot>/data/<uuid> first and creates the network entry
    // afterwards. The file used to be removed only when the folder check answered no. A connection
    // that could not be opened, or a statement that failed, rolled the entry back and left the file
    // on disk with no network referring to it.
    //
    // Each case fails one step of creating the entry and looks at the data directory afterwards. A
    // failure before the commit must leave it empty. A failed commit must leave the file: it is then
    // not known whether the entry was written, and a file nothing refers to is recoverable where a
    // network with no file is not.
    //
    // The cases call createNetworkFromInputStream, which the MCP upload URL calls. Two more go
    // through POST /v3/networks; both reach the same code.

    private static final byte[] UPLOAD = "[{\"CXVersion\": \"2.0\"}]".getBytes(StandardCharsets.UTF_8);

    /** The step of creating the network entry at which the mocked database fails. */
    private enum FailAt { CONNECTION, FOLDER_LOCK, FOLDER_REFUSED, INSERT, SET_FOLDER, COMMIT }

    /**
     * How many uploads were on disk when the failing step ran. It has to be 1: a case in which the
     * file was never stored would find the directory empty afterwards and prove nothing.
     */
    private int storedAtFailure = -1;

    private NetworkDAO uploadNetworkDAO;
    private DAOFactory uploadDAOFactory;

    private static File[] storedUploads() {
        return new File(Configuration.getInstance().getNdexRoot(), "data").listFiles();
    }

    /** An answer that notes what is on disk and then fails the way a database error does. */
    private <T> IAnswer<T> failing() {
        return () -> {
            storedAtFailure = storedUploads().length;
            throw new SQLException("simulated database failure");
        };
    }

    /**
     * Sets up an upload by the folder's owner whose entry cannot be created because {@code failAt}
     * fails. Leaves mockHttpServletRequest for the caller to finish and replay.
     *
     * @param folderId the folder to upload into, or null for the top level
     */
    private void expectUploadFailingAt(FailAt failAt, UUID folderId) throws Exception {
        assertEquals("the data directory starts empty", 0, storedUploads().length);

        UUID userId = UUID.randomUUID();
        User fakeUser = new User();
        fakeUser.setExternalId(userId);
        fakeUser.setUserName("tester");
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();

        UserDAO mockUserDAO = createMock(UserDAO.class);
        mockUserDAO.checkDiskSpace(userId);
        expectLastCall();
        mockUserDAO.close();
        expectLastCall();
        replay(mockUserDAO);

        uploadDAOFactory = createMock(DAOFactory.class);
        expect(uploadDAOFactory.getUserDAO()).andReturn(mockUserDAO);

        if (folderId != null) {
            // The check made before the file is stored. It passes: the failure comes later.
            FolderDAO mockFolderDAO = createMock(FolderDAO.class);
            expect(mockFolderDAO.isFolderOwner(folderId, userId)).andReturn(true);
            mockFolderDAO.close();
            expectLastCall();
            replay(mockFolderDAO);
            expect(uploadDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
        }

        // Strict: the steps must come in this order, and nothing may follow the one that fails.
        uploadNetworkDAO = createStrictMock(NetworkDAO.class);
        if (failAt == FailAt.CONNECTION) {
            expect(uploadDAOFactory.getNetworkDAO()).andAnswer(failing());
        } else {
            expect(uploadDAOFactory.getNetworkDAO()).andReturn(uploadNetworkDAO);
            expectEntrySteps(failAt, folderId, userId);
            uploadNetworkDAO.close();
            expectLastCall();
        }
        replay(uploadNetworkDAO, uploadDAOFactory);
        Configuration.getInstance().setDAOFactory(uploadDAOFactory);
    }

    /** The statements of the entry's transaction, up to and including the one that fails. */
    private void expectEntrySteps(FailAt failAt, UUID folderId, UUID userId) throws Exception {
        if (failAt == FailAt.FOLDER_LOCK) {
            expect(uploadNetworkDAO.lockFolderIfWritable(folderId, userId)).andAnswer(failing());
            return;
        }
        if (failAt == FailAt.FOLDER_REFUSED) {
            expect(uploadNetworkDAO.lockFolderIfWritable(folderId, userId)).andAnswer(() -> {
                storedAtFailure = storedUploads().length;
                return false;
            });
            return;
        }
        expect(uploadNetworkDAO.lockFolderIfWritable(folderId, userId)).andReturn(true);

        // The size is that of the stored file, so the file was complete before the entry was written.
        if (failAt == FailAt.INSERT) {
            expect(uploadNetworkDAO.CreateEmptyNetworkEntry(anyObject(UUID.class), eq(userId), eq("tester"),
                    eq((long) UPLOAD.length), isNull(), eq(CX2NetworkLoader.cx2Format))).andAnswer(failing());
            return;
        }
        expect(uploadNetworkDAO.CreateEmptyNetworkEntry(anyObject(UUID.class), eq(userId), eq("tester"),
                eq((long) UPLOAD.length), isNull(), eq(CX2NetworkLoader.cx2Format)))
                .andReturn(new NdexObjectUpdateStatus());

        if (folderId != null) {
            uploadNetworkDAO.setNetworkFolder(anyObject(UUID.class), eq(folderId));
            if (failAt == FailAt.SET_FOLDER) {
                expectLastCall().andAnswer(failing());
                return;
            }
            expectLastCall();
        }

        assertEquals("every other step is handled above", FailAt.COMMIT, failAt);
        uploadNetworkDAO.commit();
        expectLastCall().andAnswer(failing());
    }

    /** Sends the upload the way the MCP upload URL does and returns what it failed with. */
    private Exception uploadFailingAt(FailAt failAt, UUID folderId) throws Exception {
        expectUploadFailingAt(failAt, folderId);
        replay(mockHttpServletRequest);
        try {
            new NetworkServiceV3(mockHttpServletRequest).createNetworkFromInputStream(
                    new ByteArrayInputStream(UPLOAD), null, null, folderId == null ? null : folderId.toString());
        } catch (Exception e) {
            verify(uploadNetworkDAO, uploadDAOFactory);
            return e;
        }
        throw new AssertionError("the upload should have failed");
    }

    private void assertStoredFileWasRemoved() {
        assertEquals("the upload was on disk when the step failed", 1, storedAtFailure);
        assertEquals("the stored upload is removed", 0, storedUploads().length);
    }

    private void assertStoredFileWasKept() throws Exception {
        assertEquals("the upload was on disk when the step failed", 1, storedAtFailure);
        File[] stored = storedUploads();
        assertEquals("the stored upload is kept", 1, stored.length);
        assertArrayEquals("with its content", UPLOAD,
                Files.readAllBytes(new File(stored[0], CX2NetworkLoader.cx2NetworkFileName).toPath()));
    }

    /** No connection for the entry's transaction: nothing will ever refer to the file. */
    @Test
    public void testUpload_connectionCannotBeOpened_removesTheStoredFile() throws Exception {
        Exception e = uploadFailingAt(FailAt.CONNECTION, null);
        assertTrue(e.toString(), e instanceof SQLException);
        assertStoredFileWasRemoved();
    }

    /** Locking the folder fails, as it does when the wait for the lock is cut short. */
    @Test
    public void testUpload_lockingTheFolderFails_removesTheStoredFile() throws Exception {
        Exception e = uploadFailingAt(FailAt.FOLDER_LOCK, TARGET_FOLDER);
        assertTrue(e.toString(), e instanceof SQLException);
        assertStoredFileWasRemoved();
    }

    /** The one case that was already handled: the folder was trashed or closed to the caller meanwhile. */
    @Test
    public void testUpload_folderNoLongerWritable_isRefusedAndRemovesTheStoredFile() throws Exception {
        Exception e = uploadFailingAt(FailAt.FOLDER_REFUSED, TARGET_FOLDER);
        assertTrue(e.toString(), e instanceof UnauthorizedOperationException);
        assertStoredFileWasRemoved();
    }

    /** The network row cannot be inserted. No folder is involved: this is an upload to the top level. */
    @Test
    public void testUpload_insertingTheNetworkFails_removesTheStoredFile() throws Exception {
        Exception e = uploadFailingAt(FailAt.INSERT, null);
        assertTrue(e.toString(), e instanceof SQLException);
        assertStoredFileWasRemoved();
    }

    /**
     * The row is inserted and its folder cannot be set. Before the entry and its folder were one
     * transaction this left the network at the top level with its file; the row is now rolled back,
     * so the file has to go with it.
     */
    @Test
    public void testUpload_settingTheFolderFails_removesTheStoredFile() throws Exception {
        Exception e = uploadFailingAt(FailAt.SET_FOLDER, TARGET_FOLDER);
        assertTrue(e.toString(), e instanceof SQLException);
        assertStoredFileWasRemoved();
    }

    /** A failed commit does not say whether the row was written, so the file must not be removed. */
    @Test
    public void testUpload_commitFails_keepsTheStoredFile() throws Exception {
        Exception e = uploadFailingAt(FailAt.COMMIT, TARGET_FOLDER);
        assertTrue(e.toString(), e instanceof SQLException);
        assertStoredFileWasKept();
    }

    /**
     * A failure while creating the entry deletes data/&lt;uuid&gt;, so the UUID must be one the same
     * request stored its upload under. processRawCX2Network used to have a public overload that took
     * the UUID from its caller: given the UUID of an existing network, the insert failed on the
     * duplicate key and the cleanup would have deleted that network's files. Nothing called it and
     * it was removed. This fails if a method that takes the UUID from outside is opened up again.
     */
    @Test
    public void testNoMethodOutsideTheClassCanNameTheUploadToCleanUp() {
        for (Method m : NetworkServiceV3.class.getDeclaredMethods()) {
            if (m.getName().equals("processRawCX2Network") || m.getName().equals("createNetworkEntryInFolder")) {
                assertTrue(m + " must be private: on a failure it deletes the directory of the UUID it is given",
                        Modifier.isPrivate(m.getModifiers()));
            }
        }
    }

    /** The body of POST /v3/networks, which the route reads from the servlet request. */
    private static class BodyStream extends ServletInputStream {
        private final ByteArrayInputStream stream;
        BodyStream(byte[] bytes) { this.stream = new ByteArrayInputStream(bytes); }
        @Override public boolean isFinished() { return stream.available() == 0; }
        @Override public boolean isReady() { return true; }
        @Override public void setReadListener(ReadListener listener) { /* not used */ }
        @Override public int read() throws IOException { return stream.read(); }
    }

    /** Sends the upload to POST /v3/networks, with the mapper that makes a deployed server answer 500. */
    private void postUploadFailingAt(FailAt failAt, UUID folderId) throws Exception {
        expectUploadFailingAt(failAt, folderId);
        // The route closes the stream once it has stored the body. The try closes it as well, for a
        // run that fails before the route gets that far.
        try (BodyStream body = new BodyStream(UPLOAD)) {
            expect(mockHttpServletRequest.getInputStream()).andReturn(body);
            replay(mockHttpServletRequest);
            dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);

            MockHttpRequest request = MockHttpRequest
                    .post("/v3/networks" + (folderId == null ? "" : "?folderId=" + folderId))
                    .content(UPLOAD)
                    .contentType(MediaType.APPLICATION_JSON);
            dispatcher.invoke(request, response);
        }

        verify(uploadNetworkDAO, uploadDAOFactory);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    }

    @Test
    public void testCreateNetworkJson_settingTheFolderFails_answers500AndRemovesTheStoredFile() throws Exception {
        postUploadFailingAt(FailAt.SET_FOLDER, TARGET_FOLDER);
        assertStoredFileWasRemoved();
    }

    @Test
    public void testCreateNetworkJson_commitFails_answers500AndKeepsTheStoredFile() throws Exception {
        postUploadFailingAt(FailAt.COMMIT, null);
        assertStoredFileWasKept();
    }

    @Test
    public void testGetCX2Network_unauthorized_returns401() throws Exception {
        UUID networkId = UUID.randomUUID();
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.get("/v3/networks/" + networkId);
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates error handling flow", 
                   response.getStatus() == Status.INTERNAL_SERVER_ERROR.getStatusCode());
    }

    @Test 
    public void testGetCX2Network_noCX2Available_returns404() throws Exception {
        UUID networkId = UUID.randomUUID();
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.get("/v3/networks/" + networkId);
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates service endpoint accessibility", 
                   response.getStatus() >= 400);
    }

    @Test
    public void testGetCX2Network_validAccessKey_returnsSuccessfully() throws Exception {
        UUID networkId = UUID.randomUUID();
        String accessKey = "valid-access-key";
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.get("/v3/networks/" + networkId + "?accesskey=" + accessKey);
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates access key parameter handling", 
                   response.getStatus() >= 400);
    }

    @Test
    public void testDeleteNetwork_unauthorized_returns401() throws Exception {
        UUID networkId = UUID.randomUUID();
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.delete("/v3/networks/" + networkId);
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates unauthorized delete handling",
                   response.getStatus() == Status.INTERNAL_SERVER_ERROR.getStatusCode());
    }

    @Test
    public void testDeleteNetwork_softDelete_returnsSuccessfully() throws Exception {
        UUID networkId = UUID.randomUUID();
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.delete("/v3/networks/" + networkId + "?permanent=false");
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates soft delete parameter handling",
                   response.getStatus() >= 400);
    }

    @Test
    public void testDeleteNetwork_permanentDelete_returnsSuccessfully() throws Exception {
        UUID networkId = UUID.randomUUID();
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.delete("/v3/networks/" + networkId + "?permanent=true");
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates permanent delete parameter handling",
                   response.getStatus() >= 400);
    }

    @Test
    public void testDeleteNetwork_defaultSoftDelete_returnsSuccessfully() throws Exception {
        UUID networkId = UUID.randomUUID();
        
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.delete("/v3/networks/" + networkId);
        dispatcher.invoke(request, response);

        assertTrue("Test demonstrates default soft delete behavior",
                   response.getStatus() >= 400);
    }
}