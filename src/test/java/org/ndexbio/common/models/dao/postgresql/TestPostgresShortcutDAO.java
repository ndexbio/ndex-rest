package org.ndexbio.common.models.dao.postgresql;

import static org.easymock.EasyMock.*;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import org.junit.Test;
import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.object.Permissions;

/**
 * Authorization behaviour of {@link PostgresShortcutDAO} (issue #165).
 *
 * <p>The DAO must not carry a permission rule of its own — it delegates to the injected
 * {@link FilePermissionResolver}. These tests drive the DAO's own branching with a mock resolver; the
 * semantics of the resolver's SQL (the reachability conjunction, the same-owner shortcut seed) are
 * asserted in {@code TestPostgresFilePermissionResolver}, not duplicated here.</p>
 */
public class TestPostgresShortcutDAO {

    private static final UUID SHORTCUT = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID USER = UUID.fromString("55555555-5555-5555-5555-555555555555");

    /** Mocks the existence probe {@code isReadable} runs before consulting the resolver. */
    private static Connection connWhereShortcutExists(boolean exists) throws SQLException {
        Connection conn = createMock(Connection.class);
        PreparedStatement pst = createMock(PreparedStatement.class);
        ResultSet rs = createMock(ResultSet.class);

        expect(conn.prepareStatement(anyString())).andReturn(pst);
        pst.setObject(anyInt(), anyObject());
        expectLastCall().anyTimes();
        expect(pst.executeQuery()).andReturn(rs);
        expect(rs.next()).andReturn(exists);
        rs.close();
        expectLastCall();
        pst.close();
        expectLastCall();
        replay(conn, pst, rs);
        return conn;
    }

    // ── a shortcut that must be created somewhere: its folder if writable, else the top level (#235) ──
    //
    // Transferring a network leaves the old owner a shortcut where the network was. The transfer is
    // already committed when the shortcut is written, so the folder is checked again in the shortcut's
    // own transaction, and a folder that has been trashed or closed to the owner since means the top
    // level, not a failure.

    private static final UUID FOLDER = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID TARGET = UUID.fromString("77777777-7777-7777-7777-777777777777");

    /**
     * Creates a shortcut for {@link #USER} with {@code preferred} as the folder asked for, on a
     * connection where the lock on that folder's row finds a live row or does not.
     *
     * @param effective what the resolver answers for the folder, or null when it must not be asked
     * @return the parent the insert was given, and the statements prepared, in order
     */
    private static Object[] createWhereWritable(UUID preferred, boolean folderIsLive, Permissions effective,
            boolean resolverIsAsked) throws Exception {
        org.easymock.Capture<String> sql = newCapture(org.easymock.CaptureType.ALL);
        org.easymock.Capture<Object> parent = newCapture(org.easymock.CaptureType.ALL);

        ResultSet rs = createNiceMock(ResultSet.class);
        expect(rs.next()).andReturn(folderIsLive);
        PreparedStatement pst = createNiceMock(PreparedStatement.class);
        expect(pst.executeQuery()).andReturn(rs);
        pst.setObject(eq(8), capture(parent));   // parameter 8 of the insert is the parent
        expectLastCall().anyTimes();
        expect(pst.executeUpdate()).andReturn(1).anyTimes();
        replay(rs, pst);
        Connection conn = createMock(Connection.class);
        expect(conn.prepareStatement(capture(sql))).andReturn(pst).anyTimes();
        replay(conn);

        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        if (resolverIsAsked)
            expect(resolver.effectiveFolderPermission(FOLDER, USER)).andReturn(effective);
        replay(resolver);

        PostgresShortcutDAO dao = new PostgresShortcutDAO(conn);
        dao.setPermissionResolver(resolver);
        dao.createShortcutWhereWritable(SHORTCUT, USER, preferred, "Handed over", TARGET,
                org.ndexbio.model.object.FileType.NETWORK);

        verify(resolver);
        return new Object[] { parent.getValue(), sql.getValues() };
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<String> statements(Object[] outcome) {
        return (java.util.List<String>) outcome[1];
    }

    @Test
    public void testShortcutGoesIntoAFolderItsOwnerCanStillWriteTo() throws Exception {
        Object[] outcome = createWhereWritable(FOLDER, true, Permissions.WRITE, true);

        org.junit.Assert.assertEquals(FOLDER, outcome[0]);
        String first = statements(outcome).get(0).toLowerCase();
        assertTrue("the live folder row must be locked before the insert: " + first,
                first.contains("from folder") && first.contains("is_deleted = false") && first.endsWith("for share"));
        assertTrue(statements(outcome).get(1).startsWith("insert into shortcut"));
    }

    @Test
    public void testShortcutGoesToTheTopLevelWhenItsOwnerCanOnlyReadTheFolder() throws Exception {
        Object[] outcome = createWhereWritable(FOLDER, true, Permissions.READ, true);

        org.junit.Assert.assertNull(outcome[0]);
        assertTrue("the shortcut must still be created",
                statements(outcome).stream().anyMatch(q -> q.startsWith("insert into shortcut")));
    }

    /** With no live folder there is no permission to look up: the resolver is strict and not asked. */
    @Test
    public void testShortcutGoesToTheTopLevelWhenTheFolderHasBeenTrashed() throws Exception {
        Object[] outcome = createWhereWritable(FOLDER, false, null, false);

        org.junit.Assert.assertNull(outcome[0]);
        assertTrue("the shortcut must still be created",
                statements(outcome).stream().anyMatch(q -> q.startsWith("insert into shortcut")));
    }

    @Test
    public void testShortcutForTheTopLevelLocksNothing() throws Exception {
        Object[] outcome = createWhereWritable(null, true, null, false);

        org.junit.Assert.assertNull(outcome[0]);
        org.junit.Assert.assertEquals("only the insert should run", 1, statements(outcome).size());
    }

    // ── positive: the resolver grants, so the DAO reports readable ──────────────

    @Test
    public void testReadableWhenResolverGrantsRead() throws Exception {
        Connection conn = connWhereShortcutExists(true);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveShortcutPermission(SHORTCUT, USER)).andReturn(Permissions.READ);
        replay(resolver);

        PostgresShortcutDAO dao = new PostgresShortcutDAO(conn);
        dao.setPermissionResolver(resolver);

        assertTrue(dao.isReadable(SHORTCUT, USER));
        verify(resolver);
    }

