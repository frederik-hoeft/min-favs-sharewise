package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.RetainedActorProjection.actorReferences;
import static de.hsh.favs.sharewise.finance.internal.persistence.RetainedActorProjection.retainedActors;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.query.ActorSets;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseDetail;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseList;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseReader;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseSummary;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record2;
import org.jooq.Record;
import org.jooq.Result;
import org.jooq.SelectField;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/** Effective Expense projections with shared snapshot, provenance and actor selection. */
@Repository
@Scope("operation")
class JooqExpenseReader implements ExpenseReader {

    private static final Comparator<ExpenseSummary> NEWEST_FIRST =
            Comparator.comparing((ExpenseSummary expense) -> expense.change().revision()).reversed();

    private final JooqAccess database;

    JooqExpenseReader(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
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
