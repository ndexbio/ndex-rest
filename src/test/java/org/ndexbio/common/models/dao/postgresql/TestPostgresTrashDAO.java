package org.ndexbio.common.models.dao.postgresql;

import static org.easymock.EasyMock.createMock;
import static org.easymock.EasyMock.expect;
import static org.easymock.EasyMock.replay;
import static org.easymock.EasyMock.verify;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.ndexbio.common.models.dao.postgresql.FakeJdbc.row;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.Test;
import org.ndexbio.common.models.dao.FilePermissionResolver;
import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.RestoredFile;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.TrashRestoreRequest;
import org.ndexbio.model.object.network.VisibilityType;

/**
 * The trash bin in {@link PostgresTrashDAO}.
 *
 * <p>A <b>trash root</b> is an item its owner deleted directly; the <b>members</b> of a folder root are
 * the rows swept into the trash with it. These tests pin down the rules the DAO enforces around that
 * pair:</p>
 * <ul>
 * <li>restore and purge act only on trash roots owned by the caller;</li>
 * <li>a folder root takes its members with it, and nothing else;</li>
 * <li>a purge never destroys something that is not the purger's to destroy.</li>
 * </ul>
 *
 * <p>They run against {@link FakeJdbc}, so they assert on which statements are issued, in what order
 * and with what binds. What those statements do in Postgres is covered by the integration tests.</p>
 */
public class TestPostgresTrashDAO {

    private static final UUID ITEM = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PARENT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID USER = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID OTHER_USER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SUBFOLDER = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID MEMBER_NETWORK = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID MEMBER_SHORTCUT = UUID.fromString("77777777-7777-7777-7777-777777777777");

    /** SQL fragments identifying the statements a test scripts or looks for. */
    private static final String OWNED_ROOT_CHECK = "AND owneruuid = ? AND is_deleted = true AND show_in_trash = true";
    private static final String PARENT_LOOKUP = "SELECT parent FROM ";
    private static final String PARENT_LIVE_CHECK = "SELECT 1 FROM folder WHERE \"UUID\"=? AND is_deleted=false";
    private static final String GROUP_WALK = "WITH RECURSIVE grp";
    private static final String OWNER_NAMES = "FROM ndex_user";
    private static final String MOVE_TO_HOME = "SET parent=NULL";

    private static TrashRestoreRequest networkRequest() {
        TrashRestoreRequest r = new TrashRestoreRequest();
        r.setNetworks(Arrays.asList(ITEM));
        return r;
    }

    private static TrashRestoreRequest shortcutRequest() {
        TrashRestoreRequest r = new TrashRestoreRequest();
        r.setShortcuts(Arrays.asList(ITEM));
        return r;
    }

    private static TrashRestoreRequest folderRequest() {
        TrashRestoreRequest r = new TrashRestoreRequest();
        r.setFolders(Arrays.asList(ITEM));
        return r;
    }

    /**
     * A connection on which {@code ITEM} is a trash root of {@code table} owned by {@code USER}, sitting
     * in {@code PARENT}.
     */
    private static FakeJdbc rootIn(String table, boolean parentIsLive) {
        FakeJdbc jdbc = new FakeJdbc()
                .rows(new String[] { "FROM " + table, OWNED_ROOT_CHECK }, row(ITEM))
                .rows(new String[] { "UPDATE " + table + " SET is_deleted=false, show_in_trash=false" },
                        row(ITEM, USER, "PRIVATE"))
                .rows(PARENT_LOOKUP + table, row(PARENT))
                .rows(OWNER_NAMES, row(USER, "alice"));
        if (parentIsLive)
            jdbc.rows(PARENT_LIVE_CHECK, row(1));
        return jdbc;
    }

    /**
     * Restores through the public entry point with the resolver reporting {@code effective} for the
     * parent folder. The resolver is strict: giving it no expectation asserts it is never consulted.
     */
    private static List<RestoredFile> restore(FakeJdbc jdbc, TrashRestoreRequest request,
            boolean expectResolverCall, Permissions effective) throws Exception {
        FilePermissionResolver resolver = createMock(FilePermissionResolver.class);
        if (expectResolverCall)
            expect(resolver.effectiveFolderPermission(PARENT, USER)).andReturn(effective);
        replay(resolver);

        PostgresTrashDAO dao = new PostgresTrashDAO(jdbc.connection());
        dao.setPermissionResolver(resolver);
        List<RestoredFile> restored = dao.restoreTrashedItems(USER, request);

        verify(resolver);
        return restored;
    }

