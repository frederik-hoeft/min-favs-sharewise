package de.hsh.favs.sharewise.finance.internal.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Invariants of the journal read values, including the completeness rule of QRY-J03. */
class JournalValueTests {

    private static final UUID ACTOR = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID KEY = UUID.fromString("30000000-0000-4000-8000-000000000001");

    @Test
    void aJournalIsStrictlyDescending() {
        assertEquals(List.of(group(3), expense(1)), new Journal(List.of(group(3), expense(1))).entries());
        assertThrows(IllegalArgumentException.class, () -> new Journal(List.of(expense(1), group(3))));
        assertThrows(IllegalArgumentException.class, () -> new Journal(List.of(expense(2), group(2))));
    }

    @Test
    void onlyTheCompletePrefixAtTheRevisionIsComplete() {
        Journal empty = new Journal(List.of());
        assertSame(empty, empty.requireCompleteAt(new FinancialRevision(0)));
        Journal complete = new Journal(List.of(group(3), expense(2), expense(1)));
        assertSame(complete, complete.requireCompleteAt(new FinancialRevision(3)));

        assertThrows(IllegalStateException.class, () -> empty.requireCompleteAt(new FinancialRevision(1)));
        // A gap below the revision, a missing newest entry, and an entry above the revision.
        assertThrows(IllegalStateException.class, () ->
                new Journal(List.of(group(3), expense(1))).requireCompleteAt(new FinancialRevision(3)));
        assertThrows(IllegalStateException.class, () -> new Journal(List.of(expense(2), expense(1)))
                .requireCompleteAt(new FinancialRevision(3)));
        assertThrows(IllegalStateException.class, () -> new Journal(List.of(group(4), expense(2), expense(1)))
                .requireCompleteAt(new FinancialRevision(3)));
    }

    @Test
    void variantsRejectPayloadsTheirSubjectCannotRecord() {
        assertThrows(IllegalArgumentException.class, () -> new GroupJournalEntry(change(1),
                FinancialGroupState.PROVISIONING));
        assertThrows(IllegalArgumentException.class, () ->
                new ExpenseJournalEntry.Payload(KEY, "Lunch", ACTOR, new ExpenseAmount(0)));
        // Stored names are not checked against the input policy.
        assertEquals(" ", new ExpenseJournalEntry.Payload(KEY, " ", ACTOR, new ExpenseAmount(1)).name());
    }

    private static ExpenseJournalEntry expense(long revision) {
        return new ExpenseJournalEntry(change(revision), ChangeKind.CREATE,
                new ExpenseJournalEntry.Payload(KEY, "Lunch", ACTOR, new ExpenseAmount(10)));
    }

    private static GroupJournalEntry group(long revision) {
        return new GroupJournalEntry(change(revision), FinancialGroupState.CLOSED);
    }

    private static ChangeMetadata change(long revision) {
        return new ChangeMetadata(ACTOR, new FinancialRevision(revision), Instant.parse("2026-03-04T05:06:07Z"));
    }
}
