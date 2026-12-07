package org.ndexbio.rest.services.v3.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.MediaType;
import org.jboss.resteasy.mock.*;
import static org.junit.Assert.*;
import org.junit.BeforeClass;
import org.junit.Before;
import org.junit.Test;
import org.jboss.resteasy.spi.Dispatcher;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.common.models.dao.ShortcutDAO;
import org.ndexbio.model.exceptions.DuplicateObjectException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.FolderRequest;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.NdexShortcut;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.ShortcutRequest;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.TestConfigHelper;
import org.ndexbio.rest.exceptions.mappers.UnauthorizedOperationExceptionMapper;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.easymock.EasyMock.*;

public class TestShortcutServiceV3 {

    private Dispatcher dispatcher;
    private HttpServletRequest mockHttpServletRequest;
    private MockHttpResponse response;

    @BeforeClass
    public static void initConfiguration() throws Exception {
        TestConfigHelper.initIfNeeded();
    }

    @Before
    public void setUp() {
        mockHttpServletRequest = createMock(HttpServletRequest.class);
        dispatcher = MockDispatcherFactory.createDispatcher();
        dispatcher.getRegistry().addSingletonResource(new TestShortcutServiceV3NoIndex(mockHttpServletRequest));
        dispatcher.getProviderFactory().registerProvider(UnauthorizedOperationExceptionMapper.class);
        response = new MockHttpResponse();
    }

    /**
     * Issue #163 removed GET /v3/files/shortcuts. POST "/" still exists on this resource, so the bare
     * path must answer 405. The anonymous case matters most here: @Path("/{shortcutid}") GET is
     * @PermitAll, so an empty-segment fallthrough would be reachable without credentials.
     */
    @Test
    public void testBareShortcutListGetNoLongerRouted() throws Exception {
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        for (String path : new String[] { "/v3/files/shortcuts/", "/v3/files/shortcuts" }) {
            MockHttpResponse resp = new MockHttpResponse();
            dispatcher.invoke(MockHttpRequest.get(path), resp);

            assertEquals("anonymous GET " + path + " must be 405, not 200 (endpoint gone) and not 500 "
                    + "(empty-segment fallthrough into the @PermitAll getShortcut)",
                    Status.METHOD_NOT_ALLOWED.getStatusCode(), resp.getStatus());
            assertFalse("anonymous GET " + path + " must not return a shortcut body",
                    new String(resp.getOutput()).contains("externalId"));
        }
    }

    @Test
    public void testCreateShortcutSuccess() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID shortcutId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID parentId = UUID.randomUUID();

        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
        replay(mockHttpServletRequest);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("My Shortcut");
        requestBody.setTarget(targetId);
        requestBody.setParent(parentId);
        requestBody.setTargetType(FileType.FOLDER);

        // Mock ShortcutDAO
        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        NdexObjectUpdateStatus status = new NdexObjectUpdateStatus();
        status.setUuid(shortcutId);
        expect(shortcutDAO.lockFolderIfWritable(parentId, userId)).andReturn(true);
        expect(shortcutDAO.createShortcut(anyObject(UUID.class), eq(userId), eq(parentId), eq("My Shortcut"), eq(targetId), eq(FileType.FOLDER))).andReturn(status);
        shortcutDAO.commit();
        expectLastCall();
        expect(shortcutDAO.getShortcutVisibility(anyObject(UUID.class))).andReturn(VisibilityType.PRIVATE);

        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        // Mock FolderDAO with isReadable = true for the target, and the caller owning the parent
        FolderDAO folderDAO = createMock(FolderDAO.class);
        expect(folderDAO.isReadable(targetId, userId)).andReturn(true);
        expect(folderDAO.isFolderOwner(parentId, userId)).andReturn(true);
        folderDAO.close();
        expectLastCall().times(2);
        replay(folderDAO);

        // Mock DAOFactory: one folder DAO for the target check, one for the parent check
        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        expect(daoFactory.getFolderDAO()).andReturn(folderDAO).times(2);
        replay(daoFactory);

