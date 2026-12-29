package org.ndexbio.common.models.dao.postgresql;

import static org.easymock.EasyMock.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.easymock.Capture;
import org.easymock.CaptureType;
import org.junit.Test;
import org.ndexbio.common.models.dao.AccessKeyResolver;
import org.ndexbio.common.models.dao.DeletedFileIds;
import org.ndexbio.model.object.FileCount;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.ForbiddenOperationException;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.network.VisibilityType;

public class TestPostgresFolderDAO {

    private static final UUID FOLDER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID SUBFOLDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID NETWORK = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID SHORTCUT = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID USER = UUID.fromString("55555555-5555-5555-5555-555555555555");

    @Test
    public void testAccessKeyIsValidDelegatesToResolver() throws SQLException {
        Connection mockConn = createMock(Connection.class);
        AccessKeyResolver resolver = createMock(AccessKeyResolver.class);
        UUID folder = UUID.randomUUID();
        expect(resolver.isFolderKeyValid(folder, "k")).andReturn(true);
        expect(resolver.isFolderKeyValid(folder, "bad")).andReturn(false);
        replay(mockConn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(mockConn);
        dao.setAccessKeyResolver(resolver);
        assertTrue(dao.accessKeyIsValid(folder, "k"));
        assertFalse(dao.accessKeyIsValid(folder, "bad"));

        verify(resolver);
    }

    @Test
    public void testGetRootChildCountsOfUserQueriesEachRootTable() throws SQLException {
        UUID ownerId = UUID.randomUUID();

        Connection conn = createMock(Connection.class);
        PreparedStatement folderStmt = createMock(PreparedStatement.class);
        PreparedStatement networkStmt = createMock(PreparedStatement.class);
        PreparedStatement shortcutStmt = createMock(PreparedStatement.class);
        ResultSet folderRs = createMock(ResultSet.class);
        ResultSet networkRs = createMock(ResultSet.class);
        ResultSet shortcutRs = createMock(ResultSet.class);

        expect(conn.prepareStatement("SELECT COUNT(*) FROM folder WHERE owneruuid=? AND parent IS NULL AND is_deleted=false"))
                .andReturn(folderStmt);
        folderStmt.setObject(1, ownerId);
        expectLastCall();
        expect(folderStmt.executeQuery()).andReturn(folderRs);
        expect(folderRs.next()).andReturn(true);
        expect(folderRs.getLong(1)).andReturn(2L);
        folderRs.close();
        expectLastCall();
        folderStmt.close();
        expectLastCall();

        expect(conn.prepareStatement("SELECT COUNT(*) FROM network WHERE owneruuid=? AND parent IS NULL AND is_deleted=false"))
                .andReturn(networkStmt);
        networkStmt.setObject(1, ownerId);
        expectLastCall();
        expect(networkStmt.executeQuery()).andReturn(networkRs);
        expect(networkRs.next()).andReturn(true);
        expect(networkRs.getLong(1)).andReturn(3L);
        networkRs.close();
        expectLastCall();
        networkStmt.close();
        expectLastCall();

        expect(conn.prepareStatement("SELECT COUNT(*) FROM shortcut WHERE owneruuid=? AND parent IS NULL AND is_deleted=false"))
                .andReturn(shortcutStmt);
        shortcutStmt.setObject(1, ownerId);
        expectLastCall();
        expect(shortcutStmt.executeQuery()).andReturn(shortcutRs);
        expect(shortcutRs.next()).andReturn(true);
        expect(shortcutRs.getLong(1)).andReturn(4L);
        shortcutRs.close();
        expectLastCall();
        shortcutStmt.close();
        expectLastCall();

        replay(conn, folderStmt, networkStmt, shortcutStmt, folderRs, networkRs, shortcutRs);

        FileCount counts = new PostgresFolderDAO(conn).getRootChildCountsOfUser(ownerId);

        assertEquals(2L, counts.getFolder());
        assertEquals(3L, counts.getNetwork());
        assertEquals(4L, counts.getShortcut());
        verify(conn, folderStmt, networkStmt, shortcutStmt, folderRs, networkRs, shortcutRs);
    }

    // ── read authorization goes through the injected resolver (issue #165) ────
    //
    // The predicate is built by the resolver and embedded in the query, so these tests assert both that
    // the resolver is consulted with the right arguments and that its output actually reaches the SQL.
    // A sentinel fragment is used rather than matching real SQL keywords, so the assertion cannot pass
    // by coincidence if the DAO were to fall back to a hand-built predicate.

    private static final String FRAGMENT = "__RESOLVER_FRAGMENT__";

    /** Drives isReadable with a mock resolver; returns the SQL the DAO actually executed. */
    private String runIsReadable(boolean dbVerdict, boolean expectedResult, UUID viewer) throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        Set<UUID> granted = Collections.singleton(FOLDER);
        // READ, not WRITE: a read check must not narrow to write-granted folders only.
        expect(resolver.grantedFolderIds(viewer, Permissions.READ)).andReturn(granted);
        expect(resolver.readableConditionSql(FileType.FOLDER, "f", viewer, granted)).andReturn(FRAGMENT);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        pst.setObject(1, FOLDER);
        expectLastCall();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(true);
        expect(rs.getBoolean(1)).andReturn(dbVerdict);
        rs.close();
        expectLastCall();
        pst.close();
        expectLastCall();
        replay(conn, pst, rs, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        assertEquals(expectedResult, dao.isReadable(FOLDER, viewer));

        verify(conn, pst, rs, resolver);
        return sql.getValue();
    }

    /**
     * The all-folders scope must keep emitting exactly the statement it always has. The predicate is
     * assembled from fragments, so a stray space would change the SQL text with nothing else to catch it.
     */
    @Test
    public void listFoldersOfUserIncludesNestedFoldersByDefault() throws SQLException {
        UUID ownerId = UUID.randomUUID();

        Connection conn = createMock(Connection.class);
        PreparedStatement stmt = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);

        expect(conn.prepareStatement("SELECT \"UUID\", name, parent, creation_time, modification_time, is_deleted, description, visibility "
                + " FROM folder "
                + " WHERE owneruuid=? AND is_deleted=false "
                + " ORDER BY name "
                + " LIMIT ?")).andReturn(stmt);
        stmt.setObject(1, ownerId);
        expectLastCall();
        stmt.setInt(2, 25);
        expectLastCall();
        expect(stmt.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(false);
        rs.close();
        expectLastCall();
        stmt.close();
        expectLastCall();

        replay(conn, stmt, rs);

        // The 2-arg form is what the MCP get_folder list mode calls -- its sole caller since issue #163
        // removed GET /v3/files/folders. It must stay on the all-folders scope.
        assertTrue(new PostgresFolderDAO(conn).listFoldersOfUser(ownerId, 25).isEmpty());

        verify(conn, stmt, rs);
    }

    // ── compact folder listings carry creationTime in attributes (issue #163) ──
    //
    // The removed GET /v3/files/folders returned creation_time on every folder. FileItemSummary has no
    // creationTime field in any released ndex-object-model, so the folder listing that replaces that
    // endpoint carries it inside the existing attributes map. Only the compact view selects it.

    @Test
    public void compactFolderListingPutsCreationTimeInAttributes() throws SQLException {
        UUID ownerId = UUID.randomUUID();
        Timestamp created = Timestamp.valueOf("2026-01-02 03:04:05");

        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);

        Capture<String> sql = Capture.newInstance(CaptureType.ALL);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst).anyTimes();
        pst.setObject(anyInt(), anyObject());
        expectLastCall().anyTimes();
        pst.setString(anyInt(), anyString());   // the shortcut arm binds target_type
        expectLastCall().anyTimes();
        pst.setInt(anyInt(), anyInt());
        expectLastCall().anyTimes();
        expect(pst.executeQuery()).andReturn(rs).anyTimes();

