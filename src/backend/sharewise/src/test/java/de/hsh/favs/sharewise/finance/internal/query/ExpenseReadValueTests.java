package de.hsh.favs.sharewise.finance.internal.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Invariants of the Expense read values and the actor-set rule (QRY-E05) on which the projections rely. */
class ExpenseReadValueTests {

    /** Canonical lexical order puts {@code 1…} first; Java's signed {@code UUID.compareTo} puts {@code 8…} first. */
    private static final UUID LOW = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID HIGH = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final UUID MIDDLE = UUID.fromString("40000000-0000-4000-8000-000000000001");
    private static final UUID KEY = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final Instant RECORDED = Instant.parse("2026-03-04T05:06:07.123456Z");

    @Test
    void changeMetadataDescribesAPositiveRevision() {
        assertThrows(IllegalArgumentException.class, () -> new ChangeMetadata(LOW, new FinancialRevision(0), RECORDED));
        assertThrows(NullPointerException.class, () -> new ChangeMetadata(LOW, new FinancialRevision(1), null));
        assertEquals(RECORDED, new ChangeMetadata(LOW, new FinancialRevision(1), RECORDED).createdAt());
    }

    @Test
    void aSummaryHasAPositiveTotalAndAtLeastOneParticipantAndKeepsStoredTexts() {
        assertThrows(IllegalArgumentException.class, () -> summary(KEY, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> summary(KEY, 1, 100, 0));
        // Stored texts are not checked against the input policy, and a missing description stays null.
        ExpenseSummary stored = new ExpenseSummary(KEY, change(1), LOW, "  ", null, new ExpenseAmount(1),
                SplitStrategy.FIXED, 1);
        assertEquals("  ", stored.name());
        assertEquals(null, stored.description());
    }

    @Test
    void aListIsOrderedByDescendingChangeRevision() {
        ExpenseSummary older = summary(UUID.randomUUID(), 2, 100, 1);
        ExpenseSummary newer = summary(UUID.randomUUID(), 5, 100, 1);
        assertEquals(List.of(newer, older), new ExpenseList(List.of(newer, older), List.of()).items());
        assertThrows(IllegalArgumentException.class, () -> new ExpenseList(List.of(older, newer), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseList(List.of(older, older), List.of()));
    }

    @Test
    void aDetailKeepsStoredSharesInCanonicalOrderAndRequiresThemToMatchTheSummary() {
        // A zero share and a remainder the current equal split would give to the lowest ID.
        List<Allocation> stored = List.of(share(HIGH, 34), share(MIDDLE, 0), share(LOW, 33));
        ExpenseDetail detail = new ExpenseDetail(summary(KEY, 1, 67, 3), stored, List.of());
        assertEquals(List.of(share(LOW, 33), share(MIDDLE, 0), share(HIGH, 34)), detail.shares());

        assertThrows(IllegalArgumentException.class, () -> new ExpenseDetail(summary(KEY, 1, 67, 2), stored, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseDetail(summary(KEY, 1, 68, 3), stored, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseDetail(summary(KEY, 1, 67, 1), List.of(),
                List.of()));
    }

    @Test
    void anActorSetHoldsReferencedActorsAndARetainedCallerOnceInCanonicalOrder() {
        UUID caller = UUID.fromString("50000000-0000-4000-8000-000000000001");
        UUID uninvolved = UUID.fromString("60000000-0000-4000-8000-000000000001");
        List<ActorReference> retained = List.of(active(HIGH), removed(LOW), active(MIDDLE), removed(caller),
                active(uninvolved));

        assertEquals(List.of(removed(LOW), removed(caller), active(HIGH)),
                ActorSets.select(retained, List.of(HIGH, LOW, HIGH, LOW), caller));
        // A caller without an actor is omitted rather than reported as active.
        assertEquals(List.of(active(MIDDLE)), ActorSets.select(retained, Set.of(MIDDLE), UUID.randomUUID()));
        assertEquals(List.of(), ActorSets.select(retained, List.of(), UUID.randomUUID()));
        assertEquals(List.of(active(MIDDLE)), ActorSets.select(retained, List.of(), MIDDLE));
        // A reference without a retained actor contradicts the schema's actor references.
        assertThrows(IllegalStateException.class, () -> ActorSets.select(retained, List.of(UUID.randomUUID()), LOW));
    }

    private static ExpenseSummary summary(UUID key, long revision, int total, int participants) {
        return new ExpenseSummary(key, change(revision), LOW, "Lunch", null, new ExpenseAmount(total),
                SplitStrategy.EQUAL, participants);
    }

    private static ChangeMetadata change(long revision) {
        return new ChangeMetadata(LOW, new FinancialRevision(revision), RECORDED);
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    private static ActorReference active(UUID user) {
        return new ActorReference(user, MembershipState.ACTIVE);
    }

    private static ActorReference removed(UUID user) {
        return new ActorReference(user, MembershipState.REMOVED);
    }
}