    private static boolean movedToHome(FakeJdbc jdbc) {
        return !jdbc.issued(MOVE_TO_HOME).isEmpty();
    }

    // ── restore acts only on the caller's own trash roots ─────────────────────

    /**
     * Restore used to act on whatever id it was handed. It never asked who owned the item, so anyone
     * signed in could restore another user's trashed item; and it never asked whether the item was in
     * the trash, so naming a live item moved it to its owner's home, stripping the access it inherited
     * from its folder. Nothing is touched now unless every id is a trash root the caller owns.
     */
    @Test
    public void testRestoreOfAnIdThatIsNotTheCallersTrashRootChangesNothing() {
        // The ownership-and-root check finds no row: the id is live, a member of a trashed folder,
        // someone else's, or does not exist. All four look the same from here, by design.
        FakeJdbc jdbc = new FakeJdbc();

        ObjectNotFoundException e = assertThrows(ObjectNotFoundException.class,
                () -> restore(jdbc, networkRequest(), false, null));

        assertTrue("the rejected id is named", e.getMessage().contains(ITEM.toString()));
        assertTrue("nothing may be written", jdbc.issued("UPDATE").isEmpty());
    }

    @Test
    public void testRestoreChecksOwnershipAndRootFlagsBeforeAnything() throws Exception {
        FakeJdbc jdbc = rootIn("network", true);
        restore(jdbc, networkRequest(), true, Permissions.WRITE);

        FakeJdbc.Issued check = jdbc.issued().get(0);
        assertTrue("the first statement must be the validation, not a write",
                check.contains("SELECT", "FROM network", OWNED_ROOT_CHECK));
        assertEquals("the ids under test", List.of((Object) ITEM), check.arrayBind(1));
        assertEquals("ownership is checked against the caller", USER, check.binds().get(2));
    }

    /** One bad id fails the whole request: a partial restore would leave the caller guessing. */
    @Test
    public void testOneRejectedIdRestoresNothingEvenWhenOthersAreValid() {
        // The network is a valid root; the shortcut id is not.
        FakeJdbc jdbc = new FakeJdbc().rows(new String[] { "FROM network", OWNED_ROOT_CHECK }, row(ITEM));
        TrashRestoreRequest request = networkRequest();
        request.setShortcuts(Arrays.asList(SUBFOLDER));

        ObjectNotFoundException e = assertThrows(ObjectNotFoundException.class,
                () -> restore(jdbc, request, false, null));

        assertTrue(e.getMessage().contains(SUBFOLDER.toString()));
        assertFalse("the valid id is not reported as missing", e.getMessage().contains(ITEM.toString()));
        assertTrue("nothing may be written", jdbc.issued("UPDATE").isEmpty());
    }

    // ── placement: back into the original parent only if the caller can write there (#165) ──

    /**
     * WRITE here may be inherited from an ancestor folder — the resolver is what knows that — and the
     * item must go back where it came from.
     */
    @Test
    public void testRestoreWithEffectiveWriteKeepsItemInOriginalParent() throws Exception {
        FakeJdbc jdbc = rootIn("network", true);
        List<RestoredFile> restored = restore(jdbc, networkRequest(), true, Permissions.WRITE);

        assertFalse("must not be relocated to home", movedToHome(jdbc));
        assertEquals(1, restored.size());
        assertEquals(new RestoredFile(ITEM, FileType.NETWORK, USER, "alice", VisibilityType.PRIVATE),
                restored.get(0));
    }

    @Test
    public void testRestoreWithOnlyReadRelocatesToHome() throws Exception {
        FakeJdbc jdbc = rootIn("network", true);
        restore(jdbc, networkRequest(), true, Permissions.READ);
        assertTrue("read-only on the parent must not place the item there", movedToHome(jdbc));
    }

    @Test
    public void testRestoreWithNoPermissionRelocatesToHome() throws Exception {
        FakeJdbc jdbc = rootIn("network", true);
        restore(jdbc, networkRequest(), true, null);
        assertTrue("no permission on the parent must relocate to home", movedToHome(jdbc));
    }

