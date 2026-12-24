package org.ndexbio.rest.services.v3.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.jaxrs2.Reader;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response.Status;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.HashMap;
import org.easymock.EasyMock;
import org.easymock.Capture;
import org.easymock.CaptureType;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.object.network.VisibilityType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.TestConfigHelper;
import static org.easymock.EasyMock.createMock;
import static org.easymock.EasyMock.expect;
import static org.easymock.EasyMock.expectLastCall;
import static org.easymock.EasyMock.replay;
import static org.easymock.EasyMock.verify;
import org.jboss.resteasy.mock.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.Before;
import org.jboss.resteasy.spi.Dispatcher;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.DeletedFileIds;
import org.ndexbio.common.models.dao.FileDAO;
import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.RestoredFile;
import org.ndexbio.common.models.dao.TransferredNetwork;
import org.ndexbio.common.models.dao.TrashDAO;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.model.errorcodes.NDExError;
import org.ndexbio.model.object.FileCount;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.TrashRestoreRequest;
import org.ndexbio.model.object.User;
import org.ndexbio.rest.exceptions.mappers.BadRequestExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.DefaultExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.ObjectNotFoundExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.SQLExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.UnauthorizedOperationExceptionMapper;
import jakarta.ws.rs.core.MediaType;
import org.ndexbio.model.object.CopyRequest;
import org.ndexbio.model.object.SharingMemberRequest;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.SharingSimpleRequest;
import org.ndexbio.model.object.Task;
import org.ndexbio.model.object.TaskType;
import org.ndexbio.model.object.TransferOwnershipRequest;
import org.ndexbio.task.NdexSystemTask;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.ShortcutDAO;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.NdexShortcut;

/**
 *
 * @author churas
 */
public class TestFileServiceV3 {
	
    /** What the service asked to have indexed, as "id|ownerId|ownerName|visibility|type". */
    private static final List<String> indexed = new ArrayList<>();
    /** The ids of the tasks handed to the queue by queueStoredTasks, in order. */
    private static final List<UUID> queuedTaskIds = new ArrayList<>();

    private Dispatcher dispatcher;
	private HttpServletRequest mockHttpServletRequest;
	private MockHttpResponse response;
	
    @BeforeClass
    public static void initConfiguration() throws Exception {
        TestConfigHelper.initIfNeeded();
    }

	@Before
	public void before(){
		mockHttpServletRequest = createMock(HttpServletRequest.class);
		dispatcher = MockDispatcherFactory.createDispatcher();
		//register the class of the endpoint you want to test
        dispatcher.getRegistry().addSingletonResource(new TestFileServiceV3NoIndex(mockHttpServletRequest));
			
		//if test causes an exception to be thrown be sure to 
		//register the mapper for that exception
		dispatcher.getProviderFactory().registerProvider(UnauthorizedOperationExceptionMapper.class);
        dispatcher.getProviderFactory().registerProvider(BadRequestExceptionMapper.class);
		
		// create mock response
		response = new MockHttpResponse();

	}
    //@Rule
    //public TemporaryFolder _folder = new TemporaryFolder();
	
	@Test
    public void testFileCountThrowsException() throws Exception {

        try {
            //File tempDir = _folder.newFolder();
            expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
            replay(mockHttpServletRequest);

			//Create a mock request
            MockHttpRequest request = MockHttpRequest.get("/v3/files/count");
            
			// invoke the endpoint
			dispatcher.invoke(request, response);
			
			// check the status of response
            assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
			
			// in this case we expected an exception so we are 
			// mapping it back to NDExError object which is what
			// the exceptionmapper generates
            ObjectMapper mapper = new ObjectMapper();
            NDExError er = mapper.readValue(response.getOutput(),
                    NDExError.class);
			
			//Here we are verifying the correct message was set in the exception
            assertEquals("You must be signed in to see your file counts.", er.getMessage());
			
        } finally {
            //_folder.delete();
        }
    }
	
	@Test
    public void testFileCountSuccess() throws Exception {

        try {
			UUID userID = UUID.randomUUID();
			User fakeUser = new User();
			fakeUser.setExternalId(userID);
            //File tempDir = _folder.newFolder();
            expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
            replay(mockHttpServletRequest);
			
			/** 
			 * 
			 *
			 * sets up a mock FileDAO and DAOFactory
			 * 
			 */
			FileCount fileCount = new FileCount();
			fileCount.setFolder(1);
			fileCount.setNetwork(2);
			fileCount.setShortcut(3);
			FileDAO mockFileDAO = createMock(FileDAO.class);
			expect(mockFileDAO.getOwnedFileCounts(userID)).andReturn(fileCount);
			mockFileDAO.close();
			EasyMock.expectLastCall();
			replay(mockFileDAO);
			DAOFactory mockDAOFactory = createMock(DAOFactory.class);
			expect(mockDAOFactory.getFileDAO()).andReturn(mockFileDAO);
			replay(mockDAOFactory);
			Configuration.getInstance().setDAOFactory(mockDAOFactory);
			
			//Create a mock request
            MockHttpRequest request = MockHttpRequest.get("/v3/files/count");
            
			// invoke the endpoint
			dispatcher.invoke(request, response);
			
			// check the status of response
            assertEquals(Status.OK.getStatusCode(), response.getStatus());
			
			// in this case we expected an exception so we are 
			// mapping it back to NDExError object which is what
			// the exceptionmapper generates
            ObjectMapper mapper = new ObjectMapper();
            FileCount respFileCount = mapper.readValue(response.getOutput(),
                    FileCount.class);
			assertEquals(respFileCount.getFolder(), 1);
			assertEquals(respFileCount.getNetwork(), 2);
			assertEquals(respFileCount.getShortcut(), 3);
			
        } finally {
            //_folder.delete();
        }
    }
	
	@Test
	public void testListTrashUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    MockHttpRequest request = MockHttpRequest.get("/v3/files/trash");
	    dispatcher.invoke(request, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    ObjectMapper mapper = new ObjectMapper();
	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to view your trash.", er.getMessage());
	}

	
	@Test
	public void testListTrashSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    // Prepare mock data
	    List<FileItemSummary> trashedItems = new ArrayList<>();
	    trashedItems.add(new FileItemSummary(UUID.randomUUID(), FileType.FOLDER, "Test Folder"));
	    trashedItems.add(new FileItemSummary(UUID.randomUUID(), FileType.NETWORK, "Test Network"));

