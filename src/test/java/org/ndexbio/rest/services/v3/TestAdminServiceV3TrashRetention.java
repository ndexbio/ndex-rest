package org.ndexbio.rest.services.v3;

import static org.easymock.EasyMock.anyInt;
import static org.easymock.EasyMock.anyObject;
import static org.easymock.EasyMock.createMock;
import static org.easymock.EasyMock.eq;
import static org.easymock.EasyMock.expect;
import static org.easymock.EasyMock.expectLastCall;
import static org.easymock.EasyMock.replay;
import static org.easymock.EasyMock.verify;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.easymock.Capture;
import org.easymock.EasyMock;
import org.jboss.resteasy.mock.MockDispatcherFactory;
import org.jboss.resteasy.mock.MockHttpRequest;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.jboss.resteasy.spi.Dispatcher;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.DeletedFileIds;
import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.TrashDAO;
import org.ndexbio.common.models.dao.TrashRoot;
import org.ndexbio.model.object.FileType;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.TestConfigHelper;
import org.ndexbio.rest.exceptions.mappers.BadRequestExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.DefaultExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.ForbiddenExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.NdexExceptionMapper;
import org.ndexbio.rest.exceptions.mappers.UnauthorizedOperationExceptionMapper;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response.Status;

/**
 * Trash retention: {@code POST /v3/admin/trash/purge-expired}.
 *
 * <p>The endpoint permanently deletes other users' data, so most of these tests are about the
 * occasions on which it must do nothing: no admin key, the wrong host, no explicit instruction to
 * delete, a window shorter than the one users were promised, a sweep already under way, retention
 * switched off. The rest pin down how a sweep behaves once it does run — one root at a time, a failure
 * costing only the root it happened to.</p>
 *
 * <p>The DAO is mocked, and strictly: a call the test did not expect fails it. That is what turns
 * "nothing was deleted" into an assertion.</p>
 */
public class TestAdminServiceV3TrashRetention {

	private static final String ENDPOINT = "/v3/admin/trash/purge-expired";

	/** A request header that only arrives with requests a reverse proxy passed on. */
	private static final String FORWARDED_FOR = "X-Forwarded-For";

	private static final UUID OWNER = UUID.fromString("33333333-3333-3333-3333-333333333333");
	private static final TrashRoot FOLDER_ROOT =
			new TrashRoot(UUID.fromString("11111111-1111-1111-1111-111111111111"), FileType.FOLDER, OWNER);
	private static final TrashRoot NETWORK_ROOT =
			new TrashRoot(UUID.fromString("22222222-2222-2222-2222-222222222222"), FileType.NETWORK, OWNER);
	private static final TrashRoot SHORTCUT_ROOT =
			new TrashRoot(UUID.fromString("44444444-4444-4444-4444-444444444444"), FileType.SHORTCUT, OWNER);

	private Dispatcher dispatcher;
	private HttpServletRequest httpRequest;
	private MockHttpResponse response;

	/** The roots whose post-purge cleanup the service asked for, in order. */
	private final List<UUID> finished = new ArrayList<>();

	@BeforeClass
	public static void initConfiguration() throws Exception {
		TestConfigHelper.initIfNeeded();
	}

	@Before
	public void before() {
		httpRequest = createMock(HttpServletRequest.class);
		dispatcher = MockDispatcherFactory.createDispatcher();
		dispatcher.getRegistry().addSingletonResource(new AdminServiceV3(httpRequest) {
			// The real cleanup queues index tasks and removes files; record that it was asked for.
			@Override
			protected void finishPurge(UUID taskResource, PurgeResult result) {
				finished.add(taskResource);
			}
		});
		// The mappers the application runs with, the catch-all included, so a status asserted here
		// is the status a deployed server answers with.
		for (Class<?> mapper : new Class<?>[] { UnauthorizedOperationExceptionMapper.class,
				BadRequestExceptionMapper.class, ForbiddenExceptionMapper.class, NdexExceptionMapper.class,
				DefaultExceptionMapper.class }) {
			dispatcher.getProviderFactory().registerProvider(mapper);
		}
		response = new MockHttpResponse();
		finished.clear();

		Configuration.getInstance().setProperty(AdminServiceV3.TRASH_RETENTION_DAYS_PROP, "30");
		Configuration.getInstance().setProperty(AdminServiceV3.ALLOWED_ADMIN_HOSTS_PROP, "localhost");
	}

	// ── fixtures ──────────────────────────────────────────────────────────────