        // One folder row, then nothing for the network and shortcut arms.
        expect(rs.next()).andReturn(true).once();
        expect(rs.getObject("UUID")).andReturn(FOLDER).anyTimes();
        expect(rs.getString("name")).andReturn("Wnt").anyTimes();
        expect(rs.getTimestamp("modification_time")).andReturn(created).anyTimes();
        expect(rs.getString("updated_by")).andReturn("me").anyTimes();
        expect(rs.getString("description")).andReturn("a folder").anyTimes();
        expect(rs.getString("visibility")).andReturn("PUBLIC").anyTimes();
        expect(rs.getTimestamp("creation_time")).andReturn(created).anyTimes();
        expect(rs.getObject("owner_id")).andReturn(ownerId).anyTimes();
        expect(rs.getString("owner_name")).andReturn("me").anyTimes();
        expect(rs.getBoolean("is_shared")).andReturn(false).anyTimes();
        expect(rs.next()).andReturn(false).anyTimes();
        rs.close();
        expectLastCall().anyTimes();
        pst.close();
        expectLastCall().anyTimes();

        replay(conn, pst, rs);

        List<FileItemSummary> items = new PostgresFolderDAO(conn)
                .listRootItemsOfUser(ownerId, true, FileType.FOLDER, 0, -1);

