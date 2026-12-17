package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.GroupJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.SettlementJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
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
 * unknown subject, a kind or payload that contradicts its subject, or a monetary entry without its
 * referenced version is a data-contract error ({@code IllegalStateException}) rather than a misread entry.
 */
final class JournalQuery {

    private final ChangeProvenance provenance = ChangeProvenance.as("journal_entry");
    private final ChangeRecords entry = provenance.entry();
    private final Expenses expense = EXPENSES.as("journal_expense");
    private final Settlements settlement = SETTLEMENTS.as("journal_settlement");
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
                .and(expense.REVISION.eq(entry.REVISION)))
                .leftJoin(settlement).on(settlement.GROUP_ID.eq(entry.GROUP_ID)
                    .and(settlement.KEY.eq(entry.SETTLEMENT_KEY))
                    .and(settlement.REVISION.eq(entry.REVISION)));
    }

    /** The group's entries at or before the resolved revision; correlated with the root row, empty unless readable. */
    Condition all() {
        return entry.GROUP_ID.eq(GROUPS.ID).and(entry.REVISION.le(snapshot.revision())).and(snapshot.readable());
    }

    /** The entries of {@link #all()} that record versions of the expense key. */
    Condition expense(UUID key) {
        return all().and(entry.SUBJECT.eq(ChangeSubject.expense)).and(expense.KEY.eq(Objects.requireNonNull(key, "key")));
    }

    /** The entries of {@link #all()} that record versions of the Settlement key. */
    Condition settlement(UUID key) {
        return all().and(entry.SUBJECT.eq(ChangeSubject.settlement))
                .and(settlement.KEY.eq(Objects.requireNonNull(key, "key")));
    }

    List<SelectField<?>> fields() {
        List<SelectField<?>> fields = new ArrayList<>(provenance.fields());
        fields.addAll(List.of(subject, kind, newState, entry.EXPENSE_KEY, expense.KEY, expense.NAME, expense.PAYER_ID,
                expense.TOTAL_AMOUNT_MINOR, expense.DELETED, entry.SETTLEMENT_KEY, settlement.KEY,
                settlement.SENDER_ID, settlement.RECIPIENT_ID, settlement.AMOUNT_MINOR, settlement.DELETED));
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
            case settlement -> settlementEntry(change, row);
        };
    }

    private ExpenseJournalEntry expenseEntry(ChangeMetadata change, Record row) {
        ChangeKind changeKind = changeKind(change, row);
        UUID key = row.get(entry.EXPENSE_KEY);
        if (key == null || !key.equals(row.get(expense.KEY))) {
            throw contract(change, "references no expense version");
        }
        requireDeletionState(change, changeKind, row.get(expense.DELETED));
        return new ExpenseJournalEntry(change, changeKind, new ExpenseJournalEntry.Payload(key, row.get(expense.NAME),
                row.get(expense.PAYER_ID), ExpenseAmount.fromStored(row.get(expense.TOTAL_AMOUNT_MINOR))));
    }

    private SettlementJournalEntry settlementEntry(ChangeMetadata change, Record row) {
        ChangeKind changeKind = changeKind(change, row);
        UUID key = row.get(entry.SETTLEMENT_KEY);
        if (key == null || !key.equals(row.get(settlement.KEY))) {
            throw contract(change, "references no Settlement version");
        }
        requireDeletionState(change, changeKind, row.get(settlement.DELETED));
        return new SettlementJournalEntry(change, changeKind, new SettlementPayload(key, row.get(settlement.SENDER_ID),
            row.get(settlement.RECIPIENT_ID), ExpenseAmount.fromStored(row.get(settlement.AMOUNT_MINOR))));
    }

    private static void requireDeletionState(ChangeMetadata change, ChangeKind kind, Boolean deleted) {
        if (deleted == null || (kind == ChangeKind.DELETE) != deleted) {
            throw contract(change, "of kind " + kind + " contradicts deleted=" + deleted);
        }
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