	/** Where the request appears to come from, and whether a proxy passed it on. */
	private void requestFrom(String remoteAddr, String forwardedFor) {
		expect(httpRequest.getRemoteAddr()).andReturn(remoteAddr).anyTimes();
		expect(httpRequest.getHeader(FORWARDED_FOR)).andReturn(forwardedFor).anyTimes();
		expect(httpRequest.getAttribute("User")).andReturn(null).anyTimes();
		replay(httpRequest);
	}

	/** A direct call made on the server itself: what a scheduled job looks like. */
	private void calledOnTheServer() {
		requestFrom("127.0.0.1", null);
	}

	/** A factory that must never be asked for a DAO: nothing may be read, let alone deleted. */
	private static DAOFactory untouchedDatabase() {
		DAOFactory factory = createMock(DAOFactory.class);
		replay(factory);
		Configuration.getInstance().setDAOFactory(factory);
		return factory;
	}

	/** A factory handing out {@code dao} for every unit of work the sweep opens. */
	private static DAOFactory databaseWith(TrashDAO dao) throws Exception {
		DAOFactory factory = createMock(DAOFactory.class);
		expect(factory.getTrashDAO()).andReturn(dao).anyTimes();
		replay(factory);
		Configuration.getInstance().setDAOFactory(factory);
		return factory;
	}

	/** A DAO on which the sweep lock is free and bookkeeping calls are allowed any number of times. */
	private static TrashDAO sweepableDao() throws Exception {
		TrashDAO dao = createMock(TrashDAO.class);
		expect(dao.tryLockRetentionSweep()).andReturn(true).anyTimes();
		dao.commit();
		expectLastCall().anyTimes();
		dao.close();
		expectLastCall().anyTimes();
		return dao;
	}

	private static PurgeResult purged(int folders, int networks, int shortcuts) {
		return new PurgeResult(new DeletedFileIds(ids(folders), ids(networks), ids(shortcuts)), List.of());
	}

	private static List<UUID> ids(int n) {
		List<UUID> ids = new ArrayList<>();
		for (int i = 0; i < n; i++)
			ids.add(UUID.randomUUID());
		return ids;
	}

	/** Posts with the valid admin key. */
	private void post(String query) throws Exception {
		post(query, AdminServiceV3.adminKey());
	}

