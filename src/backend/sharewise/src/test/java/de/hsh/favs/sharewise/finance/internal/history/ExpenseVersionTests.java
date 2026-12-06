package de.hsh.favs.sharewise.finance.internal.history;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Cross-row invariants of a stored expense version and its journal subject (WRT-03). */
class ExpenseVersionTests {

    private static final UUID GROUP = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID KEY = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID FIRST = UUID.fromString("00000000-0000-7000-8000-00000000000a");
    private static final UUID SECOND = UUID.fromString("00000000-0000-7000-8000-00000000000b");
    private static final UUID THIRD = UUID.fromString("00000000-0000-7000-8000-00000000000c");
    private static final UUID FOURTH = UUID.fromString("00000000-0000-7000-8000-00000000000d");

    @Test
    void onlyThePayerCanAuthorTheMonetaryChange() {
        ExpenseChange change = new ExpenseChange(version(1, false, List.of(share(SECOND, 1))), ChangeKind.CREATE);
        change.requireAuthor(FIRST);
        assertThrows(IllegalStateException.class, () -> change.requireAuthor(SECOND));
    }

    @Test
    void canonicalSharesUseUnsignedUuidOrderAcrossSignedBoundaries() {
        UUID low = new UUID(0, 0);
        UUID high = new UUID(Long.MIN_VALUE, 0);
        UUID lowHalfHigh = new UUID(0, Long.MIN_VALUE);
        List<Allocation> expected = List.of(share(low, 3), share(lowHalfHigh, 2), share(high, 5));
        ExpenseVersion value = version(10, false, List.of(share(high, 5), share(lowHalfHigh, 2), share(low, 3)));
        assertEquals(expected, value.shares());
        assertEquals(expected, value.tombstoneAt(new FinancialRevision(2)).shares());
    }

    @Test
    void keepsSharesInCanonicalParticipantOrderAndImmutable() {
        List<Allocation> input = new ArrayList<>(List.of(share(THIRD, 0), share(FIRST, 7), share(SECOND, 3)));
        ExpenseVersion version = version(10, false, input);
        List<Allocation> canonical = List.of(share(FIRST, 7), share(SECOND, 3), share(THIRD, 0));
        assertEquals(canonical, version.shares());
        assertEquals(version, version(10, false, List.of(share(SECOND, 3), share(THIRD, 0), share(FIRST, 7))));
        input.clear();
        assertEquals(canonical, version.shares(), "Defensive copy");
        assertThrows(UnsupportedOperationException.class, () -> version.shares().add(share(FIRST, 1)));
    }

    @Test
    void acceptsZeroSharesMaximumAmountsAndUnvalidatedStoredTexts() {
        ExpenseVersion version = new ExpenseVersion(GROUP, KEY, new FinancialRevision(Long.MAX_VALUE), FIRST,
                " \u0000legacy\u202e ", null, new ExpenseAmount(ExpenseAmount.MAX_VALUE), SplitStrategy.FIXED, false,
                List.of(share(FIRST, ExpenseAmount.MAX_VALUE), share(SECOND, 0)));
        assertNull(version.description());
        assertEquals(" \u0000legacy\u202e ", version.name(), "Stored texts are not normalized or re-validated");
    }

