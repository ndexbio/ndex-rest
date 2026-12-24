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

    // ── creating a shortcut ──
    //
    // Where a shortcut may go is decided by the caller, with lockFolderIfWritable, before this insert.
    // The DAO used to have a method that did both for the shortcut an ownership transfer leaves
    // behind (createShortcutWhereWritable, issue #235). That shortcut is now written in the transfer's
    // own transaction, on the network DAO's connection (issue #236), through the same insert.

    private static final UUID FOLDER = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID TARGET = UUID.fromString("77777777-7777-7777-7777-777777777777");

    @Test
    public void testCreateShortcutIsOneInsertOnTheDaosConnectionAndCommitsNothing() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();

        new PostgresShortcutDAO(jdbc.connection()).createShortcut(SHORTCUT, USER, FOLDER, "Handed over", TARGET,
                org.ndexbio.model.object.FileType.NETWORK);

        org.junit.Assert.assertEquals(1, jdbc.issued().size());
        FakeJdbc.Issued insert = jdbc.issued().get(0);
        assertTrue(insert.sql(), insert.sql().startsWith("insert into shortcut"));
        assertTrue("a new shortcut is private: " + insert.sql(), insert.sql().contains("'PRIVATE'"));
        org.junit.Assert.assertEquals(SHORTCUT, insert.binds().get(1));
        org.junit.Assert.assertEquals("Handed over", insert.binds().get(4));
        org.junit.Assert.assertEquals("NETWORK", insert.binds().get(5));
        org.junit.Assert.assertEquals(TARGET, insert.binds().get(6));
        org.junit.Assert.assertEquals(USER, insert.binds().get(7));
        org.junit.Assert.assertEquals(FOLDER, insert.binds().get(8));
        org.junit.Assert.assertEquals("the caller commits", 0, jdbc.commits());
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