	/** Posts with {@code key} in the admin key header, or without the header when it is null. */
	private void post(String query, String key) throws Exception {
		MockHttpRequest request = MockHttpRequest.post(ENDPOINT + query);
		if (key != null)
			request.header(AdminServiceV3.ADMIN_KEY_HEADER, key);
		dispatcher.invoke(request, response);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> body() throws Exception {
		return new ObjectMapper().readValue(response.getOutput(), Map.class);
	}

	// ── who may run it ────────────────────────────────────────────────────────

	@Test
	public void aCallWithoutTheAdminKeyIsRejected() throws Exception {
		calledOnTheServer();
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false", null);

		assertEquals(Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
		verify(db);
	}

	/** Being on the server is not enough: any local user or process could make the call. */
	@Test
	public void aWrongAdminKeyIsRejectedEvenOnTheServer() throws Exception {
		for (String wrong : new String[] { "hithere", "bm90LXRoZS1rZXk=", AdminServiceV3.adminKey() + "x" }) {
			before();
			calledOnTheServer();
			DAOFactory db = untouchedDatabase();

			post("?dryRun=false", wrong);

			assertEquals("key " + wrong, Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
			verify(db);
		}
	}

	/** The key is the system password, base64 encoded — the key the other admin endpoints take. */
	@Test
	public void theAdminKeyIsTheEncodedSystemPassword() {
		assertEquals("aGl0aGVyZQ==", AdminServiceV3.adminKey());   // "hithere", from TestConfigHelper
	}

	@Test
	public void theRightKeyFromAHostThatIsNotAllowedIsRejected() throws Exception {
		requestFrom("203.0.113.7", null);
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false");

		assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
		verify(db);
	}

	/**
	 * Behind a reverse proxy on the same machine, every request from the internet arrives from the
	 * loopback address. The proxy marks what it forwards, and a forwarded request is never local.
	 */
	@Test
	public void aRequestForwardedByAProxyIsRejectedEvenFromLoopback() throws Exception {
		requestFrom("127.0.0.1", "198.51.100.23");
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false");

		assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
		verify(db);
	}

	/** No allow-list configured means no host is allowed — not every host. */
	@Test
	public void noHostIsAllowedWhenTheAllowListIsMissing() throws Exception {
		Configuration.getInstance().setProperty(AdminServiceV3.ALLOWED_ADMIN_HOSTS_PROP, " ");
		calledOnTheServer();
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false");

		assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
		verify(db);
	}

	@Test
	public void allowListMatchesLoopbackAddressesNamesAndLiterals() {
		assertTrue(AdminServiceV3.isAllowedAdminHost("127.0.0.1", "localhost"));
		assertTrue("IPv6 loopback is localhost too", AdminServiceV3.isAllowedAdminHost("0:0:0:0:0:0:0:1", "localhost"));
		assertTrue(AdminServiceV3.isAllowedAdminHost("10.1.2.3", "localhost, 10.1.2.3"));
		assertFalse(AdminServiceV3.isAllowedAdminHost("10.1.2.4", "localhost 10.1.2.3"));
		assertFalse(AdminServiceV3.isAllowedAdminHost("127.0.0.1", ""));
		assertFalse(AdminServiceV3.isAllowedAdminHost(null, "localhost"));
	}

	// ── it deletes only when told to, and never early ─────────────────────────

	/**
	 * A call that does not say dryRun=false reports and deletes nothing. The strict DAO mock has no
	 * expectation for a purge, so one would fail the test.
	 */
	@Test
	public void aCallWithoutDryRunFalseDeletesNothing() throws Exception {
		calledOnTheServer();
		TrashDAO dao = sweepableDao();
		expect(dao.countExpiredTrashRoots(anyObject(Timestamp.class))).andReturn(12L);
		expect(dao.listExpiredTrashRoots(anyObject(Timestamp.class), eq(AdminServiceV3.DEFAULT_PURGE_LIMIT)))
				.andReturn(List.of(FOLDER_ROOT, NETWORK_ROOT));
		replay(dao);
		databaseWith(dao);

		post("");

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		Map<String, Object> summary = body();
		assertEquals(true, summary.get("dryRun"));
		assertEquals(12, summary.get("expiredRoots"));
		assertEquals(2, summary.get("wouldPurgeRoots"));
		assertEquals(12, summary.get("remainingExpiredRoots"));
		assertTrue(finished.isEmpty());
		verify(dao);
	}

	/**
	 * Left to the framework, "flase" parses as false — a real, irreversible run from a typo. Anything
	 * that is not exactly true or false is refused.
	 */
	@Test
	public void aMisspelledDryRunIsRefusedRatherThanReadAsFalse() throws Exception {
		calledOnTheServer();
		DAOFactory db = untouchedDatabase();

		post("?dryRun=flase");

		assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
		verify(db);
	}

	/**
	 * The configured window is what users were promised. A call may keep trash longer, never delete
	 * it sooner, so a mistyped number on a cron line cannot empty every bin.
	 */
	@Test
	public void aWindowShorterThanTheConfiguredOneIsRefused() throws Exception {
		calledOnTheServer();
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false&olderThanDays=3");

		assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
		verify(db);
	}

	@Test
	public void theCutoffIsTheWindowBeforeNow() throws Exception {
		calledOnTheServer();
		TrashDAO dao = sweepableDao();
		Capture<Timestamp> cutoff = EasyMock.newCapture();
		expect(dao.countExpiredTrashRoots(EasyMock.capture(cutoff))).andReturn(0L);
		expect(dao.listExpiredTrashRoots(anyObject(Timestamp.class), anyInt())).andReturn(List.of());
		replay(dao);
		databaseWith(dao);

		post("?olderThanDays=45&limit=10");

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		assertEquals(45, body().get("retentionDays"));
		Duration age = Duration.between(cutoff.getValue().toInstant(), Instant.now());
		assertTrue("cutoff should be 45 days ago, was " + age, age.toDays() == 45 || age.toDays() == 44);
	}

	@Test
	public void aLimitBelowOneOrNotANumberIsRefused() throws Exception {
		for (String bad : new String[] { "0", "-5", "many" }) {
			before();
			calledOnTheServer();
			DAOFactory db = untouchedDatabase();

			post("?limit=" + bad);

			assertEquals("limit=" + bad, Status.BAD_REQUEST.getStatusCode(), response.getStatus());
			verify(db);
		}
	}

	// ── configuration ─────────────────────────────────────────────────────────

	/** Zero switches retention off. A scheduled call then succeeds quietly and touches nothing. */
	@Test
	public void retentionSwitchedOffDeletesNothingAndSaysSo() throws Exception {
		Configuration.getInstance().setProperty(AdminServiceV3.TRASH_RETENTION_DAYS_PROP, "0");
		calledOnTheServer();
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false");

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		assertEquals(false, body().get("enabled"));
		verify(db);
	}

	@Test
	public void thirtyDaysWhenTheWindowIsNotConfigured() throws Exception {
		Configuration.getInstance().setProperty(AdminServiceV3.TRASH_RETENTION_DAYS_PROP, "");
		assertEquals(30, AdminServiceV3.configuredTrashRetentionDays());
	}

	/** A window the server cannot read must stop the sweep, not fall back to a guess. */
	@Test
	public void anUnreadableWindowStopsTheSweep() throws Exception {
		Configuration.getInstance().setProperty(AdminServiceV3.TRASH_RETENTION_DAYS_PROP, "thirty");
		calledOnTheServer();
		DAOFactory db = untouchedDatabase();

		post("?dryRun=false");

		assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
		verify(db);
	}

	// ── the sweep itself ──────────────────────────────────────────────────────

	@Test
	public void aSecondSweepIsTurnedAwayWhileOneIsRunning() throws Exception {
		calledOnTheServer();
		TrashDAO dao = createMock(TrashDAO.class);
		expect(dao.tryLockRetentionSweep()).andReturn(false);
		dao.close();
		expectLastCall().anyTimes();
		replay(dao);   // strict: nothing may be counted, listed or purged
		databaseWith(dao);

		post("?dryRun=false");

		assertEquals(Status.CONFLICT.getStatusCode(), response.getStatus());
		verify(dao);
	}

	@Test
	public void everyExpiredRootIsPurgedAndCleanedUpAfter() throws Exception {
		calledOnTheServer();
		TrashDAO dao = sweepableDao();
		expect(dao.countExpiredTrashRoots(anyObject(Timestamp.class))).andReturn(2L);
		expect(dao.listExpiredTrashRoots(anyObject(Timestamp.class), eq(50))).andReturn(List.of(FOLDER_ROOT, NETWORK_ROOT));
		expect(dao.purgeExpiredTrashRoot(eq(FOLDER_ROOT), anyObject(Timestamp.class))).andReturn(purged(2, 3, 1));
		expect(dao.purgeExpiredTrashRoot(eq(NETWORK_ROOT), anyObject(Timestamp.class))).andReturn(purged(0, 1, 0));
		expect(dao.countExpiredTrashRoots(anyObject(Timestamp.class))).andReturn(0L);
		replay(dao);
		databaseWith(dao);

		post("?dryRun=false&limit=50");

		assertEquals(Status.OK.getStatusCode(), response.getStatus());
		Map<String, Object> summary = body();
		assertEquals(false, summary.get("dryRun"));
		assertEquals(2, summary.get("purgedRoots"));
		assertEquals(2, summary.get("purgedFolders"));
		assertEquals(4, summary.get("purgedNetworks"));
		assertEquals(1, summary.get("purgedShortcuts"));
		assertEquals(0, summary.get("failedRoots"));
		assertEquals(0, summary.get("remainingExpiredRoots"));
		// Search documents and network files are cleaned up for each root that was purged.
		assertEquals(List.of(FOLDER_ROOT.id(), NETWORK_ROOT.id()), finished);
		verify(dao);
	}

	/**
	 * One root fails, one was restored by its owner while the sweep ran, one is purged. The failure
	 * costs only its own root, and the response is an error so whatever scheduled the call notices.
	 */
	@Test
	public void aFailingRootDoesNotStopTheOthersAndIsReportedAsAnError() throws Exception {
		calledOnTheServer();
		TrashDAO dao = sweepableDao();
		expect(dao.countExpiredTrashRoots(anyObject(Timestamp.class))).andReturn(3L);
		expect(dao.listExpiredTrashRoots(anyObject(Timestamp.class), anyInt()))
				.andReturn(List.of(FOLDER_ROOT, NETWORK_ROOT, SHORTCUT_ROOT));
		expect(dao.purgeExpiredTrashRoot(eq(FOLDER_ROOT), anyObject(Timestamp.class)))
				.andThrow(new SQLException("deadlock detected"));
		expect(dao.purgeExpiredTrashRoot(eq(NETWORK_ROOT), anyObject(Timestamp.class))).andReturn(null);
		expect(dao.purgeExpiredTrashRoot(eq(SHORTCUT_ROOT), anyObject(Timestamp.class))).andReturn(purged(0, 0, 1));
		expect(dao.countExpiredTrashRoots(anyObject(Timestamp.class))).andReturn(1L);
		replay(dao);
		databaseWith(dao);

		post("?dryRun=false");

		assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
		Map<String, Object> summary = body();
		assertEquals(1, summary.get("failedRoots"));
		assertEquals(1, summary.get("skippedRoots"));
		assertEquals(1, summary.get("purgedRoots"));
		assertEquals(1, summary.get("remainingExpiredRoots"));
		assertEquals("only the root that was actually purged is cleaned up", List.of(SHORTCUT_ROOT.id()), finished);
		verify(dao);
	}
}
