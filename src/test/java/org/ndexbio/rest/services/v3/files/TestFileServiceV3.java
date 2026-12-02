package org.ndexbio.rest.services.v3.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response.Status;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.HashMap;
import org.easymock.EasyMock;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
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
import org.ndexbio.rest.exceptions.mappers.UnauthorizedOperationExceptionMapper;
import jakarta.ws.rs.core.MediaType;
import org.ndexbio.model.object.CopyRequest;
import org.ndexbio.model.object.SharingMemberRequest;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.SharingSimpleRequest;
import org.ndexbio.model.object.TransferOwnershipRequest;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.models.dao.ShortcutDAO;
import org.ndexbio.model.object.NdexObjectUpdateStatus;

/**
 *
 * @author churas
 */
public class TestFileServiceV3 {
	
    /** What the service asked to have indexed, as "id|ownerId|ownerName|visibility|type". */
    private static final List<String> indexed = new ArrayList<>();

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

	@Test
	public void testTransferNetworksOwnershipSuccess() throws Exception {
	    UUID userID = UUID.randomUUID();
	    User fakeUser = new User();
	    fakeUser.setExternalId(userID);

	    expect(mockHttpServletRequest.getAttribute("User")).andReturn(fakeUser).anyTimes();
	    replay(mockHttpServletRequest);

	    UUID networkId = UUID.randomUUID();
	    UUID newOwnerId = UUID.randomUUID();
	    UUID parentId = UUID.randomUUID();
	    String networkName = "Test Network";
		User newFakeUser = new User();
		newFakeUser.setExternalId(newOwnerId);

	    TransferOwnershipRequest request = new TransferOwnershipRequest();
	    List<UUID> networks = new ArrayList<>();
	    networks.add(networkId);
	    request.setNetworks(networks);
	    request.setNewOwner(newOwnerId);

	    ObjectMapper mapper = new ObjectMapper();
	    byte[] json = mapper.writeValueAsBytes(request);

	    // Mock NetworkDAO
	    NetworkDAO mockNetworkDAO = createMock(NetworkDAO.class);
	    expect(mockNetworkDAO.isAdmin(networkId, userID)).andReturn(true);
	    expect(mockNetworkDAO.getNetworkFolder(networkId)).andReturn(parentId);
	    expect(mockNetworkDAO.getNetworkName(networkId)).andReturn(networkName);
	    expect(mockNetworkDAO.grantPrivilegeToUser(networkId, newOwnerId, Permissions.ADMIN)).andReturn(1);
	    mockNetworkDAO.setNetworkFolder(networkId, null);
	    EasyMock.expectLastCall();
	    mockNetworkDAO.commit();
	    EasyMock.expectLastCall();
		expect(mockNetworkDAO.getNetworkVisibility(networkId)).andReturn(VisibilityType.PRIVATE);
	    mockNetworkDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockNetworkDAO);

	    // Mock ShortcutDAO
	    ShortcutDAO mockShortcutDAO = createMock(ShortcutDAO.class);
	    expect(mockShortcutDAO.createShortcut(
	        EasyMock.anyObject(UUID.class),
	        EasyMock.eq(userID),
	        EasyMock.eq(parentId),
	        EasyMock.eq(networkName),
	        EasyMock.eq(networkId),
	        EasyMock.eq(FileType.NETWORK)
	    )).andReturn(new NdexObjectUpdateStatus());
	    mockShortcutDAO.commit();
	    EasyMock.expectLastCall();
		expect(mockShortcutDAO.getShortcutVisibility(EasyMock.anyObject(UUID.class))).andReturn(VisibilityType.PRIVATE);
	    mockShortcutDAO.close();
	    EasyMock.expectLastCall();
	    replay(mockShortcutDAO);
		UserDAO mockUserDAO = createMock(UserDAO.class);
		expect(mockUserDAO.getUserById(newOwnerId, false, false)).andReturn(newFakeUser);
		mockUserDAO.close();
		EasyMock.expectLastCall();
		replay(mockUserDAO);

	    // Mock DAOFactory
	    DAOFactory mockDAOFactory = createMock(DAOFactory.class);
	    expect(mockDAOFactory.getNetworkDAO()).andReturn(mockNetworkDAO);
	    expect(mockDAOFactory.getShortcutDAO()).andReturn(mockShortcutDAO);
		expect(mockDAOFactory.getUserDAO()).andReturn(mockUserDAO);
	    replay(mockDAOFactory);

	    Configuration.getInstance().setDAOFactory(mockDAOFactory);

	    MockHttpRequest httpRequest = MockHttpRequest.post("/v3/files/sharing/transfer")
	        .content(json)
	        .contentType(MediaType.APPLICATION_JSON);

	    dispatcher.invoke(httpRequest, response);
		System.out.println("Response body: " + new String(response.getOutput()));
	    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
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
	}

}