    /**
     * A parent that is gone or itself trashed short-circuits: there is nowhere to restore into, so the
     * resolver is never consulted. Asserted by giving the strict resolver mock no expectation.
     */
    @Test
    public void testRestoreWithTrashedParentRelocatesToHomeWithoutConsultingResolver() throws Exception {
        FakeJdbc jdbc = rootIn("network", false);
        restore(jdbc, networkRequest(), false, null);
        assertTrue(movedToHome(jdbc));
    }

    /**
     * Placement is decided only after every group in the request is live again. Otherwise the result
     * depended on the order the ids were listed in: a network trashed inside a folder went back into
     * that folder if the folder happened to be restored first, and to home if it was not.
     */
    @Test
    public void testPlacementIsDecidedAfterEveryRootIsRestored() throws Exception {
        FakeJdbc jdbc = rootIn("network", true);
        restore(jdbc, networkRequest(), true, Permissions.WRITE);

        int restore = jdbc.indexOf("UPDATE network SET is_deleted=false");
        int placement = jdbc.indexOf(PARENT_LOOKUP + "network");
        assertTrue(restore >= 0 && placement > restore);
    }

    /**
     * The shortcut restore path used to throw: its inline permission check bound only 4 of the 5
     * placeholders in its SQL. All three types now share one path; this pins the shortcut one down.
     */
    @Test
    public void testShortcutRestoreCompletesAndHonoursEffectiveWrite() throws Exception {
        FakeJdbc jdbc = rootIn("shortcut", true);
        List<RestoredFile> restored = restore(jdbc, shortcutRequest(), true, Permissions.WRITE);

        assertFalse("write on the parent means it stays there", movedToHome(jdbc));
        assertEquals(FileType.SHORTCUT, restored.get(0).type());
    }

    @Test
    public void testShortcutRestoreWithoutWriteRelocatesToHome() throws Exception {
        FakeJdbc jdbc = rootIn("shortcut", true);
        restore(jdbc, shortcutRequest(), true, Permissions.READ);
        assertTrue(movedToHome(jdbc));
    }

    // ── a folder root takes its members with it ───────────────────────────────

    /** A folder root with one member subfolder, one member network and one member shortcut. */
    private static FakeJdbc folderGroup() {
        return rootIn("folder", true)
                .rows(GROUP_WALK, row(ITEM), row(SUBFOLDER))
                .rows(new String[] { "UPDATE folder SET is_deleted=false WHERE" },
                        row(SUBFOLDER, OTHER_USER, "PRIVATE"))
                .rows(new String[] { "UPDATE network SET is_deleted=false WHERE" },
                        row(MEMBER_NETWORK, USER, "PUBLIC"))
                .rows(new String[] { "UPDATE shortcut SET is_deleted=false WHERE" },
                        row(MEMBER_SHORTCUT, OTHER_USER, "PRIVATE"))
                .rows(OWNER_NAMES, row(USER, "alice"), row(OTHER_USER, "bob"));
    }

    /**
     * Every member is reported, with its own owner. Trashing the folder removed all their search
     * documents, so the caller has to re-index each one — and re-indexing only the id named in the
     * request left a restored folder's contents live in the database and absent from search.
     */
    @Test
    public void testFolderRestoreReportsEveryMemberWithItsOwnOwner() throws Exception {
        // rootIn registers the owner-name rule first, so re-register it ahead of that one here.
        FakeJdbc jdbc = new FakeJdbc()
                .rows(OWNER_NAMES, row(USER, "alice"), row(OTHER_USER, "bob"))
                .rows(new String[] { "FROM folder", OWNED_ROOT_CHECK }, row(ITEM))
                .rows(GROUP_WALK, row(ITEM), row(SUBFOLDER))
                .rows(new String[] { "UPDATE folder SET is_deleted=false, show_in_trash=false" },
                        row(ITEM, USER, "PRIVATE"))
                .rows(new String[] { "UPDATE folder SET is_deleted=false WHERE" },
                        row(SUBFOLDER, OTHER_USER, "PRIVATE"))
                .rows(new String[] { "UPDATE network SET is_deleted=false WHERE" },
                        row(MEMBER_NETWORK, USER, "PUBLIC"))
                .rows(new String[] { "UPDATE shortcut SET is_deleted=false WHERE" },
                        row(MEMBER_SHORTCUT, OTHER_USER, "PRIVATE"))
                .rows(PARENT_LOOKUP + "folder", row((Object) null));

        List<RestoredFile> restored = restore(jdbc, folderRequest(), false, null);

        assertEquals(List.of(
                new RestoredFile(ITEM, FileType.FOLDER, USER, "alice", VisibilityType.PRIVATE),
                new RestoredFile(SUBFOLDER, FileType.FOLDER, OTHER_USER, "bob", VisibilityType.PRIVATE),
                new RestoredFile(MEMBER_NETWORK, FileType.NETWORK, USER, "alice", VisibilityType.PUBLIC),
                new RestoredFile(MEMBER_SHORTCUT, FileType.SHORTCUT, OTHER_USER, "bob", VisibilityType.PRIVATE)),
                restored);
    }

