package de.hsh.favs.sharewise.finance.internal.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Command validation (PRJ-T02). */
class FinanceProjectionCommandTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID USER = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Test
    void activationRequiresAGroup() {
        assertEquals(GROUP, new ActivateFinancialGroup(GROUP).groupId());
        assertThrows(NullPointerException.class, () -> new ActivateFinancialGroup(null));
    }

    @Test
    void membershipChangeRejectsMissingFields() {
        assertThrows(NullPointerException.class, () -> new ApplyMembershipChange(null, USER, 1, MembershipState.ACTIVE));
        assertThrows(NullPointerException.class, () -> new ApplyMembershipChange(GROUP, null, 1, MembershipState.ACTIVE));
        assertThrows(NullPointerException.class, () -> new ApplyMembershipChange(GROUP, USER, 1, null));
    }

    @Test
    void membershipChangeRequiresAPositiveRevisionUpToTheMaximum() {
        for (long invalid : new long[] {0, -1, Long.MIN_VALUE}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ApplyMembershipChange(GROUP, USER, invalid, MembershipState.ACTIVE));
        }
        assertEquals(1, new ApplyMembershipChange(GROUP, USER, 1, MembershipState.REMOVED).membershipRevision());
        assertEquals(new FinancialActor(GROUP, USER, MembershipState.REMOVED, Long.MAX_VALUE),
                new ApplyMembershipChange(GROUP, USER, Long.MAX_VALUE, MembershipState.REMOVED).resultingActor());
    }
}