        // Inject mocked DAOFactory
        Configuration.getInstance().setDAOFactory(daoFactory);

        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);
        dispatcher.invoke(request, response);

        assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
    }
    
    @Test
    public void testCreateShortcutWithNullRequest() throws Exception {
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).anyTimes();
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("No shortcut request provided"));
    }
    
    @Test
    public void testCreateShortcutWithEmptyName() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("");
        requestBody.setTarget(UUID.randomUUID());
        requestBody.setParent(UUID.randomUUID());

        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("Shortcut name cannot be empty"));
    }
    
    @Test
    public void testCreateShortcutWithNullTarget() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("Test Shortcut");
        requestBody.setTarget(null);
        requestBody.setParent(UUID.randomUUID());
        requestBody.setTargetType(FileType.FOLDER);

        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("Shortcut 'target' cannot be null"));
    }
    
    @Test
    public void testCreateShortcutWithNullTargetType() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("Test Shortcut");
        requestBody.setTarget(UUID.randomUUID());
        requestBody.setParent(UUID.randomUUID());
        requestBody.setTargetType(null);

        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("Shortcut 'target_type' cannot be null"));
    }
    
    @Test
    public void testCreateShortcutWithInaccessibleFolder() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("Test Shortcut");
        requestBody.setTarget(targetId);
        requestBody.setParent(UUID.randomUUID());
        requestBody.setTargetType(FileType.FOLDER);

        FolderDAO folderDAO = createMock(FolderDAO.class);
        expect(folderDAO.isReadable(targetId, userId)).andReturn(false);
        folderDAO.close();
        expectLastCall();
        replay(folderDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getFolderDAO()).andReturn(folderDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("Target folder does not exist or is not accessible"));
    }

    @Test
    public void testGetShortcutSuccess() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).times(1);
        replay(mockHttpServletRequest);

        NdexShortcut mockShortcut = new NdexShortcut();
        mockShortcut.setName("Test Shortcut");
        mockShortcut.setExternalId(shortcutId);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isReadable(shortcutId, userId)).andReturn(true);
        expect(shortcutDAO.getShortcut(shortcutId, userId)).andReturn(mockShortcut);
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        MockHttpRequest request = MockHttpRequest.get("/v3/files/shortcuts/" + shortcutId);
        dispatcher.invoke(request, response);

        assertEquals(Status.OK.getStatusCode(), response.getStatus());

        ObjectMapper mapper = new ObjectMapper();
        NdexShortcut result = mapper.readValue(response.getOutput(), NdexShortcut.class);
        assertEquals("Test Shortcut", result.getName());
        assertEquals(shortcutId, result.getExternalId());
    }

    @Test
    public void testGetShortcutUnauthorized() throws Exception {
        UUID shortcutId = UUID.randomUUID();

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(null).times(2);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isReadable(shortcutId, null)).andReturn(false);
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        MockHttpRequest request = MockHttpRequest.get("/v3/files/shortcuts/" + shortcutId);
        dispatcher.invoke(request, response);

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }
    
    @Test
    public void testDeleteShortcutSuccess() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).times(1);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(true);
        shortcutDAO.deleteShortcut(shortcutId, false);
        expectLastCall();
        expect(shortcutDAO.getShortcutVisibility(anyObject(UUID.class))).andReturn(VisibilityType.PRIVATE);
        shortcutDAO.commit();
        expectLastCall();
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        MockHttpRequest request = MockHttpRequest.delete("/v3/files/shortcuts/" + shortcutId);
        dispatcher.invoke(request, response);
        assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus()); // DELETE returns 204
    }
    
    @Test
    public void testDeleteShortcutUnauthorized() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(false);
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        MockHttpRequest request = MockHttpRequest.delete("/v3/files/shortcuts/" + shortcutId);
        dispatcher.invoke(request, response);

        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("not the owner"));
    }

    @Test
    public void testUpdateShortcutSuccess() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).times(2);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(true);
        shortcutDAO.updateShortcut(shortcutId, "New Name", null);
        expectLastCall();
        shortcutDAO.commit();
        expectLastCall();
        expect(shortcutDAO.getShortcutVisibility(anyObject(UUID.class))).andReturn(VisibilityType.PRIVATE);
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);
        
        FolderRequest requestBody = new FolderRequest();
        requestBody.setName("New Name");
        
        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.put("/v3/files/shortcuts/" + shortcutId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);

        dispatcher.invoke(request, response);
        assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
    }
    
    @Test
    public void testUpdateShortcutUnauthorized() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).times(2);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(false);
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        MockHttpRequest request = MockHttpRequest.put("/v3/files/shortcuts/" + shortcutId + "?name=NewName")
                .contentType(MediaType.APPLICATION_JSON);

        dispatcher.invoke(request, response);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("not the owner"));
    }



    @Test
    public void testDeleteShortcutWithPermanentFlag() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(true);
        shortcutDAO.deleteShortcut(shortcutId, true);
        expectLastCall();
        expect(shortcutDAO.getShortcutVisibility(anyObject(UUID.class))).andReturn(VisibilityType.PRIVATE);
        shortcutDAO.commit();
        expectLastCall();
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        MockHttpRequest request = MockHttpRequest.delete("/v3/files/shortcuts/" + shortcutId + "?permanent=true");
        dispatcher.invoke(request, response);
        assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
    }

    @Test
    public void testUpdateShortcutWithNullRequest() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        MockHttpRequest request = MockHttpRequest.put("/v3/files/shortcuts/" + shortcutId)
                .contentType(MediaType.APPLICATION_JSON);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    }

    @Test
    public void testUpdateShortcutWithInvalidParent() throws Exception {
        UUID shortcutId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID parentId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);

        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user);
        replay(mockHttpServletRequest);

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(true);
        expect(shortcutDAO.getShortcut(shortcutId, userId)).andReturn(new NdexShortcut());
        expect(shortcutDAO.lockFolderIfWritable(parentId, userId)).andReturn(true);
        shortcutDAO.updateShortcut(shortcutId, "Test Shortcut", parentId);
        expectLastCall().andThrow(new NdexException("Invalid parent folder"));
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        FolderDAO folderDAO = createMock(FolderDAO.class);
        expect(folderDAO.isFolderOwner(parentId, userId)).andReturn(true);
        folderDAO.close();
        expectLastCall();
        replay(folderDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        expect(daoFactory.getFolderDAO()).andReturn(folderDAO);
        replay(daoFactory);

        Configuration.getInstance().setDAOFactory(daoFactory);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("Test Shortcut");
        requestBody.setParent(parentId);

        ObjectMapper mapper = new ObjectMapper();
        byte[] json = mapper.writeValueAsBytes(requestBody);

        MockHttpRequest request = MockHttpRequest.put("/v3/files/shortcuts/" + shortcutId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json);

        dispatcher.invoke(request, response);
        assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertTrue(new String(response.getOutput()).contains("Invalid parent folder"));
    }
    // ── Write access to the parent folder (issue #235) ──────────────────────────────────────────
    //
    // Before this check a shortcut could be created in, or moved into, any folder whose UUID the
    // caller knew. Each refusal also asserts that nothing was written: the shortcut DAO is a strict
    // mock, so a create or an update on a refused request fails the test.

    private static final UUID PARENT = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID TARGET = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final UUID ELSEWHERE = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");

    private static NdexShortcut shortcutIn(UUID parent) {
        NdexShortcut shortcut = new NdexShortcut();
        shortcut.setParent(parent);
        return shortcut;
    }

    private UUID signIn() {
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setExternalId(userId);
        expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
        replay(mockHttpServletRequest);
        return userId;
    }

    /**
     * Drives POST /v3/files/shortcuts for a caller who can read the target and is not the parent's owner.
     *
     * @param effective the caller's effective permission on the parent folder
     * @param expectCreate whether the request should get as far as creating the shortcut
     */
    private void invokeCreateInFolder(Permissions effective, boolean expectCreate) throws Exception {
        UUID userId = signIn();

        // A request the first check lets in opens the writing transaction, which locks the folder
        // and asks again before the insert. That second answer is expectCreate: false stands for a
        // folder moved to the trash, or closed to the caller, between the two.
        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        if (effective == Permissions.WRITE) {
            expect(shortcutDAO.lockFolderIfWritable(PARENT, userId)).andReturn(expectCreate);
            if (expectCreate) {
                NdexObjectUpdateStatus status = new NdexObjectUpdateStatus();
                status.setUuid(UUID.randomUUID());
                expect(shortcutDAO.createShortcut(anyObject(UUID.class), eq(userId), eq(PARENT), eq("In a shared folder"),
                        eq(TARGET), eq(FileType.FOLDER))).andReturn(status);
                shortcutDAO.commit();
                expectLastCall();
            }
            shortcutDAO.close();
            expectLastCall();
        }
        replay(shortcutDAO);   // strict: a refused request must create nothing

        FolderDAO folderDAO = createMock(FolderDAO.class);
        expect(folderDAO.isReadable(TARGET, userId)).andReturn(true);
        expect(folderDAO.isFolderOwner(PARENT, userId)).andReturn(false);
        expect(folderDAO.getEffectivePermission(PARENT, userId)).andReturn(effective);
        folderDAO.close();
        expectLastCall().times(2);
        replay(folderDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getFolderDAO()).andReturn(folderDAO).times(2);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO).anyTimes();
        replay(daoFactory);
        Configuration.getInstance().setDAOFactory(daoFactory);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("In a shared folder");
        requestBody.setTarget(TARGET);
        requestBody.setParent(PARENT);
        requestBody.setTargetType(FileType.FOLDER);

        dispatcher.invoke(MockHttpRequest.post("/v3/files/shortcuts/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsBytes(requestBody)), response);

        verify(shortcutDAO, folderDAO);
    }

    /** The original hole: no relationship with the parent folder at all. */
    @Test
    public void testCreateShortcut_noPermissionOnParent_rejectedAndCreatesNothing() throws Exception {
        invokeCreateInFolder(null, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /**
     * The reported case: the first check passes on its own connection, the folder is moved to the
     * trash, and the insert goes ahead because the folder's row is still there. The check made in the
     * inserting transaction has to refuse it.
     */
    @Test
    public void testCreateShortcut_parentTrashedBeforeTheInsert_rejectedAndCreatesNothing() throws Exception {
        invokeCreateInFolder(Permissions.WRITE, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** Being able to read a folder must not be enough to put a shortcut into it. */
    @Test
    public void testCreateShortcut_readGranteeOnParent_rejectedAndCreatesNothing() throws Exception {
        invokeCreateInFolder(Permissions.READ, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** Effective WRITE is sufficient, which includes WRITE inherited from a folder above the parent. */
    @Test
    public void testCreateShortcut_writeGranteeOnParent_permitted() throws Exception {
        invokeCreateInFolder(Permissions.WRITE, true);
        assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
    }

    /**
     * Drives PUT /v3/files/shortcuts/{id} with a new parent, for a caller who owns the shortcut and is
     * not the new parent's owner.
     */
    private void invokeMoveIntoFolder(Permissions effective, boolean expectMove) throws Exception {
        UUID userId = signIn();
        UUID shortcutId = UUID.randomUUID();

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(true);
        expect(shortcutDAO.getShortcut(shortcutId, userId)).andReturn(shortcutIn(ELSEWHERE));
        // Past the first check, the destination is locked and asked about again before the write.
        // That second answer is expectMove: false stands for a destination trashed in between.
        if (effective == Permissions.WRITE)
            expect(shortcutDAO.lockFolderIfWritable(PARENT, userId)).andReturn(expectMove);
        if (expectMove) {
            shortcutDAO.updateShortcut(shortcutId, null, PARENT);
            expectLastCall();
            shortcutDAO.commit();
            expectLastCall();
            expect(shortcutDAO.getShortcutVisibility(shortcutId)).andReturn(VisibilityType.PRIVATE);
        }
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);   // strict: a refused request must move nothing

        FolderDAO folderDAO = createMock(FolderDAO.class);
        expect(folderDAO.isFolderOwner(PARENT, userId)).andReturn(false);
        expect(folderDAO.getEffectivePermission(PARENT, userId)).andReturn(effective);
        folderDAO.close();
        expectLastCall();
        replay(folderDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        expect(daoFactory.getFolderDAO()).andReturn(folderDAO);
        replay(daoFactory);
        Configuration.getInstance().setDAOFactory(daoFactory);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setParent(PARENT);

        dispatcher.invoke(MockHttpRequest.put("/v3/files/shortcuts/" + shortcutId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsBytes(requestBody)), response);

        verify(shortcutDAO, folderDAO);
    }

    /** Owning the shortcut authorizes taking it out of where it is, not putting it anywhere. */
    @Test
    public void testMoveShortcut_noPermissionOnNewParent_rejectedAndMovesNothing() throws Exception {
        invokeMoveIntoFolder(null, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    /** The first check passes and the new parent is trashed before the move is written. */
    @Test
    public void testMoveShortcut_newParentTrashedBeforeTheWrite_rejectedAndMovesNothing() throws Exception {
        invokeMoveIntoFolder(Permissions.WRITE, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    @Test
    public void testMoveShortcut_readGranteeOnNewParent_rejectedAndMovesNothing() throws Exception {
        invokeMoveIntoFolder(Permissions.READ, false);
        assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    @Test
    public void testMoveShortcut_writeGranteeOnNewParent_permitted() throws Exception {
        invokeMoveIntoFolder(Permissions.WRITE, true);
        assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
    }

    // ── Renaming where it already is ────────────────────────────────────────────────────────────
    //
    // The check is on a destination. A shortcut stays in a shared folder after its owner loses WRITE
    // there, and the owner can still rename it. A client can send that rename two ways: leaving the
    // parent out, or sending back the parent it read. Both must work; the second one was refused
    // when the check ran on every request that named a parent.

    /**
     * Drives PUT /v3/files/shortcuts/{id} renaming a shortcut that sits in {@link #PARENT}, for an
     * owner who can no longer write to that folder.
     *
     * <p>Nothing here can answer a question about the folder: the factory hands out no folder DAO, and
     * it is a strict mock, so a rename that checks the folder fails instead of passing by luck.</p>
     *
     * @param sendParent whether the request names the parent the shortcut is already in
     */
    private void invokeRenameInPlace(boolean sendParent) throws Exception {
        UUID userId = signIn();
        UUID shortcutId = UUID.randomUUID();

        ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
        expect(shortcutDAO.isShortcutOwner(shortcutId, userId)).andReturn(true);
        if (sendParent)
            expect(shortcutDAO.getShortcut(shortcutId, userId)).andReturn(shortcutIn(PARENT));
        // The parent is never written, even when the request names it: writing back the value that
        // was just read would undo a move another request committed in between.
        shortcutDAO.updateShortcut(shortcutId, "Renamed", null);
        expectLastCall();
        shortcutDAO.commit();
        expectLastCall();
        expect(shortcutDAO.getShortcutVisibility(shortcutId)).andReturn(VisibilityType.PRIVATE);
        shortcutDAO.close();
        expectLastCall();
        replay(shortcutDAO);

        DAOFactory daoFactory = createMock(DAOFactory.class);
        expect(daoFactory.getShortcutDAO()).andReturn(shortcutDAO);
        replay(daoFactory);
        Configuration.getInstance().setDAOFactory(daoFactory);

        ShortcutRequest requestBody = new ShortcutRequest();
        requestBody.setName("Renamed");
        if (sendParent)
            requestBody.setParent(PARENT);

        dispatcher.invoke(MockHttpRequest.put("/v3/files/shortcuts/" + shortcutId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsBytes(requestBody)), response);

        assertEquals(new String(response.getOutput()), Status.NO_CONTENT.getStatusCode(), response.getStatus());
        verify(shortcutDAO, daoFactory);
    }

    @Test
    public void testRenameShortcut_parentOmitted_needsNoAccessToItsFolder() throws Exception {
        invokeRenameInPlace(false);
    }

    /**
     * The regression: the same rename, with the unchanged parent sent back, was answered 401. It must
     * also reach the DAO as a rename only, with no parent to write.
     */
    @Test
    public void testRenameShortcut_unchangedParentSent_needsNoAccessToItsFolder() throws Exception {
        invokeRenameInPlace(true);
    }

    private static class TestShortcutServiceV3NoIndex extends ShortcutServiceV3 {
        public TestShortcutServiceV3NoIndex(HttpServletRequest request) {
            super(request);
        }

        @Override
        protected void createFileIndex(UUID fileId, UUID userId, String username, VisibilityType visibility,
                                       FileType fileType, boolean createOnly, boolean ignoreCxFiles) {
            // no-op for testing
        }
        @Override
        protected void deleteFileIndex(UUID folderUUID) throws SQLException, NdexException, IOException {

        }
    }

}