    /**
     * An item inside the folder that was trashed on its own, before the folder was, is a root in its
     * own right. Restoring the folder must leave it in the bin — so every member statement selects on
     * the member flags, and the walk down the tree does not pass through a folder that is itself a root.
     */
    @Test
    public void testFolderRestoreTouchesMembersOnly() throws Exception {
        FakeJdbc jdbc = folderGroup();
        restore(jdbc, folderRequest(), true, Permissions.WRITE);

        String memberFlags = "is_deleted = true AND show_in_trash = false";
        for (String table : new String[] { "folder", "network", "shortcut" }) {
            List<FakeJdbc.Issued> members =
                    jdbc.issued("UPDATE " + table + " SET is_deleted=false WHERE");
            assertEquals(table + " members are restored in one statement", 1, members.size());
            assertTrue(table + " member restore must select on the member flags",
                    members.get(0).contains(memberFlags));
        }
        assertTrue("the walk must stop at folders that are roots themselves",
                jdbc.issued(GROUP_WALK).get(0).contains("f.is_deleted = true AND f.show_in_trash = false"));
        // Networks and shortcuts are found by parent, across the whole group at once.
        assertEquals(List.of((Object) ITEM, SUBFOLDER),
                jdbc.issued("UPDATE network SET is_deleted=false WHERE").get(0).arrayBind(1));
    }

    /**
     * Restoring is not modifying. The root gives up its trash time and nothing else changes: a restore
     * that stamped modification_time — as it used to, on the root and on every member — left a whole
     * restored folder claiming it had been modified just now, and the real time was gone for good.
     */
    @Test
    public void testRestoreClearsTheTrashTimeAndLeavesModificationTimeAlone() throws Exception {
        FakeJdbc jdbc = folderGroup();
        restore(jdbc, folderRequest(), true, Permissions.WRITE);

        for (FakeJdbc.Issued i : jdbc.issued()) {
            assertFalse("restore must not touch modification_time: " + i.sql(), i.contains("modification_time"));
        }
        List<FakeJdbc.Issued> root = jdbc.issued("UPDATE folder SET is_deleted=false, show_in_trash=false");
        assertEquals(1, root.size());
        assertTrue("the root is no longer in the trash, so it has no trash time",
                root.get(0).contains("trashed_at=NULL"));
        assertEquals("only a root has a trash time to clear", 1, jdbc.issued("trashed_at").size());
    }

    /** The group has to be read before the root's flags change, or the walk finds nothing. */
    @Test
    public void testGroupIsReadBeforeItsFlagsAreCleared() throws Exception {
        FakeJdbc jdbc = folderGroup();
        restore(jdbc, folderRequest(), true, Permissions.WRITE);
        assertTrue(jdbc.indexOf(GROUP_WALK) < jdbc.indexOf("UPDATE folder SET is_deleted=false"));
    }

    // ── purge acts only on the caller's own trash roots ───────────────────────

    /**
     * Purge used to check only that the caller was signed in, so anyone who knew the id of a trashed
     * item could permanently delete it.
     */
    @Test
    public void testPurgeOfAnIdThatIsNotTheCallersTrashRootDeletesNothing() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        PostgresTrashDAO dao = new PostgresTrashDAO(jdbc.connection());

        assertThrows(ObjectNotFoundException.class,
                () -> dao.permanentlyDeleteTrashedItem(ITEM, FileType.NETWORK, USER));