    @Test
    void rejectsVersionsViolatingCrossRowInvariants() {
        assertThrows(IllegalArgumentException.class, () -> version(1, false, List.of()));
        assertThrows(IllegalArgumentException.class, () -> version(2, false, List.of(share(FIRST, 1), share(FIRST, 1))));
        assertThrows(IllegalArgumentException.class, () -> version(3, false, List.of(share(FIRST, 1), share(SECOND, 1))));
        assertThrows(IllegalArgumentException.class, () -> version(1, false, List.of(share(FIRST, 1), share(SECOND, 1))));
        assertThrows(IllegalArgumentException.class, () -> version(0, false, List.of(share(FIRST, 0))));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseVersion(GROUP, KEY, new FinancialRevision(0),
                FIRST, "Pizza", null, new ExpenseAmount(1), SplitStrategy.EQUAL, false, List.of(share(FIRST, 1))));
    }

    @Test
    void sumsSharesWithoutIntegerOverflow() {
        // These shares sum to MAX_VALUE + 2^32: int arithmetic would wrap around to exactly the total.
        assertThrows(IllegalArgumentException.class, () -> version(ExpenseAmount.MAX_VALUE, false,
                List.of(share(FIRST, ExpenseAmount.MAX_VALUE), share(SECOND, ExpenseAmount.MAX_VALUE),
                        share(THIRD, ExpenseAmount.MAX_VALUE), share(FOURTH, 2))));
    }

    @Test
    void rejectsMissingRequiredValues() {
        ExpenseAmount total = new ExpenseAmount(1);
        List<Allocation> shares = List.of(share(FIRST, 1));
        FinancialRevision revision = new FinancialRevision(1);
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(null, KEY, revision, FIRST, "n", null,
                total, SplitStrategy.EQUAL, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, null, revision, FIRST, "n", null,
                total, SplitStrategy.EQUAL, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, null, FIRST, "n", null,
                total, SplitStrategy.EQUAL, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, revision, null, "n", null,
                total, SplitStrategy.EQUAL, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, revision, FIRST, null, null,
                total, SplitStrategy.EQUAL, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, revision, FIRST, "n", null,
                null, SplitStrategy.EQUAL, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, revision, FIRST, "n", null,
                total, null, false, shares));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, revision, FIRST, "n", null,
                total, SplitStrategy.EQUAL, false, null));
        assertThrows(NullPointerException.class, () -> new ExpenseVersion(GROUP, KEY, revision, FIRST, "n", null,
                total, SplitStrategy.EQUAL, false, Arrays.asList(share(FIRST, 1), null)));
        assertThrows(NullPointerException.class, () -> new Allocation(null, total));
        assertThrows(NullPointerException.class, () -> new Allocation(FIRST, null));
    }

    @Test
    void tombstoneCopiesTheLiveVersionAtTheDeletionRevision() {
        ExpenseVersion live = new ExpenseVersion(GROUP, KEY, new FinancialRevision(3), FIRST, "Pizza", "Friday",
                new ExpenseAmount(10), SplitStrategy.EQUAL, false, List.of(share(FIRST, 5), share(SECOND, 5)));
        ExpenseVersion tombstone = live.tombstoneAt(new FinancialRevision(8));
        assertEquals(new ExpenseVersion(GROUP, KEY, new FinancialRevision(8), FIRST, "Pizza", "Friday",
                new ExpenseAmount(10), SplitStrategy.EQUAL, true, live.shares()), tombstone);
        assertThrows(IllegalStateException.class, () -> tombstone.tombstoneAt(new FinancialRevision(9)));
        assertThrows(IllegalArgumentException.class, () -> live.tombstoneAt(new FinancialRevision(3)));
        assertThrows(IllegalArgumentException.class, () -> live.tombstoneAt(new FinancialRevision(2)));
    }

    @Test
    void journalKindIsDeleteExactlyForDeletedVersions() {
        ExpenseVersion live = version(1, false, List.of(share(FIRST, 1)));
        ExpenseVersion deleted = version(1, true, List.of(share(FIRST, 1)));
        for (ChangeKind kind : ChangeKind.values()) {
            if (kind == ChangeKind.DELETE) {
                assertThrows(IllegalArgumentException.class, () -> new ExpenseChange(live, kind));
                assertEquals(deleted, new ExpenseChange(deleted, kind).version());
            } else {
                assertEquals(kind, new ExpenseChange(live, kind).kind());
                assertThrows(IllegalArgumentException.class, () -> new ExpenseChange(deleted, kind));
            }
        }
        assertThrows(NullPointerException.class, () -> new ExpenseChange(null, ChangeKind.CREATE));
        assertThrows(NullPointerException.class, () -> new ExpenseChange(live, null));
        assertTrue(FinancialChange.class.isSealed());
    }

    private static ExpenseVersion version(int total, boolean deleted, List<Allocation> shares) {
        return new ExpenseVersion(GROUP, KEY, new FinancialRevision(1), FIRST, "Pizza", null, new ExpenseAmount(total),
                SplitStrategy.EQUAL, deleted, shares);
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }
}
