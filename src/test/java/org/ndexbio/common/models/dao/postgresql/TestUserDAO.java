package org.ndexbio.common.models.dao.postgresql;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.UUID;

import org.junit.Test;
import org.ndexbio.model.exceptions.NdexException;

/**
 * Deleting an account and giving that account a network must not both succeed (review of issue
 * #236).
 *
 * <p>The two requests agree on one row: the account's, in {@code ndex_user}. A transfer of ownership
 * locks it {@code FOR KEY SHARE} before its first write ({@code UserDAO.lockLiveUser}, reached
 * through {@code NetworkDAO.lockLiveUser}), and a delete locks it {@code FOR UPDATE} before it looks
 * for networks the user owns. Whichever comes second waits for the first: the delete then finds the
 * network and is refused, or the transfer then finds no live account.</p>
 *
 * <p>{@code FakeJdbc} executes no SQL. These tests show which statements are issued and in what
 * order. That the two locks conflict, and that each request then sees what the other committed, is
 * covered by {@code docker/test/groups/40-permissions.sh}.</p>
 */
public class TestUserDAO {

    private static final UUID USER = UUID.fromString("55555555-5555-5555-5555-555555555555");

    private static final String LOCK = "select 1 from ndex_user where \"UUID\" = ? for update";
    private static final String OWNS_A_NETWORK = "from network where owneruuid = ?";

    @Test
    public void deleteLocksTheAccountRowBeforeItLooksForNetworksTheUserOwns() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();

        new UserDAO(jdbc.connection()).deleteUserById(USER);

        List<FakeJdbc.Issued> issued = jdbc.issued();
        assertEquals("the lock is the first statement", LOCK, issued.get(0).sql());
        assertEquals(USER, issued.get(0).binds().get(1));
        int check = jdbc.indexOf(OWNS_A_NETWORK);
        int markDeleted = jdbc.indexOf("update ndex_user set is_deleted = true");
        assertTrue("the check for owned networks must come after the lock", check > 0);
        assertTrue("and the account is marked deleted after the check", markDeleted > check);
        assertEquals("the caller commits", 0, jdbc.commits());
    }

    /**
     * What a delete finds after it has waited for a transfer to this user: a network. It is refused,
     * and nothing but the lock and the check has been issued.
     */
    @Test
    public void deleteIsRefusedWhenTheUserOwnsANetwork() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows(OWNS_A_NETWORK, FakeJdbc.row(1));

        NdexException refused = assertThrows(NdexException.class,
                () -> new UserDAO(jdbc.connection()).deleteUserById(USER));

        assertEquals("Cannot orphan networks", refused.getMessage());
        assertEquals(2, jdbc.issued().size());
        assertEquals(LOCK, jdbc.issued().get(0).sql());
    }

    /** The other side of the protocol: the lock a request takes on the account it gives a network to. */
    @Test
    public void lockLiveUserTakesTheLockADeleteWaitsFor() throws Exception {
        FakeJdbc jdbc = new FakeJdbc().rows("FROM ndex_user", FakeJdbc.row("bob"));

        assertEquals("bob", UserDAO.lockLiveUser(jdbc.connection(), USER));

        String sql = jdbc.issued().get(0).sql();
        assertTrue("only a live account: " + sql, sql.contains("is_deleted = false"));
        assertTrue("FOR KEY SHARE conflicts with the delete's FOR UPDATE: " + sql, sql.endsWith("FOR KEY SHARE"));
    }
}
