package org.ndexbio.common.models.dao.postgresql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.UUID;

import org.junit.Test;
import static org.easymock.EasyMock.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.Set;

import org.easymock.Capture;
import org.easymock.CaptureType;
import org.ndexbio.common.models.dao.AccessKeyResolver;
import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.common.models.dao.TransferredNetwork;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.Status;
import org.ndexbio.model.object.Task;
import org.ndexbio.model.object.TaskType;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.NetworkIndexLevel;
import org.ndexbio.model.object.network.VisibilityType;

public class TestPostgresNetworkDAO {

    private static final UUID NET = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID VIEWER = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final String FRAGMENT = "__RESOLVER_FRAGMENT__";

    // ── read/write authorization goes through the injected resolver (issue #165) ──
    //
    // The predicate is built by the resolver and embedded in the query, so these assert both that the
    // resolver is consulted with the right arguments and that its output reaches the executed SQL. A
    // sentinel fragment is used so the assertion cannot pass by coincidence against real SQL keywords.

    /**
     * Read checks must ask for {@code READ}-granted folders. Asking for {@code WRITE} here would hide
     * content a user can legitimately read.
     */
    @Test
    public void testIsReadableUsesReadableFragmentAndReadGrantedFolders() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        Set<UUID> granted = Collections.singleton(UUID.randomUUID());
        expect(resolver.grantedFolderIds(VIEWER, Permissions.READ)).andReturn(granted);
        expect(resolver.readableConditionSql(FileType.NETWORK, "n", VIEWER, granted)).andReturn(FRAGMENT);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        pst.setObject(anyInt(), anyObject());
        expectLastCall().anyTimes();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(true);
        expect(rs.getBoolean(1)).andReturn(true);
        rs.close();
        expectLastCall();
        pst.close();
        expectLastCall();
        replay(conn, pst, rs, resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        dao.setPermissionResolver(resolver);

        assertTrue(dao.isReadable(NET, VIEWER));
        assertTrue(sql.getValue().contains(FRAGMENT));
        verify(conn, pst, rs, resolver);
    }

    /**
     * Write checks must use the <em>writable</em> fragment and ask for {@code WRITE}-granted folders.
     *
     * <p>Both halves matter. Using the readable fragment would let public visibility confer write, and
     * asking for {@code READ}-granted folders would let a read-only grantee edit everything in a shared
     * folder. The strict mock fails the test if either argument is wrong.</p>
     */
    @Test
    public void testIsWriteableUsesWritableFragmentAndWriteGrantedFolders() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        Set<UUID> granted = Collections.singleton(UUID.randomUUID());
        expect(resolver.grantedFolderIds(VIEWER, Permissions.WRITE)).andReturn(granted);
        expect(resolver.writableConditionSql(FileType.NETWORK, "n", VIEWER, granted)).andReturn(FRAGMENT);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        pst.setObject(anyInt(), anyObject());
        expectLastCall().anyTimes();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(true);   // a row means the predicate matched
        rs.close();
        expectLastCall();
        pst.close();
        expectLastCall();
        replay(conn, pst, rs, resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        dao.setPermissionResolver(resolver);

        assertTrue(dao.isWriteable(NET, VIEWER));
        assertTrue(sql.getValue().contains(FRAGMENT));
        verify(conn, pst, rs, resolver);
    }

    /** No row means the predicate did not match, so write access is denied. */
    @Test
    public void testIsWriteableDeniedWhenPredicateMatchesNoRow() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        expect(resolver.grantedFolderIds(VIEWER, Permissions.WRITE))
                .andReturn(Collections.<UUID>emptySet());
        expect(resolver.writableConditionSql(eq(FileType.NETWORK), eq("n"), eq(VIEWER), anyObject()))
                .andReturn(FRAGMENT);
        expect(conn.prepareStatement(anyString())).andReturn(pst);
        pst.setObject(anyInt(), anyObject());
        expectLastCall().anyTimes();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(false);
        rs.close();
        expectLastCall();
        pst.close();
        expectLastCall();
        replay(conn, pst, rs, resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        dao.setPermissionResolver(resolver);

        assertFalse(dao.isWriteable(NET, VIEWER));
        verify(resolver);
    }

