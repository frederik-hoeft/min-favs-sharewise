package de.hsh.favs.sharewise.finance.internal.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupLookup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Invariants of the read values that every read operation relies on. */
class ReadValueTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Test
    void anExplicitBoundExceedsOnlyALowerHead() {
        FinancialRevision three = new FinancialRevision(3);
        assertFalse(RevisionBound.current().exceeds(new FinancialRevision(0)));
        assertFalse(RevisionBound.at(new FinancialRevision(0)).exceeds(new FinancialRevision(0)));
        assertFalse(RevisionBound.at(three).exceeds(three));
        assertTrue(RevisionBound.at(three).exceeds(new FinancialRevision(2)));
        assertEquals(Optional.empty(), RevisionBound.current().maximum());
        assertThrows(NullPointerException.class, () -> RevisionBound.at(null));
        assertThrows(NullPointerException.class, () -> RevisionBound.current().exceeds(null));
    }

    @Test
    void aSnapshotIsNeverProvisioning() {
        assertThrows(IllegalArgumentException.class, () ->
                new FinancialSnapshot(GROUP, new FinancialRevision(0), FinancialGroupState.PROVISIONING));
        for (FinancialGroupState state : new FinancialGroupState[] {
            FinancialGroupState.OPEN, FinancialGroupState.CLOSED, FinancialGroupState.ARCHIVED}) {
            assertEquals(state, new FinancialSnapshot(GROUP, new FinancialRevision(0), state).state());
        }
    }

    @Test
    void aResolutionMustAgreeWithItsRoot() {
        FinancialGroup open = new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(4));
        FinancialGroupLookup root = new FinancialGroupLookup(Optional.of(open));
        assertEquals(Optional.empty(), new SnapshotRead<>(root, Optional.empty()).resolved());
        assertEquals(new FinancialRevision(4), resolved(root, GROUP, 4, FinancialGroupState.CLOSED).resolved()
                .orElseThrow().snapshot().revision());

        assertThrows(IllegalArgumentException.class, () -> resolved(root, GROUP, 5, FinancialGroupState.OPEN));
        assertThrows(IllegalArgumentException.class, () -> resolved(root, UUID.randomUUID(), 1, FinancialGroupState.OPEN));
        assertThrows(IllegalArgumentException.class, () ->
                resolved(new FinancialGroupLookup(Optional.empty()), GROUP, 0, FinancialGroupState.OPEN));
        FinancialGroupLookup provisioning = new FinancialGroupLookup(Optional.of(
                new FinancialGroup(GROUP, FinancialGroupState.PROVISIONING, new FinancialRevision(0))));
        assertThrows(IllegalArgumentException.class, () -> resolved(provisioning, GROUP, 0, FinancialGroupState.OPEN));
        assertThrows(NullPointerException.class, () -> new SnapshotRead.Resolved<>(
                new FinancialSnapshot(GROUP, new FinancialRevision(0), FinancialGroupState.OPEN), null));
    }

    private static SnapshotRead<String> resolved(FinancialGroupLookup root, UUID group, long revision,
            FinancialGroupState state) {
        return new SnapshotRead<>(root, Optional.of(new SnapshotRead.Resolved<>(
                new FinancialSnapshot(group, new FinancialRevision(revision), state), "projection")));
    }
}
