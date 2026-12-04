package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.ActorSets;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseDetail;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseList;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseSummary;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadStore;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.finance.internal.query.SettlementDetail;
import de.hsh.favs.sharewise.finance.internal.query.SettlementList;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
import de.hsh.favs.sharewise.finance.internal.query.SettlementSummary;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Record2;
import org.jooq.Result;
import org.jooq.SelectField;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * jOOQ adapter of {@link FinancialReadStore}. Each method builds one statement on {@link SnapshotQuery}
 * and nests its projections as multisets correlated with the root row. Rows are mapped to read values
 * after the fetch, not in multiset converters: jOOQ would report a failing converter as an SQL error,
 * whereas a stored value that violates the data contract must surface as such. Orders that the contract
 * fixes are applied there too, so they do not depend on how jOOQ aggregates a nested collection.
 *
 * <p>Journal reads share {@link JournalQuery}; the general journal additionally requires the complete
 * prefix at its resolved revision.
 *
 * <p>Expense reads select versions with {@link EffectiveVersions} and their provenance with
 * {@link ChangeProvenance}. Their actor sets are selected by {@link ActorSets} from all retained actors
 * of the group, fetched in the same statement: a group has few actors, and selecting them in the
 * application avoids evaluating the effective versions a second time inside the statement.
 */
@Repository
@Scope("operation")
class JooqFinancialReadStore implements FinancialReadStore {

    private static final Comparator<ActorReference> BY_USER =
            Comparator.comparing(ActorReference::userId, UuidComparators.CANONICAL);
    private static final Comparator<ExpenseSummary> NEWEST_FIRST =
            Comparator.comparing((ExpenseSummary expense) -> expense.change().revision()).reversed();

    private static final Comparator<JournalEntry> NEWEST_ENTRY_FIRST =
            Comparator.comparing((JournalEntry entry) -> entry.change().revision()).reversed();

    private final JooqAccess database;

    JooqFinancialReadStore(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public SnapshotRead<List<ActorReference>> currentActors(UUID groupId) {
        Objects.requireNonNull(groupId, "groupId");
        SnapshotQuery snapshot = SnapshotQuery.at(RevisionBound.current());
        Field<Result<Record2<UUID, Boolean>>> actors = retainedActors(snapshot);
        return snapshot.fetch(database.dsl(), groupId, List.of(actors), (resolved, row) -> {
            List<ActorReference> sorted = actorReferences(row.get(actors));
            sorted.sort(BY_USER);
            return List.copyOf(sorted);
        });
    }

    @Override
    public SnapshotRead<ExpenseList> expenses(UUID groupId, RevisionBound bound, UUID callerId) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(bound, "bound");
        Objects.requireNonNull(callerId, "callerId");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        EffectiveExpense effective = new EffectiveExpense(snapshot);
        Field<Result<Record>> items = DSL.multiset(DSL.select(effective.summaryFields())
                .from(effective.source())
                .where(effective.condition()));
        Field<Result<Record2<UUID, Boolean>>> actors = retainedActors(snapshot);
        return snapshot.fetch(database.dsl(), groupId, List.of(items, actors), (resolved, row) -> {
            List<ExpenseSummary> newestFirst = new ArrayList<>(row.get(items).map(effective::summary));
            newestFirst.sort(NEWEST_FIRST);
            List<UUID> referenced = new ArrayList<>(2 * newestFirst.size());
            for (ExpenseSummary expense : newestFirst) {
                referenced.add(expense.payerId());
                referenced.add(expense.change().actorId());
            }
            return new ExpenseList(newestFirst, ActorSets.select(actorReferences(row.get(actors)), referenced,
                    callerId));
        });
    }