    /** The Solr audience lookup must come from the resolver, not a direct-row query. */
    @Test
    public void testGetAllMembershipsOnNetworkDelegatesToEffectiveMembers() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        java.util.Map<Permissions, java.util.Collection<String>> expected = new java.util.HashMap<>();
        expected.put(Permissions.ADMIN, java.util.Arrays.asList("owner"));
        expected.put(Permissions.WRITE, java.util.Arrays.asList("writer"));
        expected.put(Permissions.READ, java.util.Arrays.asList("reader"));
        expect(resolver.effectiveMembers(NET, FileType.NETWORK)).andReturn(expected);
        replay(conn, resolver);   // conn strict: no direct-row query may be issued

        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        dao.setPermissionResolver(resolver);

        assertEquals(expected, dao.getAllMembershipsOnNetwork(NET));
        verify(conn, resolver);
    }

    @Test
    public void testAccessKeyIsValidDelegatesToResolver() throws SQLException {
        Connection mockConn = createMock(Connection.class);
        AccessKeyResolver resolver = createMock(AccessKeyResolver.class);
        UUID net = UUID.randomUUID();
        expect(resolver.isNetworkKeyValid(net, "k")).andReturn(true);
        replay(mockConn, resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(mockConn);
        dao.setAccessKeyResolver(resolver);
        assertTrue(dao.accessKeyIsValid(net, "k"));

        verify(resolver);
    }

    @Test
    public void testAccessKeyIsValidEmptyKeySkipsResolver() throws SQLException {
        Connection mockConn = createMock(Connection.class);
        AccessKeyResolver resolver = createMock(AccessKeyResolver.class);
        replay(mockConn, resolver); // resolver must NOT be consulted for an empty key

        PostgresNetworkDAO dao = new PostgresNetworkDAO(mockConn);
        dao.setAccessKeyResolver(resolver);
        assertFalse(dao.accessKeyIsValid(UUID.randomUUID(), ""));
        assertFalse(dao.accessKeyIsValid(UUID.randomUUID(), null));

        verify(resolver);
    }

    @Test
    public void testSetErrorMessageNull_usesJdbcNull() throws SQLException {
        Connection mockConn = createMock(Connection.class);
        PreparedStatement mockPst = createMock(PreparedStatement.class);

        expect(mockConn.prepareStatement(anyString())).andReturn(mockPst);
        mockPst.setNull(1, Types.VARCHAR);
        expectLastCall();
        mockPst.setObject(eq(2), anyObject());
        expectLastCall();
        expect(mockPst.executeUpdate()).andReturn(1);
        mockConn.commit();
        expectLastCall();
        mockPst.close();
        expectLastCall();
        replay(mockConn, mockPst);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(mockConn);
        dao.setErrorMessage(UUID.randomUUID(), null);

        verify(mockConn, mockPst);
    }

    @Test
    public void testSetErrorMessageValue_usesSetString() throws SQLException {
        Connection mockConn = createMock(Connection.class);
        PreparedStatement mockPst = createMock(PreparedStatement.class);

        expect(mockConn.prepareStatement(anyString())).andReturn(mockPst);
        mockPst.setString(eq(1), eq("some error"));
        expectLastCall();
        mockPst.setObject(eq(2), anyObject());
        expectLastCall();
        expect(mockPst.executeUpdate()).andReturn(1);
        mockConn.commit();
        expectLastCall();
        mockPst.close();
        expectLastCall();
        replay(mockConn, mockPst);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(mockConn);
        dao.setErrorMessage(UUID.randomUUID(), "some error");

        verify(mockConn, mockPst);
    }

    @Test
    public void testSetErrorMessageTruncation() throws SQLException {
        String longMsg = "x".repeat(2001);
        String expectedTruncated = "x".repeat(1996) + "...";

        Connection mockConn = createMock(Connection.class);
        PreparedStatement mockPst = createMock(PreparedStatement.class);

        expect(mockConn.prepareStatement(anyString())).andReturn(mockPst);
        mockPst.setString(eq(1), eq(expectedTruncated));
        expectLastCall();
        mockPst.setObject(eq(2), anyObject());
        expectLastCall();
        expect(mockPst.executeUpdate()).andReturn(1);
        mockConn.commit();
        expectLastCall();
        mockPst.close();
        expectLastCall();
        replay(mockConn, mockPst);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(mockConn);
        dao.setErrorMessage(UUID.randomUUID(), longMsg);

        verify(mockConn, mockPst);
    }

    // ---- requestDOI: final-visibility -> access-key-provisioning behavior --------------------------
    // Partial mock of PostgresNetworkDAO so the real requestDOI orchestration runs against mocked
    // collaborators; whether enableNetworkAccessKey / updateNetworkVisibility are invoked is the assertion
    // (an unexpected call to a mocked-but-not-expected method fails the mock).

    private static PostgresNetworkDAO requestDoiPartialMock(Connection conn) {
        return createMockBuilder(PostgresNetworkDAO.class)
                .withConstructor(Connection.class).withArgs(conn)
                .addMockedMethod("setFlag")
                .addMockedMethod("setDOI")
                .addMockedMethod("getNetworkVisibility")
                .addMockedMethod("updateNetworkVisibility")
                .addMockedMethod("setIndexLevel")
                .addMockedMethod("enableNetworkAccessKey")
                .createMock();
    }

    /** Certified -> network made PUBLIC, NO access key provisioned (returns null). */
    @Test
    public void testRequestDOICertifiedMakesPublicNoKey() throws Exception {
        Connection conn = createMock(Connection.class);
        PostgresNetworkDAO dao = requestDoiPartialMock(conn);
        UUID net = UUID.randomUUID();

        dao.setFlag(net, "readonly", true); expectLastCall();
        dao.setDOI(net, PostgresNetworkDAO.PENDING); expectLastCall();
        dao.setFlag(net, "certified", true); expectLastCall();
        dao.updateNetworkVisibility(net, VisibilityType.PUBLIC, true); expectLastCall();
        dao.setIndexLevel(net, NetworkIndexLevel.ALL); expectLastCall();
        // enableNetworkAccessKey / getNetworkVisibility must NOT be called.
        replay(dao);

        assertNull(dao.requestDOI(net, true));
        verify(dao);
    }

    /** Non-certified PRIVATE -> a network-scoped access key is provisioned (returned). */
    @Test
    public void testRequestDOIPrivateProvisionsOwnKey() throws Exception {
        Connection conn = createMock(Connection.class);
        PostgresNetworkDAO dao = requestDoiPartialMock(conn);
        UUID net = UUID.randomUUID();

        dao.setFlag(net, "readonly", true); expectLastCall();
        dao.setDOI(net, PostgresNetworkDAO.PENDING); expectLastCall();
        dao.setFlag(net, "certified", false); expectLastCall();
        expect(dao.getNetworkVisibility(net)).andReturn(VisibilityType.PRIVATE);
        expect(dao.enableNetworkAccessKey(net)).andReturn("thekey");
        // updateNetworkVisibility / setIndexLevel must NOT be called.
        replay(dao);

        assertEquals("thekey", dao.requestDOI(net, false));
        verify(dao);
    }

    /** Non-certified PUBLIC -> no access key provisioned (returns null). */
    @Test
    public void testRequestDOIPublicNoKey() throws Exception {
        Connection conn = createMock(Connection.class);
        PostgresNetworkDAO dao = requestDoiPartialMock(conn);
        UUID net = UUID.randomUUID();

        dao.setFlag(net, "readonly", true); expectLastCall();
        dao.setDOI(net, PostgresNetworkDAO.PENDING); expectLastCall();
        dao.setFlag(net, "certified", false); expectLastCall();
        expect(dao.getNetworkVisibility(net)).andReturn(VisibilityType.PUBLIC);
        // enableNetworkAccessKey must NOT be called.
        replay(dao);

        assertNull(dao.requestDOI(net, false));
        verify(dao);
    }

    // ---- getNetworkAccessKey: null edge case (the condition that trips the mint-time 400 guard) -----

    /** access_key_is_on = false -> returns null even though a key string is stored. */
    @Test
    public void testGetNetworkAccessKeyNullWhenKeyOff() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);

        expect(conn.prepareStatement(anyString())).andReturn(pst);
        pst.setObject(anyInt(), anyObject()); expectLastCall();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(true);
        expect(rs.getString(1)).andReturn("somekey");
        expect(rs.getBoolean(2)).andReturn(false);
        rs.close(); expectLastCall();
        pst.close(); expectLastCall();
        replay(conn, pst, rs);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        assertNull(dao.getNetworkAccessKey(UUID.randomUUID()));
        verify(conn, pst, rs);
    }

    /** Positive control: access_key_is_on = true -> returns the stored key. */
    @Test
    public void testGetNetworkAccessKeyReturnsKeyWhenOn() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);

        expect(conn.prepareStatement(anyString())).andReturn(pst);
        pst.setObject(anyInt(), anyObject()); expectLastCall();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(true);
        expect(rs.getString(1)).andReturn("somekey");
        expect(rs.getBoolean(2)).andReturn(true);
        rs.close(); expectLastCall();
        pst.close(); expectLastCall();
        replay(conn, pst, rs);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        assertEquals("somekey", dao.getNetworkAccessKey(UUID.randomUUID()));
        verify(conn, pst, rs);
    }

    // ---- PR #139: batch-summary id lists must be validated before any SQL is built (no injection) ----
    // The Connection mock is put in replay mode with NO prepareStatement expectation, so if a malformed
    // id string ever reached SQL construction the call would fail; instead it must be rejected with 400.

    @Test(expected = BadRequestException.class)
    public void testGetNetworkSummariesRejectsMalformedIdBeforeSql() throws Exception {
        Connection conn = createMock(Connection.class);
        replay(conn); // no SQL expected
        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        dao.getNetworkSummariesByIdStrList(List.of("x') OR 1=1 --"), UUID.randomUUID(), null);
    }

    @Test(expected = BadRequestException.class)
    public void testGetNetworkV3SummariesRejectsMalformedIdBeforeSql() throws Exception {
        Connection conn = createMock(Connection.class);
        replay(conn); // no SQL expected
        PostgresNetworkDAO dao = new PostgresNetworkDAO(conn);
        dao.getNetworkV3SummariesByIdStrList(List.of("not-a-uuid"), UUID.randomUUID(), null, null);
    }


    // ── the folder is locked and checked in the transaction that writes into it (issue #235) ────
    //
    // A route authorizes the destination folder before it starts, on another connection. The folder
    // can be trashed before the parent is written, and its row is still there, so the write would
    // leave a live network inside a deleted folder. lockFolderIfWritable locks the live folder row
    // and checks the permission again, in the transaction that is about to write.

    private static final UUID DEST = UUID.fromString("77777777-7777-7777-7777-777777777777");

    /**
     * A connection whose first query — the lock on the folder row — finds a live row or does not.
     * Every statement prepared on it is captured, in order.
     */
    private static Connection placingInto(boolean folderIsLive, Capture<String> sql) throws SQLException {
        ResultSet rs = createNiceMock(ResultSet.class);
        expect(rs.next()).andReturn(folderIsLive);
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        expect(pst.executeQuery()).andReturn(rs);
        replay(rs, pst);

        Connection conn = createMock(Connection.class);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst).anyTimes();
        replay(conn);
        return conn;
    }

    @Test
    public void testATrashedFolderIsNotWritableAndItsPermissionIsNotLookedUp() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        // Strict and with no expectations: with no live folder there is no permission to look up.
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        replay(resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(placingInto(false, sql));
        dao.setPermissionResolver(resolver);

        assertFalse(dao.lockFolderIfWritable(DEST, VIEWER));
        verify(resolver);
    }

    /**
     * The lock is what makes the check hold until the commit: it has to be taken on a live row only,
     * and in a mode a folder delete has to wait for.
     */
    @Test
    public void testTheLiveFolderRowIsLockedInAModeADeleteWaitsFor() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveFolderPermission(DEST, VIEWER)).andReturn(Permissions.WRITE);
        replay(resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(placingInto(true, sql));
        dao.setPermissionResolver(resolver);

        assertTrue(dao.lockFolderIfWritable(DEST, VIEWER));

        assertEquals("the lock is the only statement", 1, sql.getValues().size());
        String lock = sql.getValues().get(0).toLowerCase();
        assertTrue("the folder row must be locked: " + lock, lock.contains("from folder"));
        assertTrue("only a live folder may be locked: " + lock, lock.contains("is_deleted = false"));
        assertTrue("the lock must be one a delete waits for: " + lock, lock.endsWith("for share"));
        verify(resolver);
    }

    /** The folder being live is not enough; the caller's access can have been withdrawn as well. */
    @Test
    public void testALiveFolderTheCallerCanOnlyReadIsNotWritable() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveFolderPermission(DEST, VIEWER)).andReturn(Permissions.READ);
        replay(resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(placingInto(true, sql));
        dao.setPermissionResolver(resolver);

        assertFalse(dao.lockFolderIfWritable(DEST, VIEWER));
        verify(resolver);
    }

    /** The top level is the caller's own account: nothing to lock and nothing to look up. */
    @Test
    public void testTheTopLevelIsWritableWithoutALockOrALookup() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        replay(resolver);

        PostgresNetworkDAO dao = new PostgresNetworkDAO(placingInto(true, sql));
        dao.setPermissionResolver(resolver);

        assertTrue(dao.lockFolderIfWritable(null, VIEWER));
        assertFalse("nothing should be prepared", sql.hasCaptured());
        verify(resolver);
    }

    // ── transferNetwork: one network changes hands in the DAO's own transaction (issue #236) ────
    //
    // The transfer route used to call grantPrivilegeToUser, which commits, then setNetworkFolder, and
    // then a ShortcutDAO on another connection. FakeJdbc executes no SQL: these tests show which
    // statements are issued, in what order and on which connection, and that none of them is a
    // commit. That they do the right thing in PostgreSQL is covered by
    // docker/test/groups/40-permissions.sh.

    private static final UUID OLD_OWNER = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID NEW_OWNER = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final UUID NEW_SHORTCUT = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
    private static final String TRANSFER_UPDATE = "RETURNING name, visibility, show_in_homepage";

    private static User newOwner() {
        User user = new User();
        user.setExternalId(NEW_OWNER);
        user.setUserName("bob");
        return user;
    }

    @Test
    public void testTransferNetworkWritesOwnerFolderPermissionsAndShortcutOnOneConnectionWithoutCommitting()
            throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows(TRANSFER_UPDATE, FakeJdbc.row("Handed over", "PUBLIC", true));

        TransferredNetwork done = new PostgresNetworkDAO(jdbc.connection())
                .transferNetwork(NET, OLD_OWNER, newOwner(), NEW_SHORTCUT, DEST);

        assertEquals(VisibilityType.PUBLIC, done.networkVisibility());
        assertEquals(VisibilityType.PRIVATE, done.shortcutVisibility());
        assertEquals("the caller commits, once for the whole request", 0, jdbc.commits());

        List<FakeJdbc.Issued> issued = jdbc.issued();
        assertEquals(4, issued.size());

        // The owner and the folder are one statement, so there is no commit to fall between them.
        FakeJdbc.Issued update = issued.get(0);
        assertTrue(update.sql(), update.sql().startsWith(
                "UPDATE network SET owneruuid = ?, owner = ?, iscomplete = false, parent = NULL WHERE"));
        assertTrue("ownership and not-in-the-trash must be conditions of the write: " + update.sql(),
                update.contains("\"UUID\" = ? AND owneruuid = ? AND is_deleted = false"));
        assertEquals(NEW_OWNER, update.binds().get(1));
        assertEquals("bob", update.binds().get(2));
        assertEquals(NET, update.binds().get(3));
        assertEquals(OLD_OWNER, update.binds().get(4));

        FakeJdbc.Issued dropGrant = issued.get(1);
        assertTrue(dropGrant.sql(), dropGrant.sql().startsWith(
                "DELETE FROM user_network_membership WHERE user_id = ? AND network_id = ?"));
        assertEquals("the new owner's earlier grant", NEW_OWNER, dropGrant.binds().get(1));
        assertEquals(NET, dropGrant.binds().get(2));

        FakeJdbc.Issued keepWrite = issued.get(2);
        assertTrue(keepWrite.sql(), keepWrite.contains("INSERT INTO user_network_membership", "'WRITE'"));
        assertEquals("the old owner keeps WRITE", OLD_OWNER, keepWrite.binds().get(1));
        assertEquals(NET, keepWrite.binds().get(2));
        assertEquals("with the network's showcase flag, as grantPrivilegeToUser writes it", true,
                keepWrite.binds().get(3));

        // On the same connection as the three statements before it.
        FakeJdbc.Issued shortcut = issued.get(3);
        assertTrue(shortcut.sql(), shortcut.sql().startsWith("insert into shortcut"));
        assertEquals(NEW_SHORTCUT, shortcut.binds().get(1));
        assertEquals("named after the network", "Handed over", shortcut.binds().get(4));
        assertEquals("NETWORK", shortcut.binds().get(5));
        assertEquals(NET, shortcut.binds().get(6));
        assertEquals("it belongs to the old owner", OLD_OWNER, shortcut.binds().get(7));
        assertEquals("in the folder the caller locked", DEST, shortcut.binds().get(8));
    }

    @Test
    public void testTransferNetworkWithNoFolderForTheShortcutWritesItAtTheTopLevel() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows(TRANSFER_UPDATE, FakeJdbc.row("Handed over", "PRIVATE", false));

        new PostgresNetworkDAO(jdbc.connection()).transferNetwork(NET, OLD_OWNER, newOwner(), NEW_SHORTCUT, null);

        FakeJdbc.Issued shortcut = jdbc.issued("insert into shortcut").get(0);
        assertTrue("the parent must be bound, as NULL", shortcut.binds().containsKey(8));
        assertNull(shortcut.binds().get(8));
    }

    /**
     * One answer for an id that is not in use, a network in the trash and a network that belongs to
     * someone else: the update matches no row. Nothing else is written, so a caller that stops there
     * has nothing of this network to undo.
     */
    @Test
    public void testTransferNetworkReturnsNullAndWritesNothingElseWhenTheCallerOwnsNoSuchLiveNetwork()
            throws Exception {
        FakeJdbc jdbc = new FakeJdbc();

        assertNull(new PostgresNetworkDAO(jdbc.connection())
                .transferNetwork(NET, OLD_OWNER, newOwner(), NEW_SHORTCUT, DEST));

        assertEquals(1, jdbc.issued().size());
        assertTrue(jdbc.issued().get(0).sql().startsWith("UPDATE network SET owneruuid"));
    }

    /**
     * Null is the answer for "not transferred", so a row without a visibility must not come back as
     * one. It fails before the commit; the old route read the visibility after its commit.
     */
    @Test
    public void testTransferNetworkFailsWhenTheNetworkHasNoVisibility() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows(TRANSFER_UPDATE, FakeJdbc.row("Handed over", null, false));

        assertThrows(SQLException.class, () -> new PostgresNetworkDAO(jdbc.connection())
                .transferNetwork(NET, OLD_OWNER, newOwner(), NEW_SHORTCUT, DEST));
        assertEquals(0, jdbc.commits());
    }

    // ── what a transfer does on the same connection besides the networks (review of issue #236) ──

    /**
     * The new owner's account is checked and locked in the transfer's own transaction. A look-up on
     * another connection is an answer at one moment, and the account could be deleted while the
     * transfer waits for a folder. FOR KEY SHARE conflicts with the FOR UPDATE that deleting an
     * account takes first (TestUserDAO), and with nothing an ordinary update of the row takes.
     */
    @Test
    public void testLockLiveUserLocksTheLiveAccountRowAndReturnsItsName() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows("FROM ndex_user", FakeJdbc.row("bob"));

        assertEquals("bob", new PostgresNetworkDAO(jdbc.connection()).lockLiveUser(NEW_OWNER));

        assertEquals(1, jdbc.issued().size());
        FakeJdbc.Issued lock = jdbc.issued().get(0);
        assertEquals("SELECT user_name FROM ndex_user WHERE \"UUID\" = ? AND is_deleted = false FOR KEY SHARE",
                lock.sql());
        assertEquals(NEW_OWNER, lock.binds().get(1));
    }

    @Test
    public void testLockLiveUserAnswersNullForAnIdThatIsNotALiveAccount() throws Exception {
        assertNull(new PostgresNetworkDAO(new FakeJdbc().connection()).lockLiveUser(NEW_OWNER));
    }

    /**
     * A task is stored on the DAO's connection and not committed, so that it is committed with the
     * change it follows or not at all. Stored through a TaskDAO it would be a second transaction.
     */
    @Test
    public void testStoreTaskInsertsTheTaskOnTheDaosConnectionAndCommitsNothing() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        Task task = new Task();
        task.setExternalId(NEW_SHORTCUT);
        task.setTaskType(TaskType.SYS_SOLR_REBUILD_NETWORK_INDEX);
        task.setStatus(Status.QUEUED);
        task.setResource(NET.toString());

        new PostgresNetworkDAO(jdbc.connection()).storeTask(task);

        assertEquals(1, jdbc.issued().size());
        FakeJdbc.Issued insert = jdbc.issued().get(0);
        assertTrue(insert.sql(), insert.sql().startsWith("insert into task"));
        assertEquals(NEW_SHORTCUT, insert.binds().get(1));
        assertEquals("QUEUED", insert.binds().get(4));
        assertEquals(NET.toString(), insert.binds().get(15));
        assertEquals("the caller commits", 0, jdbc.commits());
    }

    // ── certified must stay in the shared-listing projection ──────────────────
    //
    // The listing reads isCertified with a plain rs.getBoolean, so a column dropped from the select
    // list degrades silently to "not certified" for every shared network rather than failing. The
    // method has no other unit coverage, and its mapper was rewritten from positional indices to
    // column labels — which makes the select list load-bearing in a way it was not before. It does
    // not touch the permission resolver, so a bare mock Connection and one captured statement is the
    // whole setup.
    //
    // The "shared with me" listing had the same guard here. It is now one statement over folders and
    // networks in PostgresFolderDAO.listSharedItems, and TestPostgresFolderDAO carries the guard.

    @Test
    public void testListNetworksSharedBySpecificUserSqlSelectsCertified() throws Exception {
        Connection conn = createMock(Connection.class);
        Capture<String> sql = newCapture();
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        ResultSet rs = createNiceMock(ResultSet.class);
        expect(rs.next()).andReturn(false).anyTimes();
        expect(pst.executeQuery()).andReturn(rs).anyTimes();
        replay(pst, rs);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        replay(conn);

        new PostgresNetworkDAO(conn).listNetworksSharedBySpecificUser(VIEWER, NET, false);

        assertTrue("another user's home listing must select certified",
                sql.getValue().contains("certified"));
        assertTrue("another user's home listing must select ndexdoi",
                sql.getValue().contains("ndexdoi"));
    }

    /**
     * The v3 delete moves a network to the trash; it does not modify it. When it was trashed goes in
     * trashed_at, and modification_time is left as it was, so a network restored from the trash still
     * says when its content last changed.
     */
    @Test
    public void testSoftDeleteRecordsTheTrashTimeAndLeavesModificationTimeAlone() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();

        new PostgresNetworkDAO(jdbc.connection()).deleteNetworkLogical(NET, VIEWER);

        assertEquals(1, jdbc.issued().size());
        FakeJdbc.Issued delete = jdbc.issued().get(0);
        assertTrue(delete.sql(), delete.contains(
                "UPDATE network SET is_deleted = true, show_in_trash = true, trashed_at = ? WHERE \"UUID\" = ?"));
        assertFalse(delete.sql(), delete.contains("modification_time"));
        assertTrue(delete.binds().get(1) instanceof java.sql.Timestamp);
        assertEquals(NET, delete.binds().get(2));
    }

    @Test
    public void testMyAccountListAndCountLeaveOutTrashedSharedNetworks() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows("select count(*)", FakeJdbc.row(0));
        PostgresNetworkDAO dao = new PostgresNetworkDAO(jdbc.connection());

        dao.getNetworkSummariesForMyAccountPage(VIEWER, 0, 10);
        dao.getNumNetworksForMyAccountPage(VIEWER);

        List<FakeJdbc.Issued> queries = jdbc.issued("user_network_membership un");
        assertEquals(2, queries.size());
        for (FakeJdbc.Issued q : queries) {
            String sharedArm = q.sql().substring(q.sql().indexOf(" union "));
            assertTrue(sharedArm, sharedArm.contains("is_deleted = false"));
        }
    }
}