    @Test
    public void testReadableWhenResolverGrantsWrite() throws Exception {
        Connection conn = connWhereShortcutExists(true);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveShortcutPermission(SHORTCUT, USER)).andReturn(Permissions.WRITE);
        replay(resolver);

        PostgresShortcutDAO dao = new PostgresShortcutDAO(conn);
        dao.setPermissionResolver(resolver);

        assertTrue("write implies read", dao.isReadable(SHORTCUT, USER));
        verify(resolver);
    }

    // ── negative: the resolver denies, so the DAO reports not readable ──────────

    @Test
    public void testNotReadableWhenResolverDenies() throws Exception {
        Connection conn = connWhereShortcutExists(true);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveShortcutPermission(SHORTCUT, USER)).andReturn(null);
        replay(resolver);

        PostgresShortcutDAO dao = new PostgresShortcutDAO(conn);
        dao.setPermissionResolver(resolver);

        assertFalse(dao.isReadable(SHORTCUT, USER));
        verify(resolver);
    }

    /**
     * A shortcut that does not exist is a 404, not a denial — the two are different answers and callers
     * map them to different statuses. Collapsing "absent" into "denied" would turn a missing object into
     * a 401 and tell a caller they lack access to something that is not there.
     *
     * <p>The resolver is a strict mock with no expectations, so it also asserts the resolver is never
     * consulted for a nonexistent shortcut.</p>
     */
    @Test
    public void testMissingShortcutThrowsNotFoundRatherThanReportingDenied() throws Exception {
        Connection conn = connWhereShortcutExists(false);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        replay(resolver); // no interaction expected

        PostgresShortcutDAO dao = new PostgresShortcutDAO(conn);
        dao.setPermissionResolver(resolver);

        assertThrows(ObjectNotFoundException.class, () -> dao.isReadable(SHORTCUT, USER));
        verify(resolver);
    }

    /** Anonymous callers take the same path; the resolver decides, the DAO does not special-case null. */
    @Test
    public void testAnonymousCallerIsDelegatedNotShortCircuited() throws Exception {
        Connection conn = connWhereShortcutExists(true);
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        expect(resolver.effectiveShortcutPermission(SHORTCUT, null)).andReturn(null);
        replay(resolver);

        PostgresShortcutDAO dao = new PostgresShortcutDAO(conn);
        dao.setPermissionResolver(resolver);

        assertFalse(dao.isReadable(SHORTCUT, null));
        verify(resolver);
    }

    /**
     * Moving a shortcut to the trash is not a modification: when it was trashed goes in trashed_at and
     * modification_time is left as it was.
     */
    @Test
    public void testSoftDeleteRecordsTheTrashTimeAndLeavesModificationTimeAlone() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();

        new PostgresShortcutDAO(jdbc.connection()).deleteShortcut(SHORTCUT, false);

        assertTrue(jdbc.issued().size() == 1);
        FakeJdbc.Issued delete = jdbc.issued().get(0);
        assertTrue(delete.sql(), delete.contains(
                "UPDATE shortcut SET is_deleted = true, show_in_trash = true, trashed_at = ? WHERE \"UUID\"=?"));
        assertFalse(delete.sql(), delete.contains("modification_time"));
        assertTrue(delete.binds().get(1) instanceof java.sql.Timestamp);
        assertTrue(SHORTCUT.equals(delete.binds().get(2)));
    }
}
