package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.GroupJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SelectField;
import org.jooq.Table;

/**
 * The journal projection shared by the general journal and every entity history: the group's entries
 * at or before the resolved revision of a {@link SnapshotQuery}, each with the payload of exactly the
 * version it references, joined through the journal's composite version reference. An entity history
 * adds its key restriction to the same projection, so the database reaches the entity's entries through
 * the version table's primary key.
 *
 * <p>Subjects and kinds are read as their stored labels and mapped exhaustively after the fetch: an
 * unknown subject, a kind or payload that contradicts its subject, or an expense entry without its
 * version is a data-contract error ({@code IllegalStateException}) rather than a misread entry. So is
 * a Settlement entry: the schema admits them, but the read model has no Settlement variant yet. That
 * variant adds its version join and replaces the failing case here.
 */
final class JournalQuery {

    private final ChangeProvenance provenance = ChangeProvenance.as("journal_entry");
    private final ChangeRecords entry = provenance.entry();
    private final Expenses expense = EXPENSES.as("journal_expense");
    private final Field<String> subject = entry.SUBJECT.cast(String.class).as("journal_subject");
    private final Field<String> kind = entry.KIND.cast(String.class).as("journal_kind");
    private final Field<String> newState = entry.NEW_STATE.cast(String.class).as("journal_new_state");
    private final SnapshotQuery snapshot;

    JournalQuery(SnapshotQuery snapshot) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
    }

    /** The entries with the versions they reference. */
    Table<Record> source() {
        return entry.leftJoin(expense).on(expense.GROUP_ID.eq(entry.GROUP_ID)
                .and(expense.KEY.eq(entry.EXPENSE_KEY))
                .and(expense.REVISION.eq(entry.REVISION)));
    }

    /** The group's entries at or before the resolved revision; correlated with the root row, empty unless readable. */
    Condition all() {
        return entry.GROUP_ID.eq(GROUPS.ID).and(entry.REVISION.le(snapshot.revision())).and(snapshot.readable());
    }

    /** The entries of {@link #all()} that record versions of the expense key. */
    Condition expense(UUID key) {
        return all().and(expense.KEY.eq(Objects.requireNonNull(key, "key")));
    }

    List<SelectField<?>> fields() {
        List<SelectField<?>> fields = new ArrayList<>(provenance.fields());
        fields.addAll(List.of(subject, kind, newState, entry.EXPENSE_KEY, expense.KEY, expense.NAME, expense.PAYER_ID,
                expense.TOTAL_AMOUNT_MINOR, expense.DELETED));
        return fields;
    }

    /** The entry of a row that selected {@link #fields()}. */
    JournalEntry entry(Record row) {
        ChangeMetadata change = provenance.metadata(row, "journal entry");
        String storedSubject = row.get(subject);
        ChangeSubject known = ChangeSubject.lookupLiteral(storedSubject);
        if (known == null) {
            throw contract(change, "has the unknown subject " + storedSubject);
        }
        return switch (known) {
            case expense -> expenseEntry(change, row);
            case group -> groupEntry(change, row);
            // The schema admits Settlements; their read-model variant and version join come with P5.1c.
            case settlement -> throw contract(change, "records a Settlement, which the read model does not "
                    + "present yet");
        };
    }

    private ExpenseJournalEntry expenseEntry(ChangeMetadata change, Record row) {
        ChangeKind changeKind = changeKind(change, row);
        UUID key = row.get(entry.EXPENSE_KEY);
        if (key == null || !key.equals(row.get(expense.KEY))) {
            throw contract(change, "references no expense version");
        }
        if ((changeKind == ChangeKind.DELETE) != row.get(expense.DELETED)) {
            throw contract(change, "of kind " + changeKind + " contradicts deleted=" + row.get(expense.DELETED));
        }
        return new ExpenseJournalEntry(change, changeKind, new ExpenseJournalEntry.Payload(key, row.get(expense.NAME),
                row.get(expense.PAYER_ID), ExpenseAmount.fromStored(row.get(expense.TOTAL_AMOUNT_MINOR))));
    }

    private GroupJournalEntry groupEntry(ChangeMetadata change, Record row) {
        if (changeKind(change, row) != ChangeKind.UPDATE) {
            throw contract(change, "records a lifecycle transition that is not an update");
        }
        GroupState state = GroupState.lookupLiteral(row.get(newState));
        if (state == null) {
            throw contract(change, "records the unknown state " + row.get(newState));
        }
        return new GroupJournalEntry(change, PersistedStates.groupState(state));
    }

    private ChangeKind changeKind(ChangeMetadata change, Record row) {
        de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind stored =
                de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.lookupLiteral(
                        row.get(kind));
        if (stored == null) {
            throw contract(change, "has the unknown kind " + row.get(kind));
        }
        return PersistedStates.changeKind(stored);
    }

    private static IllegalStateException contract(ChangeMetadata change, String violation) {
        return new IllegalStateException("The journal entry at revision " + change.revision().value() + " "
                + violation);
    }
}