    @Override
    public SnapshotRead<Optional<ExpenseDetail>> expense(UUID groupId, UUID key, RevisionBound bound, UUID callerId) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(bound, "bound");
        Objects.requireNonNull(callerId, "callerId");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        EffectiveExpense effective = new EffectiveExpense(snapshot);
        Field<Result<Record2<UUID, Long>>> shares = DSL.multiset(DSL.select(ALLOCATIONS.PARTICIPANT_ID,
                        ALLOCATIONS.AMOUNT_MINOR)
                .from(ALLOCATIONS)
                .where(ALLOCATIONS.GROUP_ID.eq(effective.version.GROUP_ID)
                        .and(ALLOCATIONS.EXPENSE_KEY.eq(effective.version.KEY))
                        .and(ALLOCATIONS.EXPENSE_REVISION.eq(effective.version.REVISION))));
        List<SelectField<?>> fields = new ArrayList<>(effective.summaryFields());
        fields.add(shares);
        Field<Result<Record>> found = DSL.multiset(DSL.select(fields)
                .from(effective.source())
                .where(effective.condition().and(effective.version.KEY.eq(key))));
        Field<Result<Record2<UUID, Boolean>>> actors = retainedActors(snapshot);
        return snapshot.fetch(database.dsl(), groupId, List.of(found, actors), (resolved, row) -> {
            Result<Record> versions = row.get(found);
            // Effective selection yields at most one version per key.
            if (versions.size() > 1) {
                throw new IllegalStateException("Expense " + key + " has " + versions.size() + " effective versions");
            }
            return versions.stream().findFirst().map(version -> {
                ExpenseSummary summary = effective.summary(version);
                List<Allocation> stored = version.get(shares).map(share ->
                        new Allocation(share.value1(), ExpenseAmount.fromStored(share.value2())));
                List<UUID> referenced = new ArrayList<>(stored.size() + 2);
                referenced.add(summary.payerId());
                referenced.add(summary.change().actorId());
                for (Allocation share : stored) {
                    referenced.add(share.participantId());
                }
                return new ExpenseDetail(summary, stored,
                        ActorSets.select(actorReferences(row.get(actors)), referenced, callerId));
            });
        });
    }

    @Override
    public SnapshotRead<SettlementList> settlements(UUID groupId, RevisionBound bound, UUID callerId) {
        return readSettlements(groupId, bound, callerId, Optional.empty(), Function.identity());
    }

    @Override
    public SnapshotRead<Optional<SettlementDetail>> settlement(UUID groupId, UUID key, RevisionBound bound, UUID callerId) {
        return readSettlements(groupId, bound, callerId, Optional.of(key), list -> {
            if (list.items().size() > 1) {
                throw new IllegalStateException("Settlement " + key + " has multiple effective versions");
            }
            return list.items().stream().findFirst().map(item -> new SettlementDetail(item, list.actors()));
        });
    }

    /** List and detail need the same projection, with the key restriction applied in the database. */
    private <T> SnapshotRead<T> readSettlements(UUID groupId, RevisionBound bound, UUID callerId, Optional<UUID> key,
            Function<SettlementList, T> mapping) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(callerId, "callerId");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        Settlements version = SETTLEMENTS.as("effective_settlement");
        ChangeProvenance provenance = ChangeProvenance.as("effective_change");
        List<SelectField<?>> fields = new ArrayList<>(List.of(version.KEY, version.SENDER_ID, version.RECIPIENT_ID,
                version.AMOUNT_MINOR));
        fields.addAll(provenance.fields());
        Condition condition = EffectiveVersions.settlements(version, snapshot).and(snapshot.readable());
        if (key.isPresent()) {
            condition = condition.and(version.KEY.eq(key.get()));
        }
        Field<Result<Record>> items = DSL.multiset(DSL.select(fields).from(provenance.joinedTo(version)).where(condition));
        Field<Result<Record2<UUID, Boolean>>> actors = retainedActors(snapshot);
        return snapshot.fetch(database.dsl(), groupId, List.of(items, actors), (resolved, row) -> {
            List<SettlementSummary> newestFirst = new ArrayList<>(row.get(items).map(item -> {
                UUID logicalKey = item.get(version.KEY);
                return new SettlementSummary(new SettlementPayload(logicalKey, item.get(version.SENDER_ID),
                        item.get(version.RECIPIENT_ID), ExpenseAmount.fromStored(item.get(version.AMOUNT_MINOR))),
                        provenance.metadata(item, "settlement " + logicalKey));
            }));
            newestFirst.sort(Comparator.comparing((SettlementSummary item) -> item.change().revision()).reversed());
            List<UUID> referenced = newestFirst.stream().flatMap(item -> item.referencedActors().stream()).toList();
            return mapping.apply(new SettlementList(newestFirst,
                ActorSets.select(actorReferences(row.get(actors)), referenced, callerId)));
        });
    }

    @Override
    public SnapshotRead<Journal> journal(UUID groupId, RevisionBound bound) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(bound, "bound");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        JournalQuery journal = new JournalQuery(snapshot);
        return readJournal(snapshot, groupId, journal, journal.all(),
                (resolved, entries) -> entries.requireCompleteAt(resolved.revision()));
    }

    @Override
    public SnapshotRead<Journal> expenseHistory(UUID groupId, UUID key, RevisionBound bound) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(bound, "bound");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        JournalQuery journal = new JournalQuery(snapshot);
        return readJournal(snapshot, groupId, journal, journal.expense(key), (resolved, entries) -> entries);
    }

    @Override
    public SnapshotRead<Journal> settlementHistory(UUID groupId, UUID key, RevisionBound bound) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(bound, "bound");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        JournalQuery journal = new JournalQuery(snapshot);
        return readJournal(snapshot, groupId, journal, journal.settlement(key), (resolved, entries) -> entries);
    }

    /** The journal entries satisfying the condition, newest first, checked by the given rule. */
    private SnapshotRead<Journal> readJournal(SnapshotQuery snapshot, UUID groupId, JournalQuery journal,
            Condition condition, BiFunction<FinancialSnapshot, Journal, Journal> check) {
        Field<Result<Record>> entries = DSL.multiset(DSL.select(journal.fields())
                .from(journal.source())
                .where(condition));
        return snapshot.fetch(database.dsl(), groupId, List.of(entries), (resolved, row) -> {
            List<JournalEntry> newestFirst = new ArrayList<>(row.get(entries).map(journal::entry));
            newestFirst.sort(NEWEST_ENTRY_FIRST);
            return check.apply(resolved, new Journal(newestFirst));
        });
    }

    /** Every retained actor of the group with its stored removal flag, unordered; empty unless readable. */
    private static Field<Result<Record2<UUID, Boolean>>> retainedActors(SnapshotQuery snapshot) {
        return DSL.multiset(DSL.select(ACTORS.USER_ID, ACTORS.DELETED)
                .from(ACTORS)
                .where(ACTORS.GROUP_ID.eq(GROUPS.ID).and(snapshot.readable())));
    }

    private static List<ActorReference> actorReferences(Result<Record2<UUID, Boolean>> rows) {
        return new ArrayList<>(rows.map(row ->
                new ActorReference(row.value1(), PersistedStates.membershipState(row.value2()))));
    }

    /**
     * The effective expense versions of a snapshot joined to their provenance, and the summary fields
     * shared by the list and the detail. Empty unless the snapshot is readable.
     */
    private static final class EffectiveExpense {

        private final SnapshotQuery snapshot;
        private final Expenses version = EXPENSES.as("effective");
        private final ChangeProvenance provenance = ChangeProvenance.as("effective_change");
        private final Field<Integer> participantCount;

        EffectiveExpense(SnapshotQuery snapshot) {
            this.snapshot = snapshot;
            this.participantCount = DSL.field(DSL.selectCount()
                    .from(ALLOCATIONS)
                    .where(ALLOCATIONS.GROUP_ID.eq(version.GROUP_ID)
                            .and(ALLOCATIONS.EXPENSE_KEY.eq(version.KEY))
                            .and(ALLOCATIONS.EXPENSE_REVISION.eq(version.REVISION))))
                    .as("participant_count");
        }

        Table<Record> source() {
            return provenance.joinedTo(version);
        }

        Condition condition() {
            return EffectiveVersions.expenses(version, snapshot).and(snapshot.readable());
        }

        List<SelectField<?>> summaryFields() {
            List<SelectField<?>> fields = new ArrayList<>(List.of(version.KEY, version.PAYER_ID, version.NAME,
                    version.DESCRIPTION, version.TOTAL_AMOUNT_MINOR, version.SPLIT_STRATEGY, participantCount));
            fields.addAll(provenance.fields());
            return fields;
        }

        ExpenseSummary summary(Record row) {
            UUID key = row.get(version.KEY);
            return new ExpenseSummary(key, provenance.metadata(row, "expense " + key), row.get(version.PAYER_ID),
                    row.get(version.NAME), row.get(version.DESCRIPTION),
                    ExpenseAmount.fromStored(row.get(version.TOTAL_AMOUNT_MINOR)),
                    PersistedStates.splitStrategy(row.get(version.SPLIT_STRATEGY)), row.get(participantCount));
        }
    }
}