        assertTrue("nothing may be deleted", jdbc.issued("DELETE").isEmpty());
        assertEquals("ownership is checked against the caller", USER, jdbc.issued().get(0).binds().get(2));
    }

    @Test
    public void testTrashRootTypeIsResolvedForTheCallerOnly() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        assertNull(new PostgresTrashDAO(jdbc.connection()).getTrashRootType(ITEM, USER));

        FakeJdbc.Issued lookup = jdbc.issued().get(0);
        // One arm per table, each restricted to the caller's roots.
        assertEquals(3, lookup.sql().split("owneruuid=\\? AND is_deleted = true AND show_in_trash = true", -1).length - 1);
        assertEquals(USER, lookup.binds().get(2));
        assertEquals(USER, lookup.binds().get(4));
        assertEquals(USER, lookup.binds().get(6));
    }

    /** A network root goes together with the rows that reference it, which would otherwise block it. */
    @Test
    public void testPurgingANetworkRemovesItsMembershipsAndWorkspaceEntriesFirst() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows(new String[] { "FROM network", OWNED_ROOT_CHECK }, row(ITEM));

        PurgeResult result = new PostgresTrashDAO(jdbc.connection())
                .permanentlyDeleteTrashedItem(ITEM, FileType.NETWORK, USER);

        int memberships = jdbc.indexOf("DELETE FROM user_network_membership");
        int workspaces = jdbc.indexOf("DELETE FROM cyweb_workspace_network");
        int network = jdbc.indexOf("DELETE FROM network");
        assertTrue(memberships >= 0 && workspaces >= 0);
        assertTrue(network > memberships && network > workspaces);
        assertEquals(List.of(ITEM), result.purged().networks());
        assertTrue(result.released().isEmpty());
    }

    // ── purging a folder ──────────────────────────────────────────────────────

    /** A folder root with a member subfolder, a member network and a member shortcut, for purging. */
    private static FakeJdbc folderGroupToPurge() {
        return new FakeJdbc()
                .rows(new String[] { "FROM folder", OWNED_ROOT_CHECK }, row(ITEM))
                .rows(GROUP_WALK, row(ITEM), row(SUBFOLDER))
                .rows("SELECT \"UUID\" FROM network WHERE parent = ANY(?)", row(MEMBER_NETWORK))
                .rows("DELETE FROM shortcut WHERE parent = ANY(?)", row(MEMBER_SHORTCUT));
    }

    @Test
    public void testFolderPurgeReportsEverythingItRemoved() throws Exception {
        FakeJdbc jdbc = folderGroupToPurge();

        PurgeResult result = new PostgresTrashDAO(jdbc.connection())
                .permanentlyDeleteTrashedItem(ITEM, FileType.FOLDER, USER);

        // Reported so the caller can clear the search documents and the networks' data directories.
        assertEquals(List.of(ITEM, SUBFOLDER), result.purged().folders());
        assertEquals(List.of(MEMBER_NETWORK), result.purged().networks());
        assertEquals(List.of(MEMBER_SHORTCUT), result.purged().shortcuts());
    }

    /**
     * Whatever is parented in the group without being a member of it is moved out before any folder
     * is deleted. A subfolder or shortcut trashed on its own earlier would otherwise fail the delete on
     * its parent foreign key, and a network trashed on its own would be left pointing at nothing.
     */
    @Test
    public void testFolderPurgeMovesOutNonMembersBeforeDeletingFolders() throws Exception {
        FakeJdbc jdbc = folderGroupToPurge();
        new PostgresTrashDAO(jdbc.connection()).permanentlyDeleteTrashedItem(ITEM, FileType.FOLDER, USER);

        int deleteFolders = jdbc.indexOf("DELETE FROM folder WHERE");
        for (String table : new String[] { "folder", "network", "shortcut" }) {
            List<FakeJdbc.Issued> detach = jdbc.issued("UPDATE " + table + " SET parent=NULL",
                    "is_deleted = false OR show_in_trash = true");
            assertEquals("non-members of " + table + " are moved out", 1, detach.size());
            assertTrue(jdbc.indexOf("UPDATE " + table + " SET parent=NULL") < deleteFolders);
        }
    }

    /**
     * Networks in the group that belong to someone else are handed back to their owner, not deleted.
     * The forced delete now refuses a folder holding other people's networks, so only folders trashed
     * before that rule can still carry any — and those must not be destroyed on another user's say-so.
     */
    @Test
    public void testFolderPurgeReleasesOtherOwnersNetworksInsteadOfDeletingThem() throws Exception {
        UUID theirs = UUID.fromString("88888888-8888-8888-8888-888888888888");
        FakeJdbc jdbc = folderGroupToPurge()
                .rows("UPDATE network SET is_deleted=false, parent=NULL", row(theirs, OTHER_USER, "PRIVATE"))
                .rows(OWNER_NAMES, row(OTHER_USER, "bob"));

        PurgeResult result = new PostgresTrashDAO(jdbc.connection())
                .permanentlyDeleteTrashedItem(ITEM, FileType.FOLDER, USER);

        FakeJdbc.Issued release = jdbc.issued("UPDATE network SET is_deleted=false, parent=NULL").get(0);
        assertTrue("only networks of other owners are released", release.contains("owneruuid <> ?"));
        assertEquals("compared with the owner of the folder being purged", USER, release.binds().get(2));
        assertFalse("a network handed back keeps its modification time", release.contains("modification_time"));
        assertTrue("released before the remaining members are collected for deletion",
                jdbc.indexOf("UPDATE network SET is_deleted=false, parent=NULL")
                        < jdbc.indexOf("SELECT \"UUID\" FROM network WHERE parent = ANY(?)"));

        assertEquals(List.of(new RestoredFile(theirs, FileType.NETWORK, OTHER_USER, "bob", VisibilityType.PRIVATE)),
                result.released());
        assertFalse("a released network is not reported as purged", result.purged().networks().contains(theirs));
    }

    // ── emptying the bin ──────────────────────────────────────────────────────

    /**
     * Emptying the bin purges the caller's trash roots, one at a time. It used to delete every row of
     * theirs with is_deleted = true, which also destroyed rows that are soft-deleted without being in
     * the bin — networks deleted through the v2 API.
     */
    @Test
    public void testEmptyingTheBinPurgesRootsAndNothingElse() throws Exception {
        FakeJdbc jdbc = new FakeJdbc()
                .rows("SELECT \"UUID\" FROM network WHERE owneruuid=?", row(ITEM));

        PurgeResult result = new PostgresTrashDAO(jdbc.connection()).permanentlyDeleteAllTrashedItemsOfUser(USER);

        for (String table : new String[] { "folder", "network", "shortcut" }) {
            List<FakeJdbc.Issued> roots = jdbc.issued("SELECT \"UUID\" FROM " + table + " WHERE owneruuid=?");
            assertEquals(1, roots.size());
            assertTrue("only trash roots are selected for " + table,
                    roots.get(0).contains("is_deleted = true AND show_in_trash = true"));
        }
        for (FakeJdbc.Issued delete : jdbc.issued("DELETE FROM")) {
            assertFalse("no delete may be scoped by owner and is_deleted alone: " + delete.sql(),
                    delete.contains("owneruuid"));
        }
        assertEquals(List.of(ITEM), result.purged().networks());
    }

    @Test
    public void testEmptyingAnEmptyBinDeletesNothing() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        PurgeResult result = new PostgresTrashDAO(jdbc.connection()).permanentlyDeleteAllTrashedItemsOfUser(USER);
        assertTrue(result.isEmpty());
        assertTrue(jdbc.issued("DELETE").isEmpty());
    }

    // ── a restore racing a permanent delete ───────────────────────────────────

    /**
     * The root passed validation and was then purged before this request reached it — the retention
     * sweep locks a root, deletes it, and only then lets a waiting restore proceed. The restore must
     * fail as a whole rather than report success for an item that no longer exists.
     */
    @Test
    public void testRestoreFailsWhenTheRootVanishedAfterValidation() {
        // Validation finds the root; the update that should clear its flags then matches no row.
        FakeJdbc jdbc = new FakeJdbc().rows(new String[] { "FROM network", OWNED_ROOT_CHECK }, row(ITEM));

        ObjectNotFoundException e = assertThrows(ObjectNotFoundException.class,
                () -> restore(jdbc, networkRequest(), false, null));

        assertTrue(e.getMessage().contains(ITEM.toString()));
        assertTrue("placement must not run for a restore that failed", jdbc.issued(PARENT_LOOKUP).isEmpty());
    }

    // ── retention ─────────────────────────────────────────────────────────────

    private static final java.sql.Timestamp CUTOFF = java.sql.Timestamp.valueOf("2026-10-13 03:15:00");
    private static final String EXPIRED_ROOT = "is_deleted = true AND show_in_trash = true AND trashed_at < ?";

    /**
     * Retention looks at trash roots only, of every owner, oldest first. A member has no age of its
     * own — it goes when its root goes — and a row that is soft-deleted without being in the bin is
     * not retention's to touch.
     */
    @Test
    public void testExpiredRootsAreListedOldestFirstAcrossAllThreeTables() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows("ORDER BY 4, 1 LIMIT ?",
                row(SUBFOLDER, "FOLDER", OTHER_USER, CUTOFF),
                row(ITEM, "NETWORK", USER, CUTOFF),
                row(MEMBER_SHORTCUT, "SHORTCUT", USER, CUTOFF));

        List<org.ndexbio.common.models.dao.TrashRoot> roots =
                new PostgresTrashDAO(jdbc.connection()).listExpiredTrashRoots(CUTOFF, 25);

        assertEquals(List.of(
                new org.ndexbio.common.models.dao.TrashRoot(SUBFOLDER, FileType.FOLDER, OTHER_USER),
                new org.ndexbio.common.models.dao.TrashRoot(ITEM, FileType.NETWORK, USER),
                new org.ndexbio.common.models.dao.TrashRoot(MEMBER_SHORTCUT, FileType.SHORTCUT, USER)), roots);

        FakeJdbc.Issued listing = jdbc.issued().get(0);
        for (String table : new String[] { "folder", "network", "shortcut" }) {
            assertTrue("only expired trash roots of " + table,
                    listing.contains("FROM " + table + " WHERE " + EXPIRED_ROOT));
        }
        assertFalse("retention is not scoped to one owner", listing.contains("owneruuid ="));
        assertEquals("the same cutoff for every table, then the limit",
                List.of((Object) CUTOFF, CUTOFF, CUTOFF, 25), List.copyOf(listing.binds().values()));
    }

    @Test
    public void testExpiredRootsAreCountedWithTheSamePredicate() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows("SELECT count(*)", row(7L));

        assertEquals(7L, new PostgresTrashDAO(jdbc.connection()).countExpiredTrashRoots(CUTOFF));

        String sql = jdbc.issued().get(0).sql();
        assertEquals(3, sql.split(java.util.regex.Pattern.quote(EXPIRED_ROOT), -1).length - 1);
    }

    /**
     * Time passes between listing a root and purging it, and its owner may have restored it — or
     * restored it and trashed it again a moment ago. So the purge first locks the row and checks,
     * under the lock, that it is still a trash root from before the cutoff.
     */
    @Test
    public void testExpiredRootIsLockedAndRecheckedBeforeItIsPurged() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows("FOR UPDATE", row(USER));

        PurgeResult result = new PostgresTrashDAO(jdbc.connection()).purgeExpiredTrashRoot(
                new org.ndexbio.common.models.dao.TrashRoot(ITEM, FileType.NETWORK, USER), CUTOFF);

        FakeJdbc.Issued lock = jdbc.issued().get(0);
        assertTrue("the lock comes first and re-checks the root is still expired",
                lock.contains("FROM network WHERE \"UUID\"=? AND " + EXPIRED_ROOT + " FOR UPDATE"));
        assertEquals(List.of((Object) ITEM, CUTOFF), List.copyOf(lock.binds().values()));
        assertTrue(jdbc.indexOf("DELETE FROM network") > 0);
        assertEquals(List.of(ITEM), result.purged().networks());
    }

    /** Restored, purged or re-trashed since it was listed: nothing is deleted and the caller is told. */
    @Test
    public void testARootThatIsNoLongerExpiredIsLeftAlone() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();   // the locking query finds no matching row

        assertNull(new PostgresTrashDAO(jdbc.connection()).purgeExpiredTrashRoot(
                new org.ndexbio.common.models.dao.TrashRoot(ITEM, FileType.FOLDER, USER), CUTOFF));

        assertEquals("nothing but the locking query may run", 1, jdbc.issued().size());
    }

    /**
     * Which member networks are deleted and which are handed back depends on who owns the root. That
     * is read from the locked row, not taken from the listing made earlier.
     */
    @Test
    public void testRetentionPurgesOnBehalfOfTheOwnerReadUnderTheLock() throws Exception {
        FakeJdbc jdbc = new FakeJdbc()
                .rows("FOR UPDATE", row(USER))
                .rows(GROUP_WALK, row(ITEM));

        new PostgresTrashDAO(jdbc.connection()).purgeExpiredTrashRoot(
                new org.ndexbio.common.models.dao.TrashRoot(ITEM, FileType.FOLDER, OTHER_USER), CUTOFF);

        FakeJdbc.Issued release = jdbc.issued("UPDATE network SET is_deleted=false, parent=NULL").get(0);
        assertEquals("networks of anyone but the root's real owner are handed back", USER, release.binds().get(2));
    }

    /**
     * The sweep lock is tied to the transaction. Connections are pooled, so a session-level lock
     * would stay held on a connection that has gone back to the pool.
     */
    @Test
    public void testSweepLockIsHeldByTheTransactionNotTheSession() throws Exception {
        FakeJdbc held = new FakeJdbc().rows("pg_try_advisory_xact_lock", row(true));
        assertTrue(new PostgresTrashDAO(held.connection()).tryLockRetentionSweep());
        assertTrue(held.issued().get(0).contains("SELECT pg_try_advisory_xact_lock(?)"));
        assertEquals(PostgresTrashDAO.RETENTION_SWEEP_LOCK_KEY, held.issued().get(0).binds().get(1));

        FakeJdbc taken = new FakeJdbc().rows("pg_try_advisory_xact_lock", row(false));
        assertFalse("another sweep holds it", new PostgresTrashDAO(taken.connection()).tryLockRetentionSweep());
    }

    // ── trashed networks report certification like every other listing ────────
    //
    // listTrashedItemsOfUser was the one network-bearing listing whose projection never selected
    // certified, so trashed networks silently omitted isCertified while every other listing reported
    // it. Now that the mapper reads the column with a plain rs.getBoolean, dropping it again would
    // report "not certified" for every trashed network instead of failing, so the select list is what
    // has to be pinned. doi is asserted alongside because isCertified carries no meaning without it.
    @Test
    public void testTrashListingSqlSelectsCertifiedAndDoi() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();

        new PostgresTrashDAO(jdbc.connection()).listTrashedItemsOfUser(USER);

        String networkSql = jdbc.issued().get(1).sql();  // folders, networks, shortcuts
        assertTrue("trash listing must select certified, or trashed networks report isCertified=false",
                networkSql.contains("certified"));
        assertTrue("trash listing must select ndexdoi — isCertified is meaningless without it",
                networkSql.contains("ndexdoi"));
    }

    /**
     * A bin entry has two dates and they are not interchangeable. modificationTime is when the content
     * last changed, the same as in every other listing. trashedAt is when the item was trashed: what
     * its owner needs to see in the bin, and what the retention period counts from. The listing used
     * to have only one of them, because trashing overwrote the modification time.
     */
    @Test
    public void testTrashListingReportsBothWhenAnItemWasModifiedAndWhenItWasTrashed() throws Exception {
        java.sql.Timestamp modified = java.sql.Timestamp.valueOf("2026-03-04 05:06:07");
        java.sql.Timestamp trashed = java.sql.Timestamp.valueOf("2026-11-12 13:14:15");
        // Folder and shortcut rows are read by position; the network row is read by name, which
        // FakeJdbc does not script, so no network row is returned here.
        FakeJdbc jdbc = new FakeJdbc()
                .rows("FROM folder", row(ITEM, "a folder", modified, "alice", "its description", trashed))
                .rows("FROM shortcut", row(MEMBER_SHORTCUT, "a shortcut", modified, "alice", "NETWORK", MEMBER_NETWORK, trashed));

        List<org.ndexbio.model.object.FileItemSummary> listed =
                new PostgresTrashDAO(jdbc.connection()).listTrashedItemsOfUser(USER);

        assertEquals("folders, networks, shortcuts", 3, jdbc.issued().size());
        for (FakeJdbc.Issued listing : jdbc.issued()) {
            assertTrue(listing.sql(), listing.contains("SELECT \"UUID\", name, modification_time, updated_by"));
            assertTrue(listing.sql(), listing.contains("trashed_at FROM"));
        }
        assertEquals(2, listed.size());
        for (org.ndexbio.model.object.FileItemSummary entry : listed) {
            assertEquals("last modified, not trashed: " + entry.getType(), modified, entry.getModificationTime());
            assertEquals("trashed: " + entry.getType(), trashed, entry.getTrashedAt());
        }
    }
}