        assertEquals(1, items.size());
        assertTrue("the compact folder SELECT must ask for creation_time",
                sql.getValues().stream().anyMatch(q -> q.contains("f.creation_time")));
        assertEquals("creationTime must ride in attributes",
                created, items.get(0).getAttributes().get("creationTime"));
        assertEquals("a folder", items.get(0).getAttributes().get("description"));
    }

    @Test
    public void listFoldersOfUserRestrictsToHomeRootWhenNestedExcluded() throws SQLException {
        UUID ownerId = UUID.randomUUID();

        Connection conn = createMock(Connection.class);
        PreparedStatement stmt = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);

        // parent IS NULL is the same home-root definition getRootChildCountsOfUser counts with, so
        // /v2/user/{id}/networksets and its networkSetCount cannot disagree.
        expect(conn.prepareStatement("SELECT \"UUID\", name, parent, creation_time, modification_time, is_deleted, description, visibility "
                + " FROM folder "
                + " WHERE owneruuid=? AND parent IS NULL AND is_deleted=false "
                + " ORDER BY name "
                + " LIMIT ?")).andReturn(stmt);
        stmt.setObject(1, ownerId);
        expectLastCall();
        stmt.setInt(2, 25);
        expectLastCall();
        expect(stmt.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(false);
        rs.close();
        expectLastCall();
        stmt.close();
        expectLastCall();

        replay(conn, stmt, rs);

        assertTrue(new PostgresFolderDAO(conn).listFoldersOfUser(ownerId, 25, false).isEmpty());

        verify(conn, stmt, rs);
    }

    @Test
    public void testIsReadableEmbedsResolverPredicateAndReturnsGranted() throws Exception {
        String sql = runIsReadable(true, true, USER);
        assertTrue("the resolver's predicate must be the one evaluated", sql.contains(FRAGMENT));
    }

    @Test
    public void testIsReadableReturnsDeniedWhenPredicateEvaluatesFalse() throws Exception {
        runIsReadable(false, false, USER);
    }

    /** Anonymous callers are resolved the same way; the DAO does not branch on a null user itself. */
    @Test
    public void testIsReadableDelegatesForAnonymousCaller() throws Exception {
        String sql = runIsReadable(false, false, null);
        assertTrue(sql.contains(FRAGMENT));
    }

    @Test
    public void testIsReadableThrowsNotFoundWhenFolderRowAbsent() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        expect(resolver.grantedFolderIds(USER, Permissions.READ)).andReturn(Collections.<UUID>emptySet());
        expect(resolver.readableConditionSql(eq(FileType.FOLDER), eq("f"), eq(USER), anyObject()))
                .andReturn(FRAGMENT);
        expect(conn.prepareStatement(anyString())).andReturn(pst);
        pst.setObject(anyInt(), anyObject());
        expectLastCall().anyTimes();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(false);   // folder row missing
        rs.close();
        expectLastCall();
        pst.close();
        expectLastCall();
        replay(conn, pst, rs, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        assertThrows(ObjectNotFoundException.class, () -> dao.isReadable(FOLDER, USER));
    }

    // ── getEffectivePermission is a passthrough, including the null case ──────

    @Test
    public void testGetEffectivePermissionPassesResolverResultThrough() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveFolderPermission(FOLDER, USER)).andReturn(Permissions.WRITE);
        expect(resolver.effectiveFolderPermission(SUBFOLDER, USER)).andReturn(Permissions.READ);
        expect(resolver.effectiveFolderPermission(NETWORK, USER)).andReturn(null);
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);

        assertEquals(Permissions.WRITE, dao.getEffectivePermission(FOLDER, USER));
        assertEquals(Permissions.READ, dao.getEffectivePermission(SUBFOLDER, USER));
        assertEquals(null, dao.getEffectivePermission(NETWORK, USER));
        verify(resolver);
    }

    // ── permission writes touch this folder only (issue #165) ─────────────────
    //
    // Permissions used to be copied down: a grant enumerated every descendant folder and wrote a
    // folder_permission row for each, plus a user_network_membership row for every network beneath.
    // Inheritance is now resolved at read time, so exactly one row is written.
    //
    // The Connection is a strict mock allowing exactly ONE prepareStatement. That is what proves the
    // copy-down is gone: a descendant enumeration or a membership write would be a second statement and
    // would fail the mock as an unexpected call.

    @Test
    public void testSetFolderPermissionWritesOneRowForThisFolderOnly() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);   // exactly one statement
        pst.setObject(1, FOLDER);
        expectLastCall();
        pst.setObject(2, USER);
        expectLastCall();
        pst.setString(3, Permissions.WRITE.toString());
        expectLastCall();
        expect(pst.executeUpdate()).andReturn(1);
        pst.close();
        expectLastCall();
        replay(conn, pst);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setFolderPermission(FOLDER, USER, Permissions.WRITE);

        String s = sql.getValue();
        assertTrue("writes the folder's own grant", s.contains("INSERT INTO folder_permission"));
        assertFalse("must not write per-network membership rows", s.contains("user_network_membership"));
        assertFalse("must not enumerate descendants", s.toLowerCase().contains("recursive"));
        verify(conn, pst);
    }

    /**
     * Revocation deletes this folder's row and nothing else.
     *
     * <p>The old cascade also deleted {@code user_network_membership} rows for every network beneath the
     * folder — including grants a user held directly, issued through the network sharing endpoints and
     * unrelated to the folder. Un-sharing a folder therefore silently un-shared those networks, with no
     * record of which rows were collateral.</p>
     */
    @Test
    public void testRemoveFolderPermissionDeletesOneRowAndSparesDirectNetworkGrants() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);   // exactly one statement
        pst.setObject(1, FOLDER);
        expectLastCall();
        pst.setObject(2, USER);
        expectLastCall();
        expect(pst.executeUpdate()).andReturn(1);
        pst.close();
        expectLastCall();
        replay(conn, pst);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.removeFolderPermission(FOLDER, USER);

        String s = sql.getValue();
        assertTrue(s.contains("DELETE FROM folder_permission"));
        assertTrue("scoped to one folder and one user",
                s.contains("folder_id = ?") && s.contains("user_id = ?"));
        assertFalse("must not touch direct per-network grants", s.contains("user_network_membership"));
        verify(conn, pst);
    }

    // ── is_shared reflects effective sharing, not just direct rows ────────────

    /**
     * An object shared only by inheritance from an ancestor folder must still report as shared, otherwise
     * its owner gets no signal that it is exposed while collaborators can read and edit it.
     *
     * <p>Drives a real listing call with empty result sets and inspects the three generated queries.</p>
     */
    @Test
    public void testListingSqlComputesIsSharedFromAncestorChain() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        Set<UUID> granted = Collections.singleton(FOLDER);
        expect(resolver.grantedFolderIds(USER, Permissions.READ)).andReturn(granted);
        expect(resolver.readableConditionSql(FileType.FOLDER, "f", USER, granted)).andReturn("TRUE");
        expect(resolver.readableConditionSql(FileType.NETWORK, "n", USER, granted)).andReturn("TRUE");
        expect(resolver.readableConditionSql(FileType.SHORTCUT, "s", USER, granted)).andReturn("TRUE");

        // three child queries: folders, networks, shortcuts — all returning nothing
        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        for (int i = 0; i < 3; i++) {
            PreparedStatement pst = createNiceMock(PreparedStatement.class);
            ResultSet rs = createNiceMock(ResultSet.class);
            expect(rs.next()).andReturn(false).anyTimes();
            expect(pst.executeQuery()).andReturn(rs).anyTimes();
            replay(pst, rs);
            expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        }
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.listReadableItemsInFolder(FOLDER, false, null, USER);

        String folderSql = sql.getValues().get(0);
        String networkSql = sql.getValues().get(1);

        assertTrue("folder is_shared must walk the ancestor chain",
                folderSql.contains("is_shared") && folderSql.contains("RECURSIVE chain"));
        // A network can be shared either directly or by inheritance, so both arms must be present —
        // neither alone covers the other's case.
        assertTrue("network is_shared must keep the direct-membership arm",
                networkSql.contains("user_network_membership"));
        assertTrue("network is_shared must add the ancestor-chain arm",
                networkSql.contains("RECURSIVE chain"));
        verify(resolver);
    }

    // ── certified must stay in the listing projection ─────────────────────────
    //
    // isCertified is read with a plain rs.getBoolean, so a SQL NULL — or a column dropped from the
    // select list — both surface as false rather than as an error. Dropping it would therefore make
    // every network in every folder listing silently report "not certified", including networks that
    // really are certified and locked. No mapper test can catch that, because the mapper would still
    // be doing exactly what it was told; only the query shape reveals it.
    @Test
    public void testListingSqlSelectsCertified() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);

        Set<UUID> granted = Collections.singleton(FOLDER);
        expect(resolver.grantedFolderIds(USER, Permissions.READ)).andReturn(granted);
        expect(resolver.readableConditionSql(FileType.FOLDER, "f", USER, granted)).andReturn("TRUE");
        expect(resolver.readableConditionSql(FileType.NETWORK, "n", USER, granted)).andReturn("TRUE");
        expect(resolver.readableConditionSql(FileType.SHORTCUT, "s", USER, granted)).andReturn("TRUE");

        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        for (int i = 0; i < 3; i++) {
            PreparedStatement pst = createNiceMock(PreparedStatement.class);
            ResultSet rs = createNiceMock(ResultSet.class);
            expect(rs.next()).andReturn(false).anyTimes();
            expect(pst.executeQuery()).andReturn(rs).anyTimes();
            replay(pst, rs);
            expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        }
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.listReadableItemsInFolder(FOLDER, false, null, USER);

        // Order matches testListingSqlComputesIsSharedFromAncestorChain: folders, networks, shortcuts.
        String networkSql = sql.getValues().get(1);
        assertTrue("network listing must select certified, or every entry reports isCertified=false",
                networkSql.contains("certified"));
        assertTrue("network listing must keep selecting ndexdoi — isCertified is meaningless without it",
                networkSql.contains("ndexdoi"));
        verify(resolver);
    }

    // ── paging: the page is chosen in the database, not after the fact ───────
    //
    // The point of paging this listing is not payload size, it is that the detail queries evaluate a
    // correlated WITH RECURSIVE is_shared per row. A page therefore has to be selected by a query that
    // does none of that, or "pagination" just moves the same cost behind a subList.

    /** Stubs the three read predicates readClausesFor always builds, whatever the type filter is. */
    private static void expectReadClauses(FilePermissionResolver resolver, Set<UUID> granted) throws SQLException {
        expect(resolver.grantedFolderIds(USER, Permissions.READ)).andReturn(granted);
        expect(resolver.readableConditionSql(FileType.FOLDER, "f", USER, granted)).andReturn("F_READABLE");
        expect(resolver.readableConditionSql(FileType.NETWORK, "n", USER, granted)).andReturn("N_READABLE");
        expect(resolver.readableConditionSql(FileType.SHORTCUT, "s", USER, granted)).andReturn("S_READABLE");
    }

    /** A statement whose result set yields nothing. */
    private static PreparedStatement emptyStatement() throws SQLException {
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        ResultSet rs = createNiceMock(ResultSet.class);
        expect(rs.next()).andReturn(false).anyTimes();
        expect(pst.executeQuery()).andReturn(rs).anyTimes();
        replay(pst, rs);
        return pst;
    }

    @Test
    public void testPagedListingPicksThePageWithOneCheapOrderedKeyQuery() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expectReadClauses(resolver, Collections.singleton(FOLDER));

        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        expect(conn.prepareStatement(capture(sql))).andReturn(emptyStatement());
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        assertTrue(dao.listReadableItemsInFolder(FOLDER, false, null, USER, 40, 20).isEmpty());

        // A start past the last row must not cost a hydration round trip.
        assertEquals(1, sql.getValues().size());
        String keySql = sql.getValues().get(0);

        assertTrue("page must be ordered newest first, nulls last",
                keySql.contains("ORDER BY k.mtime DESC NULLS LAST"));
        // Without a tiebreaker, LIMIT/OFFSET over rows sharing a modification_time — a bulk import
        // stamps many rows from one now() — can repeat or skip rows between consecutive pages.
        assertTrue("the order must be total, not just by time", keySql.contains("k.id"));
        assertTrue("the window must be applied in the database", keySql.contains("LIMIT ? OFFSET ?"));
        assertTrue("all three child types compete for the page",
                keySql.contains("FROM folder f") && keySql.contains("FROM network n")
                        && keySql.contains("FROM shortcut s"));
        // The whole reason this query exists: it must not carry the detail projection.
        assertFalse("key query must not evaluate is_shared for rows outside the page",
                keySql.contains("RECURSIVE chain"));
        // The read predicates decide which rows the page is drawn from. On the hydration queries alone
        // they would come too late — LIMIT would already have counted rows the caller cannot see.
        assertTrue("key query must filter by what the caller may read",
                keySql.contains("F_READABLE") && keySql.contains("N_READABLE")
                        && keySql.contains("S_READABLE"));
        verify(conn, resolver);
    }

    // ── "shared with me": one ordered statement over folders and networks (issue #167) ──────────
    //
    // GET /v3/files/sharing/list used to run one query per type and append the results, which gave
    // the list no overall order and nothing to page over. These tests mock JDBC, so they pin the
    // statement's shape and its binds; that Postgres accepts the UNION and returns the right rows is
    // covered by the Docker integration suite.

    /** Expects the four user-id binds every shared listing makes: user and owner, once per arm. */
    private static void expectSharedListingUserBinds(PreparedStatement pst) throws SQLException {
        for (int i = 1; i <= 4; i++) {
            pst.setObject(i, USER);
            expectLastCall();
        }
    }

    /** A strict statement, so an unexpected bind fails the test, whose result set yields nothing. */
    private static PreparedStatement strictStatementWithNoRows() throws SQLException {
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createNiceMock(ResultSet.class);
        expect(rs.next()).andReturn(false).anyTimes();
        replay(rs);
        expect(pst.executeQuery()).andReturn(rs);
        pst.close();
        expectLastCall();
        return pst;
    }

    @Test
    public void testSharedListingIsOneOrderedStatementOverFoldersAndNetworks() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = strictStatementWithNoRows();
        expectSharedListingUserBinds(pst);
        replay(pst);

        Capture<String> sql = newCapture(CaptureType.ALL);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        replay(conn);

        assertTrue(new PostgresFolderDAO(conn).listSharedItems(USER, 0, -1).isEmpty());

        assertEquals("both types must come from one statement", 1, sql.getValues().size());
        String query = sql.getValue();
        assertTrue("folders and networks must compete for one order",
                query.contains("FROM folder_permission fp") && query.contains(" UNION ALL ")
                        && query.contains("FROM user_network_membership nm"));
        // The folder listing's order. Without the id, LIMIT/OFFSET over rows sharing a
        // modification_time can repeat or skip rows between consecutive pages.
        assertTrue("the order must be total and match the folder listing",
                query.endsWith("ORDER BY k.mtime DESC NULLS LAST, k.id, k.item_type"));
        assertFalse("an unbounded call must not carry a window",
                query.contains("LIMIT") || query.contains("OFFSET"));
        // The row set must stay what the two listings this replaced returned.
        assertTrue("only items someone else owns, and not deleted ones",
                query.contains("fp.user_id=? AND f.owneruuid<>? AND f.is_deleted=false")
                        && query.contains("nm.user_id=? AND n.owneruuid<>? AND n.is_deleted=false"));
        // isCertified is read with a plain getBoolean, so a column dropped from the select list would
        // degrade silently to "not certified" for every shared network rather than failing.
        assertTrue("shared-with-me listing must select certified", query.contains("n.certified"));
        assertTrue("shared-with-me listing must select ndexdoi — isCertified is meaningless without it",
                query.contains("n.ndexdoi"));
        verify(conn, pst);
    }

    @Test
    public void testSharedListingAppliesTheWindowInTheDatabase() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = strictStatementWithNoRows();
        expectSharedListingUserBinds(pst);
        // LIMIT before OFFSET: swapping these two binds would turn page 3 of 20 into 40 rows from 20.
        pst.setInt(5, 20);
        expectLastCall();
        pst.setInt(6, 40);
        expectLastCall();
        replay(pst);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        replay(conn);

        new PostgresFolderDAO(conn).listSharedItems(USER, 40, 20);

        assertTrue("the window must be applied after the ordering, in the database",
                sql.getValue().endsWith("ORDER BY k.mtime DESC NULLS LAST, k.id, k.item_type LIMIT ? OFFSET ?"));
        verify(conn, pst);
    }

    /** size <= 0 means "every row", but a start given with it still skips rows, as in the folder listing. */
    @Test
    public void testUnboundedSharedListingStillHonoursStart() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = strictStatementWithNoRows();
        expectSharedListingUserBinds(pst);
        pst.setInt(5, 7);
        expectLastCall();
        replay(pst);

        Capture<String> sql = newCapture();
        expect(conn.prepareStatement(capture(sql))).andReturn(pst);
        replay(conn);

        new PostgresFolderDAO(conn).listSharedItems(USER, 7, 0);

        assertTrue(sql.getValue().endsWith("k.item_type OFFSET ?"));
        assertFalse("no cap may be applied when size is non-positive", sql.getValue().contains("LIMIT"));
        verify(conn, pst);
    }

    /** A negative start is clamped rather than sent to Postgres, which rejects a negative OFFSET. */
    @Test
    public void testSharedListingClampsANegativeStart() throws Exception {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = strictStatementWithNoRows();
        expectSharedListingUserBinds(pst);
        pst.setInt(5, 10);
        expectLastCall();
        pst.setInt(6, 0);
        expectLastCall();
        replay(pst);

        expect(conn.prepareStatement(anyString())).andReturn(pst);
        replay(conn);

        new PostgresFolderDAO(conn).listSharedItems(USER, -3, 10);

        verify(conn, pst);
    }

    /**
     * The folder arm pads the network-only columns with NULLs, and getBoolean turns a NULL into
     * false. Read for every row, they would report each shared folder as not read-only, not complete
     * and not certified — fields a folder has never carried in this listing.
     */
    @Test
    public void testSharedListingReadsNetworkOnlyFieldsForNetworkRowsOnly() throws Exception {
        UUID owner = UUID.randomUUID();
        Timestamp folderTime = Timestamp.valueOf("2026-02-02 10:00:00");
        Timestamp networkTime = Timestamp.valueOf("2026-01-01 10:00:00");

        ResultSet rs = createMock(ResultSet.class);
        expect(rs.next()).andReturn(true);
        expect(rs.getString("item_type")).andReturn("FOLDER");
        expect(rs.getObject("id")).andReturn(FOLDER);
        expect(rs.getString("name")).andReturn("Shared folder");
        expect(rs.getTimestamp("mtime")).andReturn(folderTime);
        expect(rs.getString("updated_by")).andReturn("alice");
        expect(rs.getObject("owner_id")).andReturn(owner);
        expect(rs.getString("owner_name")).andReturn("alice");
        expect(rs.getString("permission")).andReturn("READ");
        expect(rs.getString("description")).andReturn("a folder");

        expect(rs.next()).andReturn(true);
        expect(rs.getString("item_type")).andReturn("NETWORK");
        expect(rs.getObject("id")).andReturn(NETWORK);
        expect(rs.getString("name")).andReturn("Shared network");
        expect(rs.getTimestamp("mtime")).andReturn(networkTime);
        expect(rs.getString("updated_by")).andReturn("alice");
        expect(rs.getObject("owner_id")).andReturn(owner);
        expect(rs.getString("owner_name")).andReturn("alice");
        expect(rs.getString("permission")).andReturn("WRITE");
        expect(rs.getString("description")).andReturn("a network");
        expect(rs.getBoolean("readonly")).andReturn(true);
        expect(rs.getString("error")).andReturn(null);
        expect(rs.getArray("warnings")).andReturn(null);
        expect(rs.getBoolean("iscomplete")).andReturn(true);
        expect(rs.getBoolean("is_validated")).andReturn(true);
        expect(rs.getString("ndexdoi")).andReturn("10.18119/N9XXXX");
        expect(rs.getBoolean("certified")).andReturn(true);
        expect(rs.getObject("edgecount")).andReturn(Integer.valueOf(12));
        expect(rs.getString("visibility")).andReturn("PRIVATE");

        expect(rs.next()).andReturn(false);
        rs.close();
        expectLastCall();
        // Strict: reading a network-only column on the folder row fails here as an unexpected call.
        replay(rs);

        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        expect(pst.executeQuery()).andReturn(rs);
        replay(pst);
        Connection conn = createMock(Connection.class);
        expect(conn.prepareStatement(anyString())).andReturn(pst);
        replay(conn);

        List<FileItemSummary> items = new PostgresFolderDAO(conn).listSharedItems(USER, 0, -1);

        assertEquals("rows keep the order the statement returned them in", 2, items.size());

        FileItemSummary folder = items.get(0);
        assertEquals(FOLDER, folder.getUuid());
        assertEquals(FileType.FOLDER, folder.getType());
        assertEquals("Shared folder", folder.getName());
        assertEquals(folderTime, folder.getModificationTime());
        assertEquals("alice", folder.getUpdatedBy());
        assertEquals(owner, folder.getOwnerId());
        assertEquals("alice", folder.getOwner());
        assertEquals("READ", folder.getPermission());
        assertEquals("a folder", folder.getAttributes().get("description"));
        assertEquals("a folder carries no network status", null, folder.getIsReadOnly());
        assertEquals(null, folder.getIsCompleted());
        assertEquals(null, folder.getIsValid());
        assertEquals(null, folder.getIsCertified());
        assertEquals(null, folder.getEdges());
        assertEquals(null, folder.getVisibility());

        FileItemSummary network = items.get(1);
        assertEquals(NETWORK, network.getUuid());
        assertEquals(FileType.NETWORK, network.getType());
        assertEquals("WRITE", network.getPermission());
        assertEquals("a network", network.getAttributes().get("description"));
        assertEquals(Boolean.TRUE, network.getIsReadOnly());
        assertEquals(Boolean.TRUE, network.getIsCompleted());
        assertEquals(Boolean.TRUE, network.getIsValid());
        assertEquals(Boolean.TRUE, network.getIsCertified());
        assertEquals("10.18119/N9XXXX", network.getDoi());
        assertEquals(Integer.valueOf(12), network.getEdges());
        assertEquals("PRIVATE", network.getVisibility());
        verify(rs);
    }

    /**
     * `type` names the type of thing the caller wants to see, and a shortcut TO a network is a way of
     * seeing a network. The detail path has always worked that way; the key query has to agree, or a
     * paged type=network listing would silently lose every network shortcut.
     */
    @Test
    public void testPagedKeyQueryKeepsTheShortcutArmWhenFilteringByNetwork() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expectReadClauses(resolver, Collections.singleton(FOLDER));

        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        expect(conn.prepareStatement(capture(sql))).andReturn(emptyStatement());
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.listReadableItemsInFolder(FOLDER, false, FileType.NETWORK, USER, 0, 10);

        String keySql = sql.getValues().get(0);
        assertFalse("a network listing has no folder arm", keySql.contains("FROM folder f"));
        assertTrue(keySql.contains("FROM network n"));
        assertTrue("network shortcuts are part of a network listing", keySql.contains("FROM shortcut s"));
        assertTrue("the shortcut arm filters on the shortcut's TARGET type",
                keySql.contains("s.target_type=?"));
        verify(conn, resolver);
    }

    /**
     * Hydration is per type and only for the types actually on the page, so a folder of nothing but
     * networks costs one key query plus one detail query rather than four statements.
     */
    @Test
    public void testPagedListingHydratesOnlyTheTypesPresentOnThePage() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expectReadClauses(resolver, Collections.singleton(FOLDER));

        // The page is one network.
        PreparedStatement keyPst = createNiceMock(PreparedStatement.class);
        ResultSet keyRs = createNiceMock(ResultSet.class);
        expect(keyRs.next()).andReturn(true);
        expect(keyRs.getObject("id")).andReturn(NETWORK);
        expect(keyRs.getString("item_type")).andReturn("NETWORK");
        expect(keyRs.next()).andReturn(false).anyTimes();
        expect(keyPst.executeQuery()).andReturn(keyRs).anyTimes();
        replay(keyPst, keyRs);

        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        expect(conn.prepareStatement(capture(sql))).andReturn(keyPst);
        expect(conn.prepareStatement(capture(sql))).andReturn(emptyStatement());
        expect(conn.createArrayOf(eq("uuid"), anyObject(UUID[].class))).andReturn(null);
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.listReadableItemsInFolder(FOLDER, false, null, USER, 0, 10);

        assertEquals("key query plus one hydration, not one per type", 2, sql.getValues().size());
        String detailSql = sql.getValues().get(1);
        assertTrue("only networks were on the page", detailSql.contains("FROM network n"));
        assertTrue("hydration narrows to the page's ids", detailSql.contains("n.\"UUID\" = ANY(?)"));
        // Keeping the scope predicate rather than replacing it is what stops a row moved out of the
        // folder between the two statements from reappearing in the page.
        assertTrue("hydration keeps the folder scope predicate", detailSql.contains("n.parent=?"));
        assertTrue("hydration still applies the caller's read predicate", detailSql.contains("N_READABLE"));
        verify(conn, resolver);
    }

    /**
     * Unbounded is the default every pre-paging caller takes. It must keep issuing the same statements
     * it always did — no window, no id filter — so that adding paging cannot have changed what an
     * unparameterised listing returns.
     */
    @Test
    public void testUnboundedListingStillIssuesThePlainChildQueries() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expectReadClauses(resolver, Collections.singleton(FOLDER));

        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        for (int i = 0; i < 3; i++) {
            expect(conn.prepareStatement(capture(sql))).andReturn(emptyStatement());
        }
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.listReadableItemsInFolder(FOLDER, false, null, USER, 0, -1);

        assertEquals(3, sql.getValues().size());
        for (String s : sql.getValues()) {
            // "LIMIT ? OFFSET ?" specifically: the is_shared EXISTS subqueries carry their own LIMIT 1.
            assertFalse("unbounded must not window in SQL: " + s, s.contains("LIMIT ? OFFSET ?"));
            assertFalse("unbounded hydrates nothing by id: " + s, s.contains("= ANY(?)"));
        }
        verify(conn, resolver);
    }

    /**
     * type=SHORTCUT asks for shortcuts themselves, so it must query only the shortcut table and must
     * NOT constrain target_type -- nothing points at a shortcut, so constraining it matched zero rows
     * (issue #163). The folder and network arms stay out of the query.
     */
    @Test
    public void testPagedListingByShortcutTypeQueriesShortcutsWithoutTargetFilter() throws Exception {
        Connection conn = createMock(Connection.class);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expectReadClauses(resolver, Collections.singleton(FOLDER));

        Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        expect(conn.prepareStatement(capture(sql))).andReturn(emptyStatement());
        replay(conn, resolver);

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.listReadableItemsInFolder(FOLDER, false, FileType.SHORTCUT, USER, 0, 10);

        String keySql = sql.getValues().get(0);
        assertFalse("folders must not be queried under type=shortcut", keySql.contains("FROM folder f"));
        assertFalse("networks must not be queried under type=shortcut", keySql.contains("FROM network n"));
        assertTrue("shortcuts must be queried", keySql.contains("FROM shortcut s"));
        assertFalse("type=shortcut must not filter on target_type", keySql.contains("s.target_type=?"));
        verify(conn, resolver);
    }

    /**
     * The counterpart to the test above: type=FOLDER and type=NETWORK still filter on target_type, so
     * they keep returning their own kind plus the shortcuts pointing at it.
     */
    @Test
    public void testPagedListingByFolderOrNetworkTypeStillFiltersOnTargetType() throws Exception {
        for (FileType type : new FileType[] { FileType.FOLDER, FileType.NETWORK }) {
            Connection conn = createMock(Connection.class);
            FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
            expectReadClauses(resolver, Collections.singleton(FOLDER));

            Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
            expect(conn.prepareStatement(capture(sql))).andReturn(emptyStatement());
            replay(conn, resolver);

            PostgresFolderDAO dao = new PostgresFolderDAO(conn);
            dao.setPermissionResolver(resolver);
            dao.listReadableItemsInFolder(FOLDER, false, type, USER, 0, 10);

            String keySql = sql.getValues().get(0);
            assertTrue("type=" + type + " must still reach shortcuts", keySql.contains("FROM shortcut s"));
            assertTrue("type=" + type + " must filter shortcuts on target_type",
                    keySql.contains("s.target_type=?"));
            verify(conn, resolver);
        }
    }

    // Note: there is no folder-audience test here. Solr moved from index-time access lists to
    // query-time scope filtering, which removed getFolderPermissionsWithUsernames along with its only
    // caller. The surviving network audience path (getAllMembershipsOnNetwork -> effectiveMembers, still
    // used by SolrIndexBuilder and CXNetworkLoader) is asserted in TestPostgresNetworkDAO.

    // ── a delete locks the folders it covers before it reads what they hold (issue #235) ────────
    //
    // A request that puts a network into a folder after slow work locks that folder's row while it
    // writes. The delete has to take a conflicting lock first, or it can decide the folder is empty,
    // or collect what to delete with it, just before the other request commits one more item.

    /** As {@link #connectionYielding}, also capturing every statement prepared, in order. */
    private static Connection capturingConnectionYielding(Capture<String> sql, ResultSet... queryResults)
            throws SQLException {
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        for (ResultSet rs : queryResults) {
            expect(pst.executeQuery()).andReturn(rs);
        }
        // Any query after those finds nothing: these cases are about the order of the statements.
        ResultSet nothing = createNiceMock(ResultSet.class);
        replay(nothing);
        expect(pst.executeQuery()).andReturn(nothing).anyTimes();
        expect(pst.executeUpdate()).andReturn(1).anyTimes();
        replay(pst);

        Connection conn = createNiceMock(Connection.class);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst).anyTimes();
        replay(conn);
        return conn;
    }

    @Test
    public void nonForceDeleteLocksTheFolderBeforeCheckingThatItIsEmpty() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        Connection conn = capturingConnectionYielding(sql, countRow(0), countRow(0), countRow(0));

        new PostgresFolderDAO(conn).deleteFolder(FOLDER, false, false);

        String first = sql.getValues().get(0).toLowerCase();
        assertTrue("the first statement must lock the folder row: " + first,
                first.contains("from folder") && first.endsWith("for update"));
        assertTrue("the emptiness check must come after the lock: " + sql.getValues().get(1),
                sql.getValues().get(1).contains("COUNT(*)"));
    }

    @Test
    public void forceDeleteLocksTheWholeLiveSubtreeBeforeCollectingItsContents() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        Connection conn = capturingConnectionYielding(sql);

        new PostgresFolderDAO(conn).deleteFolder(FOLDER, true, false);

        String first = sql.getValues().get(0).toLowerCase();
        assertTrue("the first statement must walk the subtree: " + first, first.contains("with recursive"));
        assertTrue("only live descendants are part of the delete: " + first, first.contains("is_deleted = false"));
        assertTrue("it must lock the folder rows: " + first, first.endsWith("for update of f"));
        assertTrue("rows must be locked in a fixed order, so two deletes cannot lock each other out: " + first,
                first.contains("order by"));
        assertTrue("the delete itself must come after the lock",
                sql.getValues().subList(1, sql.getValues().size()).stream().anyMatch(q -> q.startsWith("UPDATE folder")));
    }

    /**
     * One pass over the subtree is not enough when forcing. The pass finds the subtree as it was when
     * the statement began, and then waits for a request that was adding a subfolder; that subfolder is
     * part of the delete and was not locked. The lock is repeated until a pass finds nothing new.
     */
    @Test
    public void forceDeleteRepeatsTheLockUntilTheSubtreeStopsGrowing() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        ResultSet nothing = createNiceMock(ResultSet.class);
        replay(nothing);

        // The first pass locks two folders, the second finds a third, the third finds no more.
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        expect(pst.execute()).andReturn(true).times(3);
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, SUBFOLDER));
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, SUBFOLDER, NETWORK));
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, SUBFOLDER, NETWORK));
        expect(pst.executeQuery()).andReturn(nothing).anyTimes();
        expect(pst.executeUpdate()).andReturn(1).anyTimes();
        replay(pst);
        Connection conn = createNiceMock(Connection.class);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst).anyTimes();
        replay(conn);

        new PostgresFolderDAO(conn).deleteFolder(FOLDER, true, false);

        List<String> issued = sql.getValues();
        int passes = 0;
        while (issued.get(passes).toLowerCase().endsWith("for update of f")) {
            passes++;
        }
        assertEquals("two folders, then three, then three again", 3, passes);
        assertFalse("nothing may be locked again once the delete has started reading",
                issued.subList(passes, issued.size()).stream().anyMatch(q -> q.toLowerCase().endsWith("for update of f")));
        verify(pst);
    }

    /**
     * Two passes that lock the same number of folders have not necessarily locked the same folders.
     * A folder can be moved out of the subtree before its row is locked while another is committed
     * into it, and the one that is new may be given a subfolder while the pass waits for its row.
     * Ending on equal counts left that subfolder unlocked, so a request could still put an item into
     * it while it was being trashed. The lock ends only when a pass finds no folder it had not seen.
     */
    @Test
    public void forceDeleteKeepsLockingWhenAPassFindsDifferentFoldersOfTheSameNumber() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        ResultSet nothing = createNiceMock(ResultSet.class);
        replay(nothing);

        // SUBFOLDER leaves and NETWORK arrives (two folders both times), then SHORTCUT is found
        // inside NETWORK, then nothing new. The ids are only ids here; all four stand for folders.
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        expect(pst.execute()).andReturn(true).times(4);
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, SUBFOLDER));
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, NETWORK));
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, NETWORK, SHORTCUT));
        expect(pst.getResultSet()).andReturn(uuidRows(FOLDER, NETWORK, SHORTCUT));
        expect(pst.executeQuery()).andReturn(nothing).anyTimes();
        expect(pst.executeUpdate()).andReturn(1).anyTimes();
        replay(pst);
        Connection conn = createNiceMock(Connection.class);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst).anyTimes();
        replay(conn);

        new PostgresFolderDAO(conn).deleteFolder(FOLDER, true, false);

        List<String> issued = sql.getValues();
        int passes = 0;
        while (issued.get(passes).toLowerCase().endsWith("for update of f")) {
            passes++;
        }
        assertEquals("two folders, two different folders, three, then three again", 4, passes);
        verify(pst);
    }

    /** Without force the delete covers one folder, which cannot grow: one pass. */
    @Test
    public void nonForceDeleteLocksOnce() throws Exception {
        Capture<String> sql = newCapture(CaptureType.ALL);
        Connection conn = capturingConnectionYielding(sql, countRow(0), countRow(0), countRow(0));

        new PostgresFolderDAO(conn).deleteFolder(FOLDER, false, false);

        assertEquals(1, sql.getValues().stream().filter(q -> q.toLowerCase().endsWith("for update")).count());
    }

    // ── deleteFolder reports the ids it affected ─────────────────────────────
    //
    // A force delete cascades over the whole subtree, but Solr docs live outside the transaction, so the
    // caller has to be told every id that was touched in order to clear them. These tests pin down that
    // reporting; without it a cascaded delete silently orphans its descendants' index entries.

    /** A ResultSet yielding one UUID per row from column 1. */
    private static ResultSet uuidRows(UUID... ids) throws SQLException {
        ResultSet rs = createNiceMock(ResultSet.class);
        for (UUID id : ids) {
            expect(rs.next()).andReturn(true);
            expect(rs.getObject(1)).andReturn(id);
        }
        expect(rs.next()).andReturn(false);
        replay(rs);
        return rs;
    }

    /** A ResultSet yielding a single COUNT(*) value. */
    private static ResultSet countRow(long count) throws SQLException {
        ResultSet rs = createNiceMock(ResultSet.class);
        expect(rs.next()).andReturn(true);
        expect(rs.getLong(1)).andReturn(count);
        replay(rs);
        return rs;
    }

    /**
     * Wires a Connection whose statements return the given result sets from executeQuery in order.
     * Every statement is the same nice mock, so parameter binding and executeUpdate are no-ops.
     */
    private static Connection connectionYielding(ResultSet... queryResults) throws SQLException {
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        for (ResultSet rs : queryResults) {
            expect(pst.executeQuery()).andReturn(rs);
        }
        expect(pst.executeUpdate()).andReturn(1).anyTimes();
        replay(pst);

        Connection conn = createNiceMock(Connection.class);
        expect(conn.prepareStatement(anyString())).andReturn(pst).anyTimes();
        replay(conn);
        return conn;
    }

    @Test
    public void softForceDeleteReportsTheWholeSubtree() throws Exception {
        // Query order: descendants(FOLDER) -> [SUBFOLDER], descendants(SUBFOLDER) -> [], the check for
        // other owners' networks -> none, the check for read-only or locked networks -> none, then
        // the network ids parented in the tree, then the shortcut ids.
        Connection conn = connectionYielding(
                uuidRows(SUBFOLDER),
                uuidRows(),
                uuidRows(),
                uuidRows(),
                uuidRows(NETWORK),
                uuidRows(SHORTCUT));

        DeletedFileIds deleted = new PostgresFolderDAO(conn).deleteFolder(FOLDER, true, false);

        // The named folder is always reported, and descendants at any depth come with it.
        assertEquals(List.of(FOLDER, SUBFOLDER), deleted.folders());
        assertEquals(List.of(NETWORK), deleted.networks());
        assertEquals(List.of(SHORTCUT), deleted.shortcuts());
        assertEquals(4, deleted.size());
    }

    @Test
    public void permanentForceDeleteReportsTheWholeSubtree() throws Exception {
        Connection conn = connectionYielding(
                uuidRows(SUBFOLDER),
                uuidRows(),
                uuidRows(),
                uuidRows(),
                uuidRows(NETWORK),
                uuidRows(SHORTCUT));

        DeletedFileIds deleted = new PostgresFolderDAO(conn).deleteFolder(FOLDER, true, true);

        assertEquals(List.of(FOLDER, SUBFOLDER), deleted.folders());
        assertEquals(List.of(NETWORK), deleted.networks());
        assertEquals(List.of(SHORTCUT), deleted.shortcuts());
    }

    @Test
    public void deleteReportsNestedDescendantsAtEveryDepth() throws Exception {
        UUID grandchild = UUID.fromString("55555555-5555-5555-5555-555555555555");
        // descendants(FOLDER) -> [SUBFOLDER]; descendants(SUBFOLDER) -> [grandchild];
        // descendants(grandchild) -> []; the checks for other owners' networks and for read-only or
        // locked ones; then the network and shortcut queries.
        Connection conn = connectionYielding(
                uuidRows(SUBFOLDER),
                uuidRows(grandchild),
                uuidRows(),
                uuidRows(),
                uuidRows(),
                uuidRows(),
                uuidRows());

        DeletedFileIds deleted = new PostgresFolderDAO(conn).deleteFolder(FOLDER, true, false);

        assertEquals(List.of(FOLDER, SUBFOLDER, grandchild), deleted.folders());
    }

    @Test
    public void nonForceDeleteOfAnEmptyFolderReportsOnlyThatFolder() throws Exception {
        // getFolderChildCounts runs three COUNT queries; all zero means empty. Without force there is no
        // traversal, so no descendant ids are collected.
        Connection conn = connectionYielding(countRow(0), countRow(0), countRow(0));

        DeletedFileIds deleted = new PostgresFolderDAO(conn).deleteFolder(FOLDER, false, false);

        assertEquals(List.of(FOLDER), deleted.folders());
        assertTrue(deleted.networks().isEmpty());
        assertTrue(deleted.shortcuts().isEmpty());
    }

    @Test
    public void nonForceDeleteOfANonEmptyFolderIsRejected() throws SQLException {
        // One shortcut child is enough to reject the delete, so an unforced delete can never destroy a
        // network parented in the folder.
        Connection conn = connectionYielding(countRow(0), countRow(0), countRow(1));

        PostgresFolderDAO dao = new PostgresFolderDAO(conn);
        SQLException e = assertThrows(SQLException.class, () -> dao.deleteFolder(FOLDER, false, false));
        assertTrue(e.getMessage().contains("Folder is not empty"));
    }

    // ── a forced delete does not take other people's networks with it ─────────
    //
    // Only a network's owner can delete it — except that forcing the delete of a folder swept up every
    // network inside, whoever owned it. A collaborator's network vanished from their account with no
    // entry in their own trash, and the folder's owner could then purge it for good.

    private static final String OTHER_OWNERS_NETWORK_CHECK = "n.owneruuid <> (SELECT owneruuid FROM folder";

    @Test
    public void forcedDeleteIsRefusedWhenTheTreeHoldsAnotherOwnersNetwork() {
        for (boolean permanent : new boolean[] { false, true }) {
            // The check finds a live network in the tree that the folder's owner does not own.
            FakeJdbc jdbc = new FakeJdbc().rows(OTHER_OWNERS_NETWORK_CHECK, FakeJdbc.row(1));

            ForbiddenOperationException e = assertThrows(ForbiddenOperationException.class,
                    () -> new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, permanent));

            assertTrue(e.getMessage().contains("networks owned by other users"));
            assertTrue("permanent=" + permanent + ": nothing may be changed",
                    jdbc.issued("UPDATE").isEmpty() && jdbc.issued("DELETE").isEmpty());
        }
    }

    /**
     * What blocks the delete is a live network of someone else's. Networks already in the trash are not
     * touched by this delete, so they do not count; and the comparison is with the owner of the folder
     * being deleted, which is the only user allowed to delete it.
     */
    @Test
    public void theRefusalCheckLooksAtLiveNetworksAcrossTheWholeTree() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, false);

        FakeJdbc.Issued check = jdbc.issued(OTHER_OWNERS_NETWORK_CHECK).get(0);
        assertTrue(check.contains("FROM network n", "n.is_deleted = false"));
        assertEquals("the tree's folders, then the folder whose owner is the yardstick",
                List.of((Object) FOLDER, FOLDER), List.copyOf(check.binds().values()));
        assertTrue("the check must run before anything is written",
                jdbc.indexOf(OTHER_OWNERS_NETWORK_CHECK) < jdbc.indexOf("UPDATE"));
    }

    /** Shortcuts and subfolders owned by others do not block a forced delete — only networks do. */
    @Test
    public void onlyNetworksAreCheckedForForeignOwnership() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, false);

        for (FakeJdbc.Issued i : jdbc.issued("owneruuid <>")) {
            assertTrue("ownership is compared for networks only: " + i.sql(), i.contains("FROM network n"));
        }
    }

    /** Without force the folder is empty of live children, so there is nothing to check. */
    @Test
    public void unforcedDeleteRunsNoOwnershipCheck() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, false, false);
        assertTrue(jdbc.issued(OTHER_OWNERS_NETWORK_CHECK).isEmpty());
    }

    // ── a forced delete does not take read-only or locked networks with it ────

    private static final String PROTECTED_NETWORK_CHECK = "n.readonly = true OR n.islocked = true";

    @Test
    public void forcedDeleteIsRefusedWhenTheTreeHoldsAReadOnlyOrLockedNetwork() {
        UUID locked = UUID.randomUUID();
        for (boolean permanent : new boolean[] { false, true }) {
            FakeJdbc jdbc = new FakeJdbc().rows(PROTECTED_NETWORK_CHECK,
                    FakeJdbc.row(NETWORK, "published", true), FakeJdbc.row(locked, "loading", false));

            ForbiddenOperationException e = assertThrows(ForbiddenOperationException.class,
                    () -> new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, permanent));

            assertTrue(e.getMessage(), e.getMessage().contains("published (" + NETWORK + ", read-only)"));
            assertTrue(e.getMessage(), e.getMessage().contains("loading (" + locked + ", locked)"));
            assertTrue("permanent=" + permanent + ": nothing may be changed",
                    jdbc.issued("UPDATE").isEmpty() && jdbc.issued("DELETE").isEmpty());
        }
    }

    @Test
    public void theProtectedNetworkCheckLooksAtLiveNetworksAcrossTheWholeTree() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, false);

        FakeJdbc.Issued check = jdbc.issued(PROTECTED_NETWORK_CHECK).get(0);
        assertTrue(check.contains("n.parent IN (", "n.is_deleted = false"));
        assertEquals(List.of((Object) FOLDER), List.copyOf(check.binds().values()));
        assertTrue(jdbc.indexOf(PROTECTED_NETWORK_CHECK) < jdbc.indexOf("UPDATE"));
    }

    // ── a delete claims only what is still live ───────────────────────────────

    /**
     * A child already in the trash was deleted on its own. The cascade used to re-stamp it — and report
     * it as affected — because its statements matched every row parented in the tree, live or not.
     */
    @Test
    public void softCascadeLeavesAlreadyTrashedChildrenAlone() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, false);

        for (String table : new String[] { "network", "shortcut", "folder" }) {
            List<FakeJdbc.Issued> cascade = jdbc.issued("UPDATE " + table + " SET is_deleted = true", "parent IN (");
            assertEquals(1, cascade.size());
            assertTrue(table + " cascade must skip rows that are already deleted",
                    cascade.get(0).contains("AND is_deleted = false"));
        }
        for (String table : new String[] { "network", "shortcut" }) {
            assertTrue("only live " + table + " rows are reported as affected",
                    jdbc.issued("SELECT \"UUID\" FROM " + table + " WHERE parent IN (").get(0)
                            .contains("AND is_deleted = false"));
        }
        // The named folder becomes the trash root; nothing else does.
        assertEquals(1, jdbc.issued("show_in_trash = true").size());
    }

    /**
     * Trashing is not modifying. The folder the user named records when it was trashed in trashed_at;
     * what goes to the trash with it gets no timestamp of any kind, and nothing writes
     * modification_time. The cascade used to stamp it on every network, shortcut and subfolder in the
     * tree, so a folder that had been through the trash came back with all its contents "modified".
     */
    @Test
    public void softDeleteRecordsTheTrashTimeOnTheRootOnlyAndNeverModificationTime() throws Exception {
        for (boolean force : new boolean[] { true, false }) {
            FakeJdbc jdbc = new FakeJdbc();
            new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, force, false);

            for (FakeJdbc.Issued i : jdbc.issued("UPDATE ")) {
                assertFalse("force=" + force + ": " + i.sql(), i.contains("modification_time"));
            }
            List<FakeJdbc.Issued> stamped = jdbc.issued("trashed_at");
            assertEquals("force=" + force + ": only the trash root has a trash time", 1, stamped.size());
            assertTrue(stamped.get(0).contains(
                    "UPDATE folder SET is_deleted = true, show_in_trash = true, trashed_at = ? WHERE \"UUID\"=?"));
            assertTrue(stamped.get(0).binds().get(1) instanceof Timestamp);
            assertEquals(FOLDER, stamped.get(0).binds().get(2));
        }
    }

    /**
     * A permanent delete removes the live tree and moves out whatever in it was already trashed. Those
     * items keep their own entries in the bin; left in place, a trashed subfolder or shortcut would fail
     * the folder delete on its parent foreign key, and a trashed network would point at nothing.
     */
    @Test
    public void permanentDeleteMovesAlreadyTrashedChildrenOutFirst() throws Exception {
        for (boolean force : new boolean[] { true, false }) {
            FakeJdbc jdbc = new FakeJdbc();
            new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, force, true);

            int deleteFolders = jdbc.indexOf("DELETE FROM folder WHERE");
            assertTrue(deleteFolders >= 0);
            for (String table : new String[] { "folder", "network", "shortcut" }) {
                int detach = jdbc.indexOf("UPDATE " + table + " SET parent = NULL", "AND is_deleted = true");
                assertTrue("force=" + force + ": trashed " + table + " children are moved out first",
                        detach >= 0 && detach < deleteFolders);
            }
            for (FakeJdbc.Issued delete : jdbc.issued("DELETE FROM", "WHERE parent IN (")) {
                assertTrue("only live rows are removed with the tree: " + delete.sql(),
                        delete.contains("AND is_deleted = false"));
            }
        }
    }

    /** Rows referencing a network — memberships, workspace entries — go before the network does. */
    @Test
    public void permanentForceDeleteRemovesRowsThatReferenceTheNetworksFirst() throws Exception {
        FakeJdbc jdbc = new FakeJdbc()
                .rows(new String[] { "SELECT \"UUID\" FROM network WHERE parent IN (" }, FakeJdbc.row(NETWORK));
        new PostgresFolderDAO(jdbc.connection()).deleteFolder(FOLDER, true, true);

        int deleteNetworks = jdbc.indexOf("DELETE FROM network WHERE");
        for (String dependents : new String[] { "DELETE FROM user_network_membership", "DELETE FROM cyweb_workspace_network" }) {
            int at = jdbc.indexOf(dependents);
            assertTrue(dependents + " must precede the network delete", at >= 0 && at < deleteNetworks);
            assertEquals(NETWORK, jdbc.issued(dependents).get(0).binds().get(1));
        }
    }

    // ---------- moveItem (issue #234) ----------

    /**
     * Each type is written to its own table, in this DAO's transaction, and ownership and "not in the
     * trash" are conditions of the update itself. A folder and a shortcut get a new modification
     * time and a network does not, as in the routes that already move them.
     */
    @Test
    public void moveItemWritesTheParentOnTheTableOfTheType() throws Exception {
        Object[][] cases = {
                { FileType.FOLDER, "UPDATE folder SET parent = ?, modification_time = ? WHERE" },
                { FileType.SHORTCUT, "UPDATE shortcut SET parent = ?, modification_time = ? WHERE" },
                { FileType.NETWORK, "UPDATE network SET parent = ? WHERE" } };
        for (Object[] c : cases) {
            FileType type = (FileType) c[0];
            FakeJdbc jdbc = new FakeJdbc().rows(new String[] { "RETURNING visibility" }, FakeJdbc.row("PUBLIC"));

            VisibilityType moved = new PostgresFolderDAO(jdbc.connection()).moveItem(SUBFOLDER, type, USER, FOLDER);

            assertEquals(type + " reports the visibility of the row it moved", VisibilityType.PUBLIC, moved);
            assertEquals(type + " is moved by one statement", 1, jdbc.issued().size());
            FakeJdbc.Issued update = jdbc.issued().get(0);
            assertTrue(update.sql(), update.sql().startsWith((String) c[1]));
            assertTrue(update.sql(), update.sql().endsWith(
                    "WHERE \"UUID\" = ? AND owneruuid = ? AND is_deleted = false RETURNING visibility"));
            assertEquals("the destination is the first bind", FOLDER, update.binds().get(1));
            int last = update.binds().size();
            assertEquals("the item", SUBFOLDER, update.binds().get(last - 1));
            assertEquals("its owner", USER, update.binds().get(last));
        }
    }

    /**
     * A null destination is the top level and is written as NULL. This is what updateFolder and
     * updateShortcut cannot do: they leave the column out when the parent is null.
     */
    @Test
    public void moveItemToTheTopLevelWritesANullParent() throws Exception {
        for (FileType type : FileType.values()) {
            FakeJdbc jdbc = new FakeJdbc().rows(new String[] { "RETURNING visibility" }, FakeJdbc.row("PRIVATE"));

            VisibilityType moved = new PostgresFolderDAO(jdbc.connection()).moveItem(SUBFOLDER, type, USER, null);

            assertEquals(VisibilityType.PRIVATE, moved);
            FakeJdbc.Issued update = jdbc.issued().get(0);
            assertTrue(type + " must write the parent column: " + update.sql(),
                    update.sql().contains(" SET parent = ?"));
            // FakeJdbc records setNull(1, sqlType) as the sql type, where setObject would record a UUID.
            assertEquals(type + " must bind NULL as the parent", java.sql.Types.OTHER, update.binds().get(1));
        }
    }

    /**
     * No row updated is one answer for an id that is not in use, an item in the trash, an item of
     * another type and an item that belongs to someone else.
     */
    @Test
    public void moveItemReturnsNullWhenTheOwnerHasNoLiveItemOfThatType() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();   // the update returns no row

        assertEquals(null, new PostgresFolderDAO(jdbc.connection()).moveItem(SUBFOLDER, FileType.FOLDER, USER, FOLDER));
    }

    /** Null means "not moved", so a moved row that has no visibility must not be reported as null. */
    @Test
    public void moveItemDoesNotReportAMovedRowWithoutAVisibilityAsNotMoved() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows(new String[] { "RETURNING visibility" }, FakeJdbc.row((Object) null));

        assertThrows(SQLException.class,
                () -> new PostgresFolderDAO(jdbc.connection()).moveItem(NETWORK, FileType.NETWORK, USER, null));
    }
}
