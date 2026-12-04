package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.GroupJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive mapping of stored journal rows (QRY-J06), offline. The schema's constraints keep most of
 * these rows out of PostgreSQL, but the mapping must still reject them rather than misread an entry:
 * an unknown subject is what a stored Settlement entry looks like to an adapter without that variant.
 * Values are given in the order of {@link JournalQuery#fields()}.
 */
class JournalQueryTests {

    private static final UUID ACTOR = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID KEY = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final OffsetDateTime RECORDED = OffsetDateTime.of(2026, 3, 4, 5, 6, 7, 123_456_000,
            ZoneOffset.ofHours(2));

    private final JournalQuery journal = new JournalQuery(SnapshotQuery.at(RevisionBound.current()));

    @Test
    void mapsEachKnownSubjectToItsVariant() {
        ChangeMetadata change = new ChangeMetadata(ACTOR, new FinancialRevision(4), RECORDED.toInstant());
        assertEquals(new ExpenseJournalEntry(change, ChangeKind.DELETE,
                new ExpenseJournalEntry.Payload(KEY, "Lunch", ACTOR, new ExpenseAmount(10))),
                journal.entry(row("expense", "delete", null, KEY, KEY, true)));
        assertEquals(new GroupJournalEntry(change, FinancialGroupState.ARCHIVED),
                journal.entry(row("group", "update", "archived", null, null, null)));
    }

    @Test
    void rejectsRowsThatCannotBeMappedFaithfully() {
        assertContract("unknown subject payment", row("payment", "create", null, null, null, null));
        assertContract("records a Settlement", row("settlement", "create", null, null, null, null));
        assertContract("unknown kind", row("expense", "merge", null, KEY, KEY, false));
        assertContract("references no expense version", row("expense", "create", null, KEY, null, null));
        assertContract("contradicts deleted=true", row("expense", "update", null, KEY, KEY, true));
        assertContract("contradicts deleted=false", row("expense", "delete", null, KEY, KEY, false));
        assertContract("not an update", row("group", "create", "closed", null, null, null));
        assertContract("unknown state", row("group", "update", "paused", null, null, null));
    }

    private void assertContract(String expected, Record row) {
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> journal.entry(row));
        assertTrue(failure.getMessage().contains(expected), failure.getMessage());
    }

    private Record row(String subject, String kind, String newState, UUID entryKey, UUID versionKey,
            Boolean deleted) {
        Field<?>[] fields = journal.fields().stream().map(field -> (Field<?>) field).toArray(Field<?>[]::new);
        Record row = DSL.using(SQLDialect.POSTGRES).newRecord(fields);
        boolean hasVersion = versionKey != null;
        row.fromArray(ACTOR, 4L, RECORDED, subject, kind, newState, entryKey, versionKey,
                hasVersion ? "Lunch" : null, hasVersion ? ACTOR : null, hasVersion ? 10L : null, deleted);
        return row;
    }
}
