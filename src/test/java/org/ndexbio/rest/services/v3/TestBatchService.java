package org.ndexbio.rest.services.v3;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response.Status;

import org.jboss.resteasy.mock.MockDispatcherFactory;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.jboss.resteasy.spi.Dispatcher;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.MoveNetworksRequest;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.TestConfigHelper;
import org.ndexbio.rest.exceptions.mappers.BadRequestExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.DefaultExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.NdexExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.UnauthorizedOperationExceptionMapper;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.easymock.EasyMock.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Authorization on {@code POST /v3/batch/networks/move} (issue #165).
 *
 * <p>Owning a network authorizes taking it <em>out</em> of where it is; it says nothing about writing it
 * <em>into</em> the destination. Before this guard the target folder was not checked at all, so a network
 * could be moved into any folder by UUID. Ownership or effective WRITE on the target is now required —
 * "effective" so a user whose write comes from an ancestor folder is allowed through.</p>
 *
 * <p>Each rejection also asserts nothing was moved: the network DAO is a strict mock with no
 * expectations, so any attempt to reparent fails the test.</p>
 */
public class TestBatchService {

    private static final UUID TARGET_FOLDER = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID NETWORK = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    private Dispatcher dispatcher;
    private HttpServletRequest mockHttpServletRequest;
    private MockHttpResponse response;

    /** What the endpoint asked to be re-indexed, captured instead of sent to Solr. */
    private static final List<Reindex> reindexed = new ArrayList<>();

    @BeforeClass
    public static void initConfiguration() throws Exception {
        TestConfigHelper.initIfNeeded();
    }

    @Before
    public void setup() {
        mockHttpServletRequest = createMock(HttpServletRequest.class);
        dispatcher = MockDispatcherFactory.createDispatcher();
        dispatcher.getRegistry().addSingletonResource(new BatchServiceNoIndex(mockHttpServletRequest));
        dispatcher.getProviderFactory().registerProvider(UnauthorizedOperationExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(NdexExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(BadRequestExceptionMapper.class);
        response = new MockHttpResponse();
        reindexed.clear();
    }

    /**
     * Drives the move endpoint with a mocked authorization outcome for the target folder.
     *
     * @param isOwner        what isFolderOwner reports for the target
     * @param effective      what getEffectivePermission reports (consulted only when not owner)
     * @param expectTheMove  true when the request should get far enough to reparent the network
     */
    private void invokeMove(Boolean isOwner, Permissions effective, boolean expectTheMove) throws Exception {
        UUID userId = UUID.randomUUID();
        User fakeUser = new User();
        fakeUser.setExternalId(userId);
        fakeUser.setUserName("tester");
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
        replay(mockHttpServletRequest);

        FolderDAO mockFolderDAO = createMock(FolderDAO.class);
        expect(mockFolderDAO.isFolderOwner(TARGET_FOLDER, userId)).andReturn(isOwner);
        if (!Boolean.TRUE.equals(isOwner))
            expect(mockFolderDAO.getEffectivePermission(TARGET_FOLDER, userId)).andReturn(effective);
        mockFolderDAO.close();
        expectLastCall();
        replay(mockFolderDAO);

        // A request the first check lets in opens the writing transaction, which locks the folder
        // and asks again before it writes. That second answer is expectTheMove: false stands for a
        // folder moved to the trash, or closed to the caller, between the two.
        NetworkDAO mockNetworkDAO = createMock(NetworkDAO.class);
        if (Boolean.TRUE.equals(isOwner) || effective == Permissions.WRITE) {
            expect(mockNetworkDAO.lockFolderIfWritable(TARGET_FOLDER, userId)).andReturn(expectTheMove);
            if (expectTheMove) {
                expect(mockNetworkDAO.isAdmin(NETWORK, userId)).andReturn(true);
                mockNetworkDAO.setNetworkFolder(NETWORK, TARGET_FOLDER);
                expectLastCall();
                expect(mockNetworkDAO.getNetworkVisibility(NETWORK)).andReturn(VisibilityType.PRIVATE);
                mockNetworkDAO.commit();
                expectLastCall();
            }
            mockNetworkDAO.close();
            expectLastCall();
        }
        replay(mockNetworkDAO);   // strict: no reparent may happen on a rejected request

        DAOFactory mockDAOFactory = createMock(DAOFactory.class);
        expect(mockDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
        expect(mockDAOFactory.getNetworkDAO()).andReturn(mockNetworkDAO).anyTimes();
        replay(mockDAOFactory);
        Configuration.getInstance().setDAOFactory(mockDAOFactory);

        MoveNetworksRequest request = new MoveNetworksRequest();
        request.setTargetFolder(TARGET_FOLDER);
        request.setNetworks(Arrays.asList(NETWORK));

        MockHttpRequest httpRequest = MockHttpRequest.post("/v3/batch/networks/move")
                .content(new ObjectMapper().writeValueAsBytes(request))
                .contentType(MediaType.APPLICATION_JSON);

        dispatcher.invoke(httpRequest, response);

        verify(mockNetworkDAO, mockFolderDAO);
    }

    /**
     * The first check passes and the folder is trashed before the parents are written. Its row is
     * still there, so only the check made in the writing transaction can refuse this.
     */
    @Test
    public void testMove_targetTrashedBeforeTheWrite_rejectedAndMovesNothing() throws Exception {
        invokeMove(false, Permissions.WRITE, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** Read-only on the destination must not permit moving networks into it. */
    @Test
    public void testMove_readGranteeOnTarget_rejectedAndMovesNothing() throws Exception {
        invokeMove(false, Permissions.READ, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** No relationship with the destination at all — the original hole. */
    @Test
    public void testMove_noPermissionOnTarget_rejectedAndMovesNothing() throws Exception {
        invokeMove(false, null, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** Effective WRITE on the destination is sufficient, including when inherited. */
    @Test
    public void testMove_writeGranteeOnTarget_permittedAndMovesTheNetwork() throws Exception {
        invokeMove(false, Permissions.WRITE, true);
        assertNotEquals("effective WRITE on the target must be permitted",
                Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** The destination's owner is permitted without a permission lookup. */
    @Test
    public void testMove_ownerOfTarget_permittedAndMovesTheNetwork() throws Exception {
        invokeMove(true, null, true);
        assertNotEquals("the target folder's owner must be permitted",
                Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /**
     * A move re-indexes the network once, and must not ask for a create-only index.
     *
     * <p>Search filters networks by the parent recorded on their index document, so the move has to be
     * written to the index or the network stays findable under the folder it left. {@code createOnly}
     * false is what also rebuilds the per-network node core; asking for create-only would leave that
     * core holding the documents it held before the move.</p>
     */
    @Test
    public void testMove_reindexesTheMovedNetworkExactlyOnceAndNotCreateOnly() throws Exception {
        invokeMove(true, null, true);

        assertEquals("a successful move must enqueue exactly one re-index", 1, reindexed.size());
        Reindex r = reindexed.get(0);
        assertEquals(NETWORK, r.fileId());
        assertEquals(FileType.NETWORK, r.fileType());
        assertEquals("the move must carry the network's current visibility",
                VisibilityType.PRIVATE, r.visibility());
        assertFalse("a move must not request a create-only index", r.createOnly());
    }

    /** A rejected move must leave the index untouched. */
    @Test
    public void testMove_rejectedRequestReindexesNothing() throws Exception {
        invokeMove(false, Permissions.READ, false);
        assertEquals("a rejected move must not touch the index", 0, reindexed.size());
    }

    // ---------- POST /v3/batch/files/move (issue #234) ----------

    private static final UUID FOLDER = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
    private static final UUID SHORTCUT = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");

    /** Signs a user in for the request and returns their id; null signs nobody in. */
    private UUID signIn(boolean someone) {
        User fakeUser = null;
        if (someone) {
            fakeUser = new User();
            fakeUser.setExternalId(UUID.randomUUID());
            fakeUser.setUserName("tester");
        }
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
        replay(mockHttpServletRequest);
        return fakeUser == null ? null : fakeUser.getExternalId();
    }

    /**
     * The folder DAOs the request may open, in order. The factory is strict and hands out nothing
     * else: a request that opened a network or shortcut DAO, or one folder DAO too many, fails the
     * test. Files of every type must be written through the one folder DAO, or the request is not
     * one transaction.
     */
    private DAOFactory folderDaosOnly(FolderDAO... daos) throws Exception {
        DAOFactory factory = createStrictMock(DAOFactory.class);
        for (FolderDAO dao : daos)
            expect(factory.getFolderDAO()).andReturn(dao);
        replay(factory);
        Configuration.getInstance().setDAOFactory(factory);
        return factory;
    }

    /** The first check of the destination, on its own connection, answered by the folder's owner. */
    private FolderDAO guardLetsTheOwnerIn(UUID userId) throws Exception {
        FolderDAO guard = createMock(FolderDAO.class);
        expect(guard.isFolderOwner(TARGET_FOLDER, userId)).andReturn(true);
        guard.close();
        expectLastCall();
        replay(guard);
        return guard;
    }

    private void postMoveFiles(String json) throws Exception {
        dispatcher.invoke(MockHttpRequest.post("/v3/batch/files/move")
                .content(json.getBytes())
                .contentType(MediaType.APPLICATION_JSON), response);
    }

    private static String filesJson(String targetFolderField, Object... idsAndTypes) {
        StringBuilder files = new StringBuilder();
        for (int i = 0; i < idsAndTypes.length; i += 2) {
            if (i > 0) files.append(',');
            files.append('"').append(idsAndTypes[i]).append("\":\"").append(idsAndTypes[i + 1]).append('"');
        }
        return "{" + targetFolderField + "\"files\":{" + files + "}}";
    }

    /**
     * The case of the issue: a folder and a shortcut go back to the top level. The parent written is
     * null, and with no destination folder there is nothing to authorize, lock or check for a cycle.
     * The body names the shortcut first; the strict DAO shows the files are written in UUID order.
     */
    @Test
    public void testMoveFiles_toTheTopLevel_writesANullParentForAFolderAndAShortcut() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(null, userId)).andReturn(true);
        expect(dao.moveItem(FOLDER, FileType.FOLDER, userId, null)).andReturn(VisibilityType.PRIVATE);
        expect(dao.moveItem(SHORTCUT, FileType.SHORTCUT, userId, null)).andReturn(VisibilityType.PUBLIC);
        dao.commit();
        expectLastCall();
        dao.close();
        expectLastCall();
        replay(dao);
        DAOFactory factory = folderDaosOnly(dao);

        postMoveFiles(filesJson("\"targetFolder\":null,", SHORTCUT, "SHORTCUT", FOLDER, "FOLDER"));

        assertEquals(response.getContentAsString(), Status.NO_CONTENT.getStatusCode(), response.getStatus());
        verify(dao, factory);
        assertEquals(Arrays.asList(
                new Reindex(FOLDER, VisibilityType.PRIVATE, FileType.FOLDER, false),
                new Reindex(SHORTCUT, VisibilityType.PUBLIC, FileType.SHORTCUT, false)), reindexed);
    }

    /** Leaving targetFolder out is the same request as sending null, as in the networks move. */
    @Test
    public void testMoveFiles_targetFolderLeftOut_isTheTopLevelToo() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(null, userId)).andReturn(true);
        expect(dao.moveItem(FOLDER, FileType.FOLDER, userId, null)).andReturn(VisibilityType.PRIVATE);
        dao.commit();
        expectLastCall();
        dao.close();
        expectLastCall();
        replay(dao);
        folderDaosOnly(dao);

        postMoveFiles(filesJson("", FOLDER, "FOLDER"));

        assertEquals(response.getContentAsString(), Status.NO_CONTENT.getStatusCode(), response.getStatus());
        verify(dao);
    }

    /**
     * Three types into one folder, in one transaction: one lock of the destination before the first
     * write, one commit after the last. Only the folder is checked for a cycle, after its ownership.
     */
    @Test
    public void testMoveFiles_intoAFolder_movesEveryTypeInOneTransaction() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(TARGET_FOLDER, userId)).andReturn(true);
        expect(dao.moveItem(NETWORK, FileType.NETWORK, userId, TARGET_FOLDER)).andReturn(VisibilityType.PUBLIC);
        expect(dao.isFolderOwner(FOLDER, userId)).andReturn(true);
        expect(dao.isDescendantOf(FOLDER, TARGET_FOLDER)).andReturn(false);
        expect(dao.moveItem(FOLDER, FileType.FOLDER, userId, TARGET_FOLDER)).andReturn(VisibilityType.PRIVATE);
        expect(dao.moveItem(SHORTCUT, FileType.SHORTCUT, userId, TARGET_FOLDER)).andReturn(VisibilityType.PRIVATE);
        dao.commit();
        expectLastCall();
        dao.close();
        expectLastCall();
        replay(dao);
        FolderDAO guard = guardLetsTheOwnerIn(userId);
        DAOFactory factory = folderDaosOnly(guard, dao);

        postMoveFiles(filesJson("\"targetFolder\":\"" + TARGET_FOLDER + "\",",
                FOLDER, "FOLDER", NETWORK, "NETWORK", SHORTCUT, "SHORTCUT"));

        assertEquals(response.getContentAsString(), Status.NO_CONTENT.getStatusCode(), response.getStatus());
        verify(dao, guard, factory);
        assertEquals("every moved file is re-indexed once", 3, reindexed.size());
        assertEquals(new Reindex(NETWORK, VisibilityType.PUBLIC, FileType.NETWORK, false), reindexed.get(0));
    }

    /**
     * All or nothing. The folder is moved, then the shortcut turns out not to be the caller's. The
     * request ends without a commit, which takes the folder's move back, and nothing is re-indexed.
     */
    @Test
    public void testMoveFiles_oneFileNotOwned_refusedAndNothingIsCommitted() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(null, userId)).andReturn(true);
        expect(dao.moveItem(FOLDER, FileType.FOLDER, userId, null)).andReturn(VisibilityType.PRIVATE);
        expect(dao.moveItem(SHORTCUT, FileType.SHORTCUT, userId, null)).andReturn(null);
        dao.close();   // and no commit before it
        expectLastCall();
        replay(dao);
        folderDaosOnly(dao);

        postMoveFiles(filesJson("\"targetFolder\":null,", FOLDER, "FOLDER", SHORTCUT, "SHORTCUT"));

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        assertTrue("the answer names the file that was refused: " + response.getContentAsString(),
                response.getContentAsString().contains(SHORTCUT.toString()));
        verify(dao);
        assertEquals("a refused request must not touch the index", 0, reindexed.size());
    }

    /** A folder cannot go into itself or into a folder inside it. Nothing is written. */
    @Test
    public void testMoveFiles_folderIntoItsOwnSubtree_refusedWith400() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(TARGET_FOLDER, userId)).andReturn(true);
        expect(dao.isFolderOwner(FOLDER, userId)).andReturn(true);
        expect(dao.isDescendantOf(FOLDER, TARGET_FOLDER)).andReturn(true);
        dao.close();
        expectLastCall();
        replay(dao);
        folderDaosOnly(guardLetsTheOwnerIn(userId), dao);

        postMoveFiles(filesJson("\"targetFolder\":\"" + TARGET_FOLDER + "\",", FOLDER, "FOLDER"));

        assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        verify(dao);
        assertEquals(0, reindexed.size());
    }

    /**
     * Ownership is asked before the tree is looked at, so the answer for a folder that is not the
     * caller's does not depend on where the destination sits relative to it.
     */
    @Test
    public void testMoveFiles_folderNotOwned_refusedBeforeTheCycleCheck() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(TARGET_FOLDER, userId)).andReturn(true);
        expect(dao.isFolderOwner(FOLDER, userId)).andReturn(false);
        dao.close();
        expectLastCall();
        replay(dao);
        folderDaosOnly(guardLetsTheOwnerIn(userId), dao);

        postMoveFiles(filesJson("\"targetFolder\":\"" + TARGET_FOLDER + "\",", FOLDER, "FOLDER"));

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        verify(dao);
    }

    /** READ on the destination is not enough. The writing transaction is never opened. */
    @Test
    public void testMoveFiles_noWriteOnTheTarget_refusedBeforeAnythingIsOpenedForWriting() throws Exception {
        UUID userId = signIn(true);
        FolderDAO guard = createMock(FolderDAO.class);
        expect(guard.isFolderOwner(TARGET_FOLDER, userId)).andReturn(false);
        expect(guard.getEffectivePermission(TARGET_FOLDER, userId)).andReturn(Permissions.READ);
        guard.close();
        expectLastCall();
        replay(guard);
        DAOFactory factory = folderDaosOnly(guard);

        postMoveFiles(filesJson("\"targetFolder\":\"" + TARGET_FOLDER + "\",", FOLDER, "FOLDER"));

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        verify(guard, factory);
        assertEquals(0, reindexed.size());
    }

    /**
     * The first check passes and the folder is trashed before the parents are written. Its row is
     * still there, so only the check made in the writing transaction can refuse this.
     */
    @Test
    public void testMoveFiles_targetTrashedBeforeTheWrite_refusedAndMovesNothing() throws Exception {
        UUID userId = signIn(true);
        FolderDAO dao = createStrictMock(FolderDAO.class);
        expect(dao.lockFolderIfWritable(TARGET_FOLDER, userId)).andReturn(false);
        dao.close();
        expectLastCall();
        replay(dao);
        folderDaosOnly(guardLetsTheOwnerIn(userId), dao);

        postMoveFiles(filesJson("\"targetFolder\":\"" + TARGET_FOLDER + "\",", SHORTCUT, "SHORTCUT"));

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        verify(dao);
        assertEquals(0, reindexed.size());
    }

    /** A body that names no file, or a file without a type, is the caller's mistake: 400, no DAO opened. */
    @Test
    public void testMoveFiles_noFilesOrNoType_refusedWith400() throws Exception {
        signIn(true);
        for (String body : new String[] {
                "{}",
                "{\"targetFolder\":null}",
                "{\"targetFolder\":null,\"files\":{}}",
                "{\"files\":{\"" + FOLDER + "\":null}}" }) {
            DAOFactory factory = folderDaosOnly();   // none may be opened
            response = new MockHttpResponse();

            postMoveFiles(body);

            assertEquals(body + ": " + response.getContentAsString(),
                    Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            verify(factory);
        }
    }

    /**
     * An empty targetFolder is not the top level (review of #234). Read into a UUID, an empty string
     * arrives as null, and null is a destination here, so a client that sent one by mistake would
     * move everything it listed to the top level. It is refused with 400 and no DAO is opened.
     *
     * <p>DefaultExceptionMapper is registered as the deployed app registers it. Without the check,
     * the route goes on to open a DAO for the move; the factory here hands none out, and that
     * mapper turns the failure into a 500 that says so.</p>
     */
    @Test
    public void testMoveFiles_emptyTargetFolder_refusedWith400AndNotReadAsTheTopLevel() throws Exception {
        signIn(true);
        dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);
        // The last is a tab and a line feed, written as JSON escapes.
        for (String empty : new String[] { "", "   ", "\\t\\n" }) {
            DAOFactory factory = folderDaosOnly();   // none may be opened
            response = new MockHttpResponse();

            postMoveFiles(filesJson("\"targetFolder\":\"" + empty + "\",", FOLDER, "FOLDER"));

            assertEquals("targetFolder \"" + empty + "\": " + response.getContentAsString(),
                    Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            assertTrue("the answer must name the field: " + response.getContentAsString(),
                    response.getContentAsString().contains("targetFolder"));
            verify(factory);
            assertEquals("a refused request must not touch the index", 0, reindexed.size());
        }
    }

    /** Nobody signed in is a 401, not the 500 that an NdexException would be mapped to. */
    @Test
    public void testMoveFiles_notSignedIn_refusedWith401() throws Exception {
        signIn(false);
        DAOFactory factory = folderDaosOnly();

        postMoveFiles(filesJson("\"targetFolder\":null,", FOLDER, "FOLDER"));

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        verify(factory);
    }

    /**
     * What the OpenAPI document says about the route. Adding any @ApiResponse drops the response the
     * generator would have written, so the three answers are checked to be there.
     */
    @Test
    public void testMoveFiles_isDocumentedWithItsBodyAndAnswers() {
        io.swagger.v3.oas.models.OpenAPI document =
                new io.swagger.v3.jaxrs2.Reader(new io.swagger.v3.oas.models.OpenAPI()).read(BatchService.class);
        io.swagger.v3.oas.models.Operation move = document.getPaths().get("/v3/batch/files/move").getPost();

        assertTrue(move.getResponses().containsKey("204"));
        assertTrue(move.getResponses().containsKey("400"));
        assertTrue(move.getResponses().containsKey("401"));
        assertEquals("#/components/schemas/MoveFilesRequest",
                move.getRequestBody().getContent().get(MediaType.APPLICATION_JSON).getSchema().get$ref());
        io.swagger.v3.oas.models.media.Schema<?> body = document.getComponents().getSchemas().get("MoveFilesRequest");
        assertTrue("targetFolder must be documented", body.getProperties().containsKey("targetFolder"));
        assertTrue("files must be documented", body.getProperties().containsKey("files"));
        // The body's targetFolder is read through a setter that takes a string, so that an empty
        // one can be refused. The document must still say it is a UUID, and must not list what the
        // class keeps to remember that the string was empty.
        io.swagger.v3.oas.models.media.Schema<?> targetFolder = body.getProperties().get("targetFolder");
        assertEquals("string", targetFolder.getType());
        assertEquals("uuid", targetFolder.getFormat());
        assertEquals("only the two fields of the body are documented: " + body.getProperties().keySet(),
                2, body.getProperties().size());
        assertTrue("the 400 must say an empty targetFolder is refused: " + move.getResponses().get("400").getDescription(),
                move.getResponses().get("400").getDescription().contains("empty string"));
        assertTrue("the description must say this is how to reach the top level: " + move.getDescription(),
                move.getDescription().contains("top level"));
    }

    /**
     * Reindexing is a side effect of a successful move; captured rather than performed, so tests need no
     * Solr and can still assert what was enqueued. The terminal seven-argument overload is the one
     * overridden, since the shorter overloads delegate to it.
     */
    private static class BatchServiceNoIndex extends BatchService {
        BatchServiceNoIndex(HttpServletRequest request) {
            super(request);
        }

        @Override
        protected void createFileIndex(UUID fileId, UUID userId, String username, VisibilityType visibility,
                                       FileType fileType, boolean createOnly, boolean ignoreCxFiles) {
            reindexed.add(new Reindex(fileId, visibility, fileType, createOnly));
        }
    }

    /** One captured re-index request. */
    private record Reindex(UUID fileId, VisibilityType visibility, FileType fileType, boolean createOnly) {}
}