	    // Mock DAO and DAOFactory
	    TrashDAO mockTrashDAO = createMock(TrashDAO.class);
	    expect(mockTrashDAO.listTrashedItemsOfUser(userID)).andReturn(trashedItems);
	    mockTrashDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockTrashDAO);

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getTrashDAO()).andReturn(mockTrashDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);
	    
	    // HTTP request
	    MockHttpRequest request = MockHttpRequest.get("/v3/files/trash");
	    dispatcher.invoke(request, response);

	    // Assert response
	    assertEquals(Status.OK.getStatusCode(), response.getStatus());

	    ObjectMapper mapper = new ObjectMapper();
	    FileItemSummary[] result = mapper.readValue(response.getOutput(), FileItemSummary[].class);

	    assertEquals(2, result.length);
	    assertEquals(FileType.FOLDER, result[0].getType());
	    assertEquals("Test Folder", result[0].getName());
	}
	
	@Test
	public void testRestoreItemsFromTrashUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    // Empty restore request payload
	    TrashRestoreRequest requestPayload = new TrashRestoreRequest();
	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(requestPayload);

	    MockHttpRequest request = MockHttpRequest
	        .post("/v3/files/trash/restore")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(request, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to restore items from trash.", er.getMessage());
	}
	
	@Test
	public void testRestoreItemsFromTrashSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);
		UUID fileID = UUID.randomUUID();

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
	    replay(mockHttpServletRequest);

	    // Prepare restore request
	    TrashRestoreRequest requestPayload = new TrashRestoreRequest();
	    List<UUID> networks = new ArrayList<>();
	    networks.add(fileID);
	    requestPayload.setNetworks(networks);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(requestPayload);

	    // Use anyObject matcher to avoid object identity issues
	    TrashDAO mockTrashDAO = createMock(TrashDAO.class);

	    // The DAO reports everything it brought back — here the network that was named plus a shortcut
	    // that had gone to the trash with a folder and belongs to someone else.
	    UUID memberID = UUID.randomUUID();
	    UUID memberOwner = UUID.randomUUID();
	    expect(mockTrashDAO.restoreTrashedItems(EasyMock.eq(userID), EasyMock.anyObject(TrashRestoreRequest.class)))
	        .andReturn(List.of(
	            new RestoredFile(fileID, FileType.NETWORK, userID, "alice", VisibilityType.PRIVATE),
	            new RestoredFile(memberID, FileType.SHORTCUT, memberOwner, "bob", VisibilityType.PUBLIC)));
	    mockTrashDAO.commit();
	    EasyMock.expectLastCall().once();

	    mockTrashDAO.close();
	    EasyMock.expectLastCall().once();

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getTrashDAO()).andReturn(mockTrashDAO);

		replay(mockDAOFactory, mockTrashDAO);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest request = MockHttpRequest.post("/v3/files/trash/restore")
	            .content(json)
	            .contentType(MediaType.APPLICATION_JSON);

	    indexed.clear();
	    dispatcher.invoke(request, response);
		//System.out.println("Response body: " + new String(response.getOutput()));
	    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
	    verify(mockTrashDAO);

	    // Every restored file is re-indexed, each as its own owner — not only the id the request named,
	    // and not as the caller.
	    assertEquals(List.of(
	            fileID + "|" + userID + "|alice|PRIVATE|NETWORK",
	            memberID + "|" + memberOwner + "|bob|PUBLIC|SHORTCUT"), indexed);
	}

	/**
	 * An id that is not in the caller's trash — someone else's, a live item, a member of a trashed
	 * folder — is a 404, and nothing is committed or indexed.
	 */
	@Test
	public void testRestoreItemsFromTrashRejectsIdsNotInCallersTrash() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
	    replay(mockHttpServletRequest);

	    TrashRestoreRequest requestPayload = new TrashRestoreRequest();
	    requestPayload.setNetworks(List.of(UUID.randomUUID()));
	    byte[] json = new ObjectMapper().writeValueAsBytes(requestPayload);

	    // Strict mock: commit() is not expected, so calling it would fail the test.
	    TrashDAO mockTrashDAO = createMock(TrashDAO.class);
	    expect(mockTrashDAO.restoreTrashedItems(EasyMock.eq(userID), EasyMock.anyObject(TrashRestoreRequest.class)))
	        .andThrow(new ObjectNotFoundException("Not found in your trash"));
	    mockTrashDAO.close();
	    EasyMock.expectLastCall().once();

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getTrashDAO()).andReturn(mockTrashDAO);
	    replay(mockDAOFactory, mockTrashDAO);
	    Configuration.getInstance().setDAOFactory(mockDAOFactory);
	    dispatcher.getProviderFactory().registerProvider(ObjectNotFoundExceptionMapper.class);
	    dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);

	    indexed.clear();
	    dispatcher.invoke(MockHttpRequest.post("/v3/files/trash/restore")
	            .content(json).contentType(MediaType.APPLICATION_JSON), response);

	    assertEquals(Status.NOT_FOUND.getStatusCode(), response.getStatus());
	    verify(mockTrashDAO);
	    assertTrue("nothing may be indexed for a rejected restore", indexed.isEmpty());
	}

	@Test
	public void testPermanentlyDeleteTrashedItemUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    MockHttpRequest request = MockHttpRequest.delete("/v3/files/trash/" + UUID.randomUUID());
	    dispatcher.invoke(request, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    ObjectMapper mapper = new ObjectMapper();
	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to restore items from trash.", er.getMessage());
	}

	@Test
	public void testPermanentlyDeleteTrashedItemNotFound() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    UUID itemId = UUID.randomUUID();
	    
	    // Mock DAO to return null for item type (indicating item not found)
	    TrashDAO mockTrashDAO = createMock(TrashDAO.class);
	    // The lookup is scoped to the caller: an item in someone else's trash resolves to nothing here,
	    // exactly like one that does not exist.
	    expect(mockTrashDAO.getTrashRootType(itemId, userID)).andReturn(null);
	    mockTrashDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockTrashDAO);

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getTrashDAO()).andReturn(mockTrashDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    // Register the mappers the application runs with, the catch-all included. Without it the
	    // dispatcher answers 404 for any jakarta NotFoundException by itself, which is how this path
	    // passed here while returning 500 in a deployed server.
	    dispatcher.getProviderFactory().registerProvider(ObjectNotFoundExceptionMapper.class);
	    dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);

	    MockHttpRequest request = MockHttpRequest.delete("/v3/files/trash/" + itemId);
	    dispatcher.invoke(request, response);

	    assertEquals(Status.NOT_FOUND.getStatusCode(), response.getStatus());
	}

	@Test
	public void testPermanentlyDeleteTrashedItemSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    UUID itemId = UUID.randomUUID();
	    
	    // Mock DAO to return a valid item type and handle deletion
	    TrashDAO mockTrashDAO = createMock(TrashDAO.class);
	    expect(mockTrashDAO.getTrashRootType(itemId, userID)).andReturn(FileType.NETWORK);
	    // Returns the ids purged so the caller can clear their Solr docs. Empty here, so no index task is
	    // enqueued — a real purge of this network would report it and have its doc deleted.
	    expect(mockTrashDAO.permanentlyDeleteTrashedItem(itemId, FileType.NETWORK, userID))
	        .andReturn(PurgeResult.empty());
	    mockTrashDAO.commit();
	    EasyMock.expectLastCall().once();
	    mockTrashDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockTrashDAO);

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getTrashDAO()).andReturn(mockTrashDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest request = MockHttpRequest.delete("/v3/files/trash/" + itemId);
	    dispatcher.invoke(request, response);

	    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
	}

	@Test
	public void testClearTrashUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    MockHttpRequest request = MockHttpRequest.delete("/v3/files/trash");
	    dispatcher.invoke(request, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    ObjectMapper mapper = new ObjectMapper();
	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to clear your trash.", er.getMessage());
	}

	@Test
	public void testClearTrashSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    // Mock DAO to handle deletion
	    TrashDAO mockTrashDAO = createMock(TrashDAO.class);
	    // Returns the ids purged so the caller can clear their Solr docs; nothing was in the trash here,
	    // so no index task is enqueued.
	    expect(mockTrashDAO.permanentlyDeleteAllTrashedItemsOfUser(userID)).andReturn(PurgeResult.empty());
	    mockTrashDAO.commit();
	    EasyMock.expectLastCall().once();
	    mockTrashDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockTrashDAO);

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getTrashDAO()).andReturn(mockTrashDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest request = MockHttpRequest.delete("/v3/files/trash");
	    dispatcher.invoke(request, response);

	    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
	}

	@Test
	public void testCopyFileUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    CopyRequest request = new CopyRequest();
	    request.setFileId(UUID.randomUUID());
	    request.setType(FileType.NETWORK);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/copy")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
	}

	// ── Copying a shortcut into a folder needs write access to that folder (issue #235) ─────────
	//
	// The copy used to be written into whatever folder the request named. Copying a network is held
	// to the same rule, but its handler opens database connections directly, so that route is
	// covered by the Docker integration suite instead.

	/**
	 * Drives POST /v3/files/copy for a shortcut, into a folder the caller does not own.
	 *
	 * @param effective the caller's effective permission on the target folder
	 * @param expectCopy whether the request should get as far as creating the copy
	 */
	private void invokeCopyShortcutIntoFolder(Permissions effective, boolean expectCopy) throws Exception {
	    UUID userId = UUID.randomUUID();
	    UUID sourceId = UUID.randomUUID();
	    UUID targetFolder = UUID.randomUUID();
	    UUID pointsAt = UUID.randomUUID();
	    User user = new User();
	    user.setExternalId(userId);
	    user.setUserName("tester");
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
	    replay(mockHttpServletRequest);

	    FolderDAO folderDAO = createMock(FolderDAO.class);
	    expect(folderDAO.isFolderOwner(targetFolder, userId)).andReturn(false);
	    expect(folderDAO.getEffectivePermission(targetFolder, userId)).andReturn(effective);
	    folderDAO.close();
	    expectLastCall();
	    replay(folderDAO);

	    // A request the first check lets in opens the writing transaction, which locks the folder and
	    // asks again before the insert. That second answer is expectCopy: false stands for a folder
	    // moved to the trash, or closed to the caller, between the two.
	    ShortcutDAO shortcutDAO = createMock(ShortcutDAO.class);
	    if (effective == Permissions.WRITE) {
	        NdexShortcut source = new NdexShortcut();
	        source.setName("Original");
	        source.setTarget(pointsAt);
	        source.setTargetType(FileType.NETWORK);
	        expect(shortcutDAO.getShortcut(sourceId, userId)).andReturn(source);
	        expect(shortcutDAO.lockFolderIfWritable(targetFolder, userId)).andReturn(expectCopy);
	        if (expectCopy) {
	            NdexObjectUpdateStatus status = new NdexObjectUpdateStatus();
	            status.setUuid(UUID.randomUUID());
	            expect(shortcutDAO.createShortcut(EasyMock.anyObject(UUID.class), EasyMock.eq(userId),
	                    EasyMock.eq(targetFolder), EasyMock.eq("Copy of Original"), EasyMock.eq(pointsAt),
	                    EasyMock.eq(FileType.NETWORK))).andReturn(status);
	            shortcutDAO.commit();
	            expectLastCall();
	        }
	        shortcutDAO.close();
	        expectLastCall();
	    }
	    replay(shortcutDAO);   // strict: a refused request must create nothing

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(folderDAO);
	    expect(mockDAOFactory.getShortcutDAO()).andReturn(shortcutDAO).anyTimes();
	    replay(mockDAOFactory);
	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    CopyRequest request = new CopyRequest();
	    request.setFileId(sourceId);
	    request.setType(FileType.SHORTCUT);
	    request.setTargetId(targetFolder);

	    dispatcher.invoke(MockHttpRequest.post("/v3/files/copy")
	        .content(new ObjectMapper().writeValueAsBytes(request))
	        .contentType(MediaType.APPLICATION_JSON), response);

	    verify(folderDAO, shortcutDAO);
	}

	/** The first check passes and the folder is trashed before the insert; its row is still there. */
	@Test
	public void testCopyShortcut_targetFolderTrashedBeforeTheInsert_rejectedAndCopiesNothing() throws Exception {
	    invokeCopyShortcutIntoFolder(Permissions.WRITE, false);
	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
	}

	@Test
	public void testCopyShortcut_noPermissionOnTargetFolder_rejectedAndCopiesNothing() throws Exception {
	    invokeCopyShortcutIntoFolder(null, false);
	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
	}

	@Test
	public void testCopyShortcut_readGranteeOnTargetFolder_rejectedAndCopiesNothing() throws Exception {
	    invokeCopyShortcutIntoFolder(Permissions.READ, false);
	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
	}

	@Test
	public void testCopyShortcut_writeGranteeOnTargetFolder_permitted() throws Exception {
	    invokeCopyShortcutIntoFolder(Permissions.WRITE, true);
	    assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
	}

	@Test
	public void testShareMembersUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    SharingMemberRequest request = new SharingMemberRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.NETWORK);
	    request.setFiles(files);

	    Map<UUID, Permissions> members = new HashMap<>();
	    members.put(UUID.randomUUID(), Permissions.READ);
	    request.setMembers(members);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/members")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to add members.", er.getMessage());
	}

	// ── share-members permission validation (issue #165) ─────────────────────
	//
	// folder_permission.permission is an unvalidated varchar, so before this check a request carrying
	// any other Permissions value was stored and then ignored by every read path — the grant reported
	// success while conferring nothing. These assert the gate both ways: the accepted levels still get
	// through, and a rejected one writes nothing at all.

	/** Builds a share-members request body granting {@code permission} on one folder. */
	private byte[] shareMembersBody(UUID folderId, UUID memberId, Permissions permission) throws Exception {
	    SharingMemberRequest request = new SharingMemberRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(folderId, FileType.FOLDER);
	    request.setFiles(files);

	    Map<UUID, Permissions> members = new HashMap<>();
	    members.put(memberId, permission);
	    request.setMembers(members);

	    return new ObjectMapper().writeValueAsBytes(request);
	}

	/**
	 * ADMIN is not a grantable level — it denotes ownership, which is a property of the object rather
	 * than something a share can confer. The request must be rejected, and critically <em>nothing may be
	 * written</em>: the DAOFactory is a strict mock with no expectations, so any attempt to reach the
	 * handler fails the test.
	 */
	@Test
	public void testShareMembersRejectsAdminPermissionAndWritesNothing() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
	    replay(mockHttpServletRequest);

	    DAOFactory strictFactory = createMock(DAOFactory.class);
	    replay(strictFactory);   // no DAO may be requested
	    Configuration.getInstance().setDAOFactory(strictFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/members")
	        .content(shareMembersBody(UUID.randomUUID(), UUID.randomUUID(), Permissions.ADMIN))
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
	    NDExError er = new ObjectMapper().readValue(response.getOutput(), NDExError.class);
	    assertTrue("message should name the offending value: " + er.getMessage(),
	            er.getMessage().contains("ADMIN"));

	    verify(strictFactory);   // proves no grant was attempted
	}

	/** The two grantable levels must pass the gate and reach the handler. */
	private void assertShareMembersAccepts(Permissions permission) throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
	    replay(mockHttpServletRequest);

	    UUID folderId = UUID.randomUUID();
	    UUID memberId = UUID.randomUUID();

	    // handler: owner check then the grant
	    FolderDAO handlerDAO = createMock(FolderDAO.class);
	    expect(handlerDAO.isFolderOwner(folderId, userID)).andReturn(true);
	    expect(handlerDAO.setFolderPermission(folderId, memberId, permission)).andReturn(null);
	    handlerDAO.commit();
	    expectLastCall();
	    handlerDAO.close();
	    expectLastCall();
	    replay(handlerDAO);

	    // reindex pass reads the folder's visibility through a second DAO
	    FolderDAO visibilityDAO = createMock(FolderDAO.class);
	    expect(visibilityDAO.getFolderVisibility(folderId)).andReturn(VisibilityType.PRIVATE);
	    visibilityDAO.close();
	    expectLastCall();
	    replay(visibilityDAO);

	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(handlerDAO);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(visibilityDAO);
	    replay(mockDAOFactory);
	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/members")
	        .content(shareMembersBody(folderId, memberId, permission))
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(permission + " must be accepted", Status.OK.getStatusCode(), response.getStatus());
	    // the grant actually reached the DAO with the requested level
	    verify(handlerDAO);
	}

	@Test
	public void testShareMembersAcceptsRead() throws Exception {
	    assertShareMembersAccepts(Permissions.READ);
	}

	@Test
	public void testShareMembersAcceptsWrite() throws Exception {
	    assertShareMembersAccepts(Permissions.WRITE);
	}

	@Test
	public void testListMembersUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.NETWORK);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(files);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/members/list")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to view file permissions.", er.getMessage());
	}

	@Test
	public void testListMembersInvalidFileType() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.SHORTCUT); // Shortcuts are not supported

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(files);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/members/list")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
	}

	@Test
	public void testShareObjectUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.NETWORK);
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/share")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to share.", er.getMessage());
	}

	@Test
	public void testShareObjectInvalidFileType() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.SHORTCUT); // Shortcuts are not supported
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/share")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());

	}

	@Test
	public void testShareObjectFolderSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    UUID folderId = UUID.randomUUID();

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(folderId, FileType.FOLDER);
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    // Mock FolderDAO
	    FolderDAO mockFolderDAO = createMock(FolderDAO.class);
	    expect(mockFolderDAO.isFolderOwner(folderId, userID)).andReturn(true);
	    expect(mockFolderDAO.enableFolderAccessKey(folderId)).andReturn("test-access-key");
	    mockFolderDAO.commit();
	    EasyMock.expectLastCall();
	    mockFolderDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockFolderDAO);

	    // Mock DAOFactory
	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/share")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.OK.getStatusCode(), response.getStatus());

	    Map<String, String> result = mapper.readValue(response.getOutput(), Map.class);
	    assertEquals("test-access-key", result.get(folderId.toString()));
	}

	@Test
	public void testShareObjectNotOwner() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    UUID folderId = UUID.randomUUID();

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(folderId, FileType.FOLDER);
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    // Mock FolderDAO
	    FolderDAO mockFolderDAO = createMock(FolderDAO.class);
	    expect(mockFolderDAO.isFolderOwner(folderId, userID)).andReturn(false);
	    mockFolderDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockFolderDAO);

	    // Mock DAOFactory
	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/share")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You are not the owner of folder " + folderId, er.getMessage());
	}

	@Test
	public void testUnshareObjectUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.NETWORK);
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/unshare")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to unshare.", er.getMessage());
	}

	@Test
	public void testUnshareObjectInvalidFileType() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(UUID.randomUUID(), FileType.SHORTCUT); // Shortcuts are not supported
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/unshare")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
	}

	@Test
	public void testUnshareObjectFolderSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    UUID folderId = UUID.randomUUID();

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(folderId, FileType.FOLDER);
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    // Mock FolderDAO
	    FolderDAO mockFolderDAO = createMock(FolderDAO.class);
	    expect(mockFolderDAO.isFolderOwner(folderId, userID)).andReturn(true);
	    mockFolderDAO.disableFolderAccessKey(folderId);
	    EasyMock.expectLastCall();
	    mockFolderDAO.commit();
	    EasyMock.expectLastCall();
	    mockFolderDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockFolderDAO);

	    // Mock DAOFactory
	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/unshare")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
	}

	@Test
	public void testUnshareObjectNotOwner() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    UUID folderId = UUID.randomUUID();

	    SharingSimpleRequest request = new SharingSimpleRequest();
	    Map<UUID, FileType> files = new HashMap<>();
	    files.put(folderId, FileType.FOLDER);
	    request.setFiles(files);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    // Mock FolderDAO
	    FolderDAO mockFolderDAO = createMock(FolderDAO.class);
	    expect(mockFolderDAO.isFolderOwner(folderId, userID)).andReturn(false);
	    mockFolderDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockFolderDAO);

	    // Mock DAOFactory
	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getFolderDAO()).andReturn(mockFolderDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/unshare")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You are not the owner of folder " + folderId, er.getMessage());
	}

	@Test
	public void testTransferNetworksOwnershipUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    TransferOwnershipRequest request = new TransferOwnershipRequest();
	    request.setNetworks(new ArrayList<>());
	    request.setNewOwner(UUID.randomUUID());

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/transfer")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in to transfer objects.", er.getMessage());
	}

	@Test
	public void testTransferNetworksOwnershipNoNetworks() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    TransferOwnershipRequest request = new TransferOwnershipRequest();
	    request.setNetworks(new ArrayList<>()); // Empty list
	    request.setNewOwner(UUID.randomUUID());

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/transfer")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
	}

	@Test
	public void testTransferNetworksOwnershipNoNewOwner() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser);
	    replay(mockHttpServletRequest);

	    TransferOwnershipRequest request = new TransferOwnershipRequest();
	    List<UUID> networks = new ArrayList<>();
	    networks.add(UUID.randomUUID());
	    request.setNetworks(networks);
	    request.setNewOwner(null); // No new owner specified

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/transfer")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);

	    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
	}

	// ── POST /v3/files/sharing/transfer is one transaction (issue #236) ─────────────────────────
	//
	// The route used to commit three times for each network: the new owner, then the network's
	// folder, then the old owner's shortcut on a second connection. A failure in between left a
	// network transferred with no shortcut, and a request for several networks stopped after some
	// of them. It now writes every network through one NetworkDAO and commits once.
	//
	// The NetworkDAO mocks below are strict: the calls must come in the order written. The factory
	// hands out that one DAO and nothing else, so asking for a second DAO fails the request.

	private static final UUID T_CALLER = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
	private static final UUID T_NEW_OWNER = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
	/** Two networks, in the order the route takes them: java.util.UUID.compareTo. */
	private static final UUID T_NET_1 = UUID.fromString("11111111-0000-0000-0000-000000000001");
	private static final UUID T_NET_2 = UUID.fromString("22222222-0000-0000-0000-000000000002");
	private static final UUID T_FOLDER = UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee");

	private static final TransferredNetwork T_DONE =
			new TransferredNetwork(VisibilityType.PUBLIC, VisibilityType.PRIVATE);

	/**
	 * A NetworkDAO whose first call is the lock on the new owner's account. The account is locked
	 * in the transaction that makes the transfer, and before anything else in it: looked up on
	 * another connection, it could be deleted while the transfer waits for a folder.
	 */
	private static NetworkDAO transferDao() throws Exception {
		NetworkDAO networkDAO = EasyMock.createStrictMock(NetworkDAO.class);
		expect(networkDAO.lockLiveUser(T_NEW_OWNER)).andReturn("bob");
		return networkDAO;
	}

	/** The early check of one network: it is the caller's, and it sits in {@code folder}. */
	private static void expectOwnedIn(NetworkDAO networkDAO, UUID network, UUID folder) throws Exception {
		expect(networkDAO.isAdmin(network, T_CALLER)).andReturn(true);
		expect(networkDAO.getNetworkFolder(network)).andReturn(folder);
	}

	/**
	 * How a transfer that goes through ends: the index tasks of every network, two for each, are
	 * stored through the same DAO, then comes the one commit, and only then is a task handed to the
	 * queue.
	 *
	 * @return the task rows that were stored
	 */
	private static Capture<Task> expectTasksStoredThenCommit(NetworkDAO networkDAO, int networks) throws Exception {
		Capture<Task> stored = EasyMock.newCapture(CaptureType.ALL);
		networkDAO.storeTask(EasyMock.capture(stored));
		expectLastCall().times(2 * networks);
		networkDAO.commit();
		expectLastCall().andAnswer(() -> {
			assertTrue("no task may reach the queue before the commit", indexed.isEmpty());
			return null;
		});
		networkDAO.close();
		expectLastCall();
		return stored;
	}

	/** Signs the caller in and installs a DAO factory that hands out {@code networkDAO} only. */
	private DAOFactory transferFactory(NetworkDAO networkDAO) throws Exception {
		User caller = new User();
		caller.setExternalId(T_CALLER);
		caller.setUserName("alice");
		expect(mockHttpServletRequest.getAttribute("User")).andReturn(caller).anyTimes();
		replay(mockHttpServletRequest);

		DAOFactory daoFactory = createMock(DAOFactory.class);
		expect(daoFactory.getNetworkDAO()).andReturn(networkDAO);
		replay(daoFactory);
		Configuration.getInstance().setDAOFactory(daoFactory);
		indexed.clear();
		queuedTaskIds.clear();
		return daoFactory;
	}

	private void postTransfer(UUID... networks) throws Exception {
		TransferOwnershipRequest request = new TransferOwnershipRequest();
		request.setNetworks(Arrays.asList(networks));
		request.setNewOwner(T_NEW_OWNER);
		dispatcher.invoke(MockHttpRequest.post("/v3/files/sharing/transfer")
				.content(new ObjectMapper().writeValueAsBytes(request))
				.contentType(MediaType.APPLICATION_JSON), response);
	}

	/** Matches the new owner as the route builds it: the id from the request, the name read under the lock. */
	private static User theNewOwner() {
		EasyMock.reportMatcher(new org.easymock.IArgumentMatcher() {
			@Override
			public boolean matches(Object argument) {
				return argument instanceof User && T_NEW_OWNER.equals(((User) argument).getExternalId())
						&& "bob".equals(((User) argument).getUserName());
			}

			@Override
			public void appendTo(StringBuffer buffer) {
				buffer.append("the new owner");
			}
		});
		return null;
	}

	@Test
	public void testTransfer_oneNetwork_isWrittenThroughOneDaoAndCommittedOnce() throws Exception {
		Capture<UUID> shortcut = EasyMock.newCapture();
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, T_FOLDER);
		expect(networkDAO.lockFolderIfWritable(T_FOLDER, T_CALLER)).andReturn(true);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.capture(shortcut), EasyMock.eq(T_FOLDER))).andReturn(T_DONE);
		Capture<Task> stored = expectTasksStoredThenCommit(networkDAO, 1);
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1);

		assertEquals(new String(response.getOutput()), Status.NO_CONTENT.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
		// The network as its new owner's, the shortcut as the old owner's.
		assertEquals(List.of(
				T_NET_1 + "|" + T_NEW_OWNER + "|bob|PUBLIC|NETWORK",
				shortcut.getValue() + "|" + T_CALLER + "|alice|PRIVATE|SHORTCUT"), indexed);
		// The tasks handed to the queue are the ones whose rows the transaction stored.
		List<UUID> storedIds = new ArrayList<>();
		for (Task task : stored.getValues()) {
			storedIds.add(task.getExternalId());
		}
		assertEquals(storedIds, queuedTaskIds);
	}

	// The old owner's shortcut is a new item. It goes into the folder the network was in only if the
	// old owner may still write there, and to the top level of their account otherwise (issue #235).
	// NetworkDAO.lockFolderIfWritable answers that under a lock on the folder's row, and
	// TestPostgresNetworkDAO covers each of its answers; the route only has to act on the answer.

	@Test
	public void testTransfer_aFolderTheOldOwnerCanNoLongerWriteTo_putsTheShortcutAtTheTopLevel() throws Exception {
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, T_FOLDER);
		expect(networkDAO.lockFolderIfWritable(T_FOLDER, T_CALLER)).andReturn(false);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull())).andReturn(T_DONE);
		expectTasksStoredThenCommit(networkDAO, 1);
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1);

		// A folder that is refused is not a reason to refuse the transfer.
		assertEquals(new String(response.getOutput()), Status.NO_CONTENT.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
	}

	@Test
	public void testTransfer_aNetworkAtTheTopLevel_locksNoFolder() throws Exception {
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, null);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull())).andReturn(T_DONE);
		expectTasksStoredThenCommit(networkDAO, 1);
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1);

		assertEquals(new String(response.getOutput()), Status.NO_CONTENT.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
	}

	/**
	 * Every folder is locked before the first write, which is the order a folder delete takes its
	 * locks in, and in PostgreSQL's order of uuid values, which is the order a forced delete locks
	 * the folders it covers in. java.util.UUID.compareTo would put the first folder here before the
	 * second, because its first half is negative as a signed number; PostgreSQL puts it after.
	 */
	@Test
	public void testTransfer_severalNetworks_locksEveryFolderFirstInPostgresOrder() throws Exception {
		UUID sortsLastInPostgres = UUID.fromString("f0000000-0000-0000-0000-000000000001");
		UUID sortsFirstInPostgres = UUID.fromString("10000000-0000-0000-0000-000000000002");
		assertTrue("the two orders must differ for this test to tell them apart",
				sortsLastInPostgres.compareTo(sortsFirstInPostgres) < 0);

		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, sortsLastInPostgres);
		expectOwnedIn(networkDAO, T_NET_2, sortsFirstInPostgres);
		expect(networkDAO.lockFolderIfWritable(sortsFirstInPostgres, T_CALLER)).andReturn(true);
		expect(networkDAO.lockFolderIfWritable(sortsLastInPostgres, T_CALLER)).andReturn(true);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.eq(sortsLastInPostgres))).andReturn(T_DONE);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_2), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.eq(sortsFirstInPostgres))).andReturn(T_DONE);
		expectTasksStoredThenCommit(networkDAO, 2);
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		// Named in the other order: the route sorts them.
		postTransfer(T_NET_2, T_NET_1);

		assertEquals(new String(response.getOutput()), Status.NO_CONTENT.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
		assertEquals("both networks and both shortcuts are queued for indexing, after the one commit", 4,
				indexed.size());
	}

	@Test
	public void testTransfer_aNetworkNamedTwice_isTransferredOnce() throws Exception {
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, null);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull())).andReturn(T_DONE);
		expectTasksStoredThenCommit(networkDAO, 1);
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		// The second mention used to be refused with 401 after the first had been committed: by
		// then the caller no longer owned the network.
		postTransfer(T_NET_1, T_NET_1);

		assertEquals(new String(response.getOutput()), Status.NO_CONTENT.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
		assertEquals("one network and one shortcut", 2, indexed.size());
	}

	// ── all or nothing ──

	/**
	 * The request that used to be applied in part: the caller owns the first network and not the
	 * second. The first was transferred and committed before the second was looked at.
	 */
	@Test
	public void testTransfer_aNetworkThatIsNotTheCallers_isRefusedBeforeAnythingIsWritten() throws Exception {
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, T_FOLDER);
		expect(networkDAO.isAdmin(T_NET_2, T_CALLER)).andReturn(false);
		networkDAO.close();
		expectLastCall();
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1, T_NET_2);

		assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
		NDExError er = new ObjectMapper().readValue(response.getOutput(), NDExError.class);
		assertEquals("You are not the owner of network " + T_NET_2, er.getMessage());
		// No folder lock, no write, no stored task and no commit: the strict mock allows none.
		verify(networkDAO, daoFactory);
		assertTrue("nothing may be queued for a refused transfer", indexed.isEmpty());
	}

	/**
	 * The early check is an answer at one moment. A network that changes hands or is trashed after it
	 * is caught by the write, which carries the same condition. By then the first network of the
	 * request has been written; the request ends without a commit, so that write is not kept.
	 */
	@Test
	public void testTransfer_aNetworkLostBetweenTheCheckAndTheWrite_endsTheRequestWithoutACommit() throws Exception {
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, T_FOLDER);
		expectOwnedIn(networkDAO, T_NET_2, T_FOLDER);
		// Both networks are in the same folder: it is locked once.
		expect(networkDAO.lockFolderIfWritable(T_FOLDER, T_CALLER)).andReturn(true);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.eq(T_FOLDER))).andReturn(T_DONE);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_2), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.eq(T_FOLDER))).andReturn(null);
		networkDAO.close();
		expectLastCall();
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1, T_NET_2);

		assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
		NDExError er = new ObjectMapper().readValue(response.getOutput(), NDExError.class);
		assertEquals("You are not the owner of network " + T_NET_2, er.getMessage());
		verify(networkDAO, daoFactory);
		assertTrue("the first network was not committed, so nothing may be queued for it", indexed.isEmpty());
	}

	/**
	 * A write that fails, as an insert of the old owner's shortcut can, ends the request the same
	 * way. This is the failure that used to leave a network transferred with no shortcut: the owner
	 * had been committed before the shortcut was written.
	 */
	@Test
	public void testTransfer_aWriteThatFails_endsTheRequestWithoutACommit() throws Exception {
		dispatcher.getProviderFactory().registerProvider(SQLExceptionMapper.class);
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, null);
		expectOwnedIn(networkDAO, T_NET_2, null);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull())).andReturn(T_DONE);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_2), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull()))
				.andThrow(new SQLException("the shortcut could not be inserted"));
		networkDAO.close();
		expectLastCall();
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1, T_NET_2);

		assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
		assertTrue("nothing may be queued for a transfer that was not committed", indexed.isEmpty());
	}

	/**
	 * The index tasks are part of the transaction. They used to be stored after the commit, each on
	 * a connection of its own: when the first could not be stored, the request answered 500 for a
	 * transfer that had been committed, the networks stayed marked incomplete with nothing queued to
	 * complete them, and a retry answered 401 because the caller no longer owned them (found in the
	 * review of issue #236). A task that cannot be stored now ends the request before the commit.
	 */
	@Test
	public void testTransfer_anIndexTaskThatCannotBeStored_endsTheRequestWithoutACommit() throws Exception {
		dispatcher.getProviderFactory().registerProvider(SQLExceptionMapper.class);
		NetworkDAO networkDAO = transferDao();
		expectOwnedIn(networkDAO, T_NET_1, null);
		expectOwnedIn(networkDAO, T_NET_2, null);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_1), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull())).andReturn(T_DONE);
		expect(networkDAO.transferNetwork(EasyMock.eq(T_NET_2), EasyMock.eq(T_CALLER), theNewOwner(),
				EasyMock.anyObject(UUID.class), EasyMock.<UUID>isNull())).andReturn(T_DONE);
		networkDAO.storeTask(EasyMock.anyObject(Task.class));
		expectLastCall().andThrow(new SQLException("the task could not be inserted"));
		networkDAO.close();
		expectLastCall();
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1, T_NET_2);

		assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
		// No commit: both networks, already written, go back. The strict mock allows no commit.
		verify(networkDAO, daoFactory);
		assertTrue("no task may be queued when one of them could not be stored", indexed.isEmpty());
	}

	/**
	 * The new owner must be a live account. An id that is not an account, or an account that has
	 * been deleted, ends the request at the first statement of its transaction, before a network is
	 * read. The lock that statement takes is what keeps the account from being deleted while the
	 * transfer runs; TestUserDAO covers the two statements of that protocol.
	 */
	@Test
	public void testTransfer_toAnAccountThatIsNotLive_readsNoNetwork() throws Exception {
		dispatcher.getProviderFactory().registerProvider(ObjectNotFoundExceptionMapper.class);
		NetworkDAO networkDAO = EasyMock.createStrictMock(NetworkDAO.class);
		expect(networkDAO.lockLiveUser(T_NEW_OWNER)).andReturn(null);
		networkDAO.close();
		expectLastCall();
		replay(networkDAO);
		DAOFactory daoFactory = transferFactory(networkDAO);

		postTransfer(T_NET_1);

		assertEquals(Status.NOT_FOUND.getStatusCode(), response.getStatus());
		verify(networkDAO, daoFactory);
		assertTrue(indexed.isEmpty());
	}

	// ── A transfer to the caller (issue #281) ───────────────────────────────────────────────────
	//
	// Only the owner can transfer a network, so a request that names the caller as newOwner asks for
	// a transfer to the network's own owner. It used to answer 204 and still run the rest of the
	// transfer: the network went to the top level and a shortcut to it was left where it had been.

	@Test
	public void testTransfer_toTheCaller_isRefusedBeforeAnyDaoIsOpened() throws Exception {
		UUID userID = UUID.randomUUID();
		User caller = new User();
		caller.setExternalId(userID);
		expect(mockHttpServletRequest.getAttribute("User")).andReturn(caller).anyTimes();
		replay(mockHttpServletRequest);

		// Hands out no DAO at all. The refusal must come before the first network is read, so that
		// it does not depend on which networks the request lists; asking for a DAO fails the test.
		DAOFactory daoFactory = createMock(DAOFactory.class);
		replay(daoFactory);
		Configuration.getInstance().setDAOFactory(daoFactory);

		TransferOwnershipRequest request = new TransferOwnershipRequest();
		request.setNetworks(List.of(UUID.randomUUID(), UUID.randomUUID()));
		request.setNewOwner(userID);

		ObjectMapper mapper = new ObjectMapper();
		dispatcher.invoke(MockHttpRequest.post("/v3/files/sharing/transfer")
				.content(mapper.writeValueAsBytes(request))
				.contentType(MediaType.APPLICATION_JSON), response);

		assertEquals(new String(response.getOutput()), Status.BAD_REQUEST.getStatusCode(), response.getStatus());
		NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
		assertEquals("You cannot transfer a network to yourself: newOwner must be another user.", er.getMessage());
		verify(daoFactory);
	}

	@Test
	public void testListSharedObjectsUnauthorized() throws Exception {
	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(null);
	    replay(mockHttpServletRequest);

	    MockHttpRequest request = MockHttpRequest.get("/v3/files/sharing/list");
	    dispatcher.invoke(request, response);

	    assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());

	    ObjectMapper mapper = new ObjectMapper();
	    NDExError er = mapper.readValue(response.getOutput(), NDExError.class);
	    assertEquals("You must be logged in.", er.getMessage());
	}

	// ── GET /v3/files/sharing/list: paging (issue #167) ─────────────────────────────────────────
	//
	// The endpoint declared a `limit` parameter and never applied it. It now pages with start/size,
	// and `limit` stays what it always was in practice: ignored.

	/** Signs a user in and returns a FolderDAO that expects exactly one shared listing with this window. */
	private FolderDAO expectSharedListing(int start, int size, List<FileItemSummary> items) throws Exception {
		UUID userId = UUID.randomUUID();
		User user = new User();
		user.setExternalId(userId);
		expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
		replay(mockHttpServletRequest);

		FolderDAO folderDAO = createMock(FolderDAO.class);
		expect(folderDAO.listSharedItems(userId, start, size)).andReturn(items);
		folderDAO.close();
		expectLastCall();
		replay(folderDAO);

		// Only getFolderDAO is expected: the listing used to open a NetworkDAO as well, and a second
		// DAO here would mean the two types are being listed separately again.
		DAOFactory daoFactory = createMock(DAOFactory.class);
		expect(daoFactory.getFolderDAO()).andReturn(folderDAO);
		replay(daoFactory);
		Configuration.getInstance().setDAOFactory(daoFactory);
		return folderDAO;
	}

	private static List<FileItemSummary> twoSharedItems() {
		List<FileItemSummary> items = new ArrayList<>();
		items.add(new FileItemSummary(UUID.randomUUID(), FileType.NETWORK, "Shared network"));
		items.add(new FileItemSummary(UUID.randomUUID(), FileType.FOLDER, "Shared folder"));
		return items;
	}

	/**
	 * Omitting the parameters must stay unbounded. Every existing client calls this endpoint without
	 * start or size, so a default page size here would silently truncate all of them.
	 */
	@Test
	public void testListSharedObjectsWithoutPagingParametersIsUnbounded() throws Exception {
		FolderDAO folderDAO = expectSharedListing(0, -1, twoSharedItems());

		dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list"), response);

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		FileItemSummary[] body = new ObjectMapper().readValue(response.getOutput(), FileItemSummary[].class);
		assertEquals(2, body.length);
		// The DAO's order is the response's order: the endpoint must not regroup by type.
		assertEquals(FileType.NETWORK, body[0].getType());
		assertEquals(FileType.FOLDER, body[1].getType());
		verify(folderDAO);
	}

	/** The page window has to reach the DAO, which is where it is applied. */
	@Test
	public void testListSharedObjectsForwardsThePageWindowToTheDao() throws Exception {
		FolderDAO folderDAO = expectSharedListing(10, 5, twoSharedItems());

		dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?start=10&size=5"), response);

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		verify(folderDAO);
	}

	/**
	 * `limit` was declared and never applied, and at least one client library sends it when its
	 * caller passes one, so such a call returns everything today. Honouring it now would cut that
	 * call to `limit` rows with no offset to reach the rest. It must stay ignored: the DAO is asked
	 * for the unbounded list.
	 */
	@Test
	public void testListSharedObjectsStillIgnoresLimit() throws Exception {
		FolderDAO folderDAO = expectSharedListing(0, -1, twoSharedItems());

		dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?limit=1"), response);

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		FileItemSummary[] body = new ObjectMapper().readValue(response.getOutput(), FileItemSummary[].class);
		assertEquals("limit must not truncate the listing", 2, body.length);
		verify(folderDAO);
	}

	/**
	 * "Ignored" means it changes nothing, not that the caller gets everything: with a size as well,
	 * the size alone decides the page. limit=10 must neither widen a page of two nor replace it.
	 */
	@Test
	public void testListSharedObjectsIgnoresLimitWhenSizeIsGivenToo() throws Exception {
		FolderDAO folderDAO = expectSharedListing(0, 2, twoSharedItems());

		dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?limit=10&size=2"), response);

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		verify(folderDAO);
	}

	/** A negative offset is rejected rather than clamped, so a caller computing it finds out. */
	@Test
	public void testListSharedObjectsRejectsANegativeStart() throws Exception {
		User user = new User();
		user.setExternalId(UUID.randomUUID());
		expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
		replay(mockHttpServletRequest);

		// No DAO may be opened for a request that is refused: a factory with no expectations fails
		// the test if the endpoint reaches for one.
		DAOFactory daoFactory = createMock(DAOFactory.class);
		replay(daoFactory);
		Configuration.getInstance().setDAOFactory(daoFactory);

		dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?start=-1"), response);

		assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
		verify(daoFactory);
	}

	/**
	 * A start or size that is not a whole number is the caller's mistake and must be answered as one.
	 * Bound as int, such a value failed inside JAX-RS before this method ran, and the application's
	 * catch-all mapper reported that as a 500. The catch-all is registered here as the application has
	 * it: without it the mock dispatcher answers 404 for the old failure, which hides the bug.
	 */
	@Test
	public void testListSharedObjectsRejectsValuesThatAreNotWholeNumbers() throws Exception {
		User user = new User();
		user.setExternalId(UUID.randomUUID());
		expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
		replay(mockHttpServletRequest);

		// No DAO may be opened for a request that is refused.
		DAOFactory daoFactory = createMock(DAOFactory.class);
		replay(daoFactory);
		Configuration.getInstance().setDAOFactory(daoFactory);
		dispatcher.getProviderFactory().registerProvider(DefaultExceptionMapper.class);

		String[] refused = {
				"start=abc", "size=abc",                       // text
				"start=1.5", "size=1e3", "start=%205",         // numbers Integer.parseInt does not take
				"start=2147483648", "size=2147483648",         // one past Integer.MAX_VALUE
				"size=-2147483649"                             // one past Integer.MIN_VALUE
		};
		for (String query : refused) {
			MockHttpResponse refusal = new MockHttpResponse();
			dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?" + query), refusal);
			assertEquals(query + ": " + refusal.getContentAsString(),
					Status.BAD_REQUEST.getStatusCode(), refusal.getStatus());
			NDExError error = new ObjectMapper().readValue(refusal.getOutput(), NDExError.class);
			String name = query.substring(0, query.indexOf('='));
			assertTrue(query + ": the message must name the parameter. Got: " + error.getMessage(),
					error.getMessage().startsWith("'" + name + "' must be a whole number"));
		}
		verify(daoFactory);
	}

	/**
	 * Converting the values here instead of in JAX-RS must not change which values are accepted, or
	 * what they mean. Each of these was accepted before, with the meaning asserted.
	 */
	@Test
	public void testListSharedObjectsStillAcceptsEveryFormItAcceptedBefore() throws Exception {
		UUID userId = UUID.randomUUID();
		User user = new User();
		user.setExternalId(userId);
		expect(mockHttpServletRequest.getAttribute("User")).andReturn(user).anyTimes();
		replay(mockHttpServletRequest);

		// query, then the window the DAO must be asked for
		Object[][] accepted = {
				{ "start=%2B5", 5, -1 },         // an explicit plus sign
				{ "start=007", 7, -1 },          // leading zeros
				{ "start=-0", 0, -1 },
				{ "size=", 0, -1 },              // an empty size is the parameter left out
				{ "size=0", 0, 0 },
				{ "size=-1", 0, -1 },
				{ "start=2147483647&size=2147483647", Integer.MAX_VALUE, Integer.MAX_VALUE },
				{ "size=-2147483648", 0, Integer.MIN_VALUE }
		};
		for (Object[] expected : accepted) {
			FolderDAO folderDAO = createMock(FolderDAO.class);
			expect(folderDAO.listSharedItems(userId, (Integer) expected[1], (Integer) expected[2]))
					.andReturn(new ArrayList<>());
			folderDAO.close();
			expectLastCall();
			replay(folderDAO);
			DAOFactory daoFactory = createMock(DAOFactory.class);
			expect(daoFactory.getFolderDAO()).andReturn(folderDAO);
			replay(daoFactory);
			Configuration.getInstance().setDAOFactory(daoFactory);

			MockHttpResponse answer = new MockHttpResponse();
			dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?" + expected[0]), answer);
			assertEquals(expected[0] + ": " + answer.getContentAsString(),
					Status.OK.getStatusCode(), answer.getStatus());
			verify(folderDAO);
		}
	}

	/**
	 * An empty start used to fail the conversion to int; an empty size never did, because it was
	 * boxed. Both now mean the parameter was left out, so the two behave alike.
	 */
	@Test
	public void testListSharedObjectsTreatsAnEmptyStartAsLeftOut() throws Exception {
		FolderDAO folderDAO = expectSharedListing(0, -1, twoSharedItems());

		dispatcher.invoke(MockHttpRequest.get("/v3/files/sharing/list?start="), response);

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		verify(folderDAO);
	}

	/**
	 * What the OpenAPI document says, read the way the server builds it. The document listed `limit`,
	 * which the server ignored, and is where a client author looks first. Adding any @ApiResponse
	 * drops the response the generator would have written, so the 200 has to carry the array schema
	 * itself, which is checked here too.
	 */
	@Test
	public void testListSharedObjectsDocumentsStartAndSizeAndNoLimit() {
		Operation operation = new Reader(new OpenAPI()).read(FileServiceV3.class)
				.getPaths().get("/v3/files/sharing/list").getGet();

		List<String> names = new ArrayList<>();
		for (Parameter parameter : operation.getParameters()) {
			names.add(parameter.getName());
		}
		// The order is checked on purpose. Without @JsonPropertyOrder on PagingParameters it follows
		// Class.getDeclaredMethods(), which differs between JVM builds: this assertion passed on one
		// JDK 17 and failed on another with [size, start].
		assertEquals(List.of("start", "size"), names);

		// Bound as strings (see PagingParameters) but published as integers, which is what a
		// generated client relies on.
		Schema<?> start = operation.getParameters().get(0).getSchema();
		Schema<?> size = operation.getParameters().get(1).getSchema();
		assertEquals("integer", start.getType());
		assertEquals("int32", start.getFormat());
		assertEquals(0, java.math.BigDecimal.ZERO.compareTo(start.getMinimum()));
		assertEquals("integer", size.getType());
		assertEquals("int32", size.getFormat());
		// The description tells the caller to pass -1 for every item, and the server accepts it. A
		// minimum of 1 here made a client that validates against the document refuse that request.
		assertEquals("size=-1 is accepted and documented, so the schema must not exclude it",
				null, size.getMinimum());

		assertTrue(operation.getResponses().containsKey("400"));
		assertTrue(operation.getResponses().containsKey("401"));
		Schema<?> ok = operation.getResponses().get("200").getContent()
				.get(MediaType.APPLICATION_JSON).getSchema();
		assertEquals("the 200 must be documented as an array", "array", ok.getType());
		assertEquals("#/components/schemas/FileItemSummary", ok.getItems().get$ref());
	}

	private static class TestFileServiceV3NoIndex extends FileServiceV3 {
		public TestFileServiceV3NoIndex(HttpServletRequest request) {
			super(request);
		}

		@Override
		protected void createFileIndex(UUID fileId, UUID userId, String username, VisibilityType visibility,
									   FileType fileType, boolean createOnly, boolean ignoreCxFiles) {
			// no indexing in tests; record what was asked for so a test can assert on it
			indexed.add(fileId + "|" + userId + "|" + username + "|" + visibility + "|" + fileType);
		}
		@Override
		protected void deleteFileIndex(UUID folderUUID) throws SQLException, NdexException, IOException {

		}

		/** A task that only says what it would index. Nothing is read from the Solr configuration. */
		@Override
		protected NdexSystemTask newFileIndexTask(UUID fileId, User user, VisibilityType visibility,
				FileType fileType, boolean createOnly, boolean ignoreCxFiles) {
			return new RecordedIndexTask(fileId + "|" + user.getExternalId() + "|" + user.getUserName() + "|"
					+ visibility + "|" + fileType);
		}

		/** No queue in tests; record what was handed over, in the form createFileIndex records it. */
		@Override
		protected void queueStoredTasks(List<? extends NdexSystemTask> tasks) {
			for (NdexSystemTask task : tasks) {
				indexed.add(((RecordedIndexTask) task).what);
				queuedTaskIds.add(task.getTaskId());
			}
		}
	}

	private static final class RecordedIndexTask extends NdexSystemTask {
		private final String what;

		RecordedIndexTask(String what) {
			this.what = what;
		}

		@Override
		public void run() {
		}

		@Override
		public TaskType getTaskType() {
			return TaskType.SYS_SOLR_REBUILD_NETWORK_INDEX;
		}
	}

}
