package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialChange;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.AllocationsPath;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.AllocationsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ExpensesRecord;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.InsertValuesStep5;
import org.jooq.Record3;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * jOOQ adapter of {@link FinancialHistoryStore}. As a {@code @Repository}, its argument and state
 * exceptions reach callers translated by Spring as {@code InvalidDataAccessApiUsageException}; the
 * port documents the caller-visible contract. Statements run in the caller's segment and are
 * never committed here.
 */
@Repository
@Scope("operation")
class JooqFinancialHistoryStore implements FinancialHistoryStore {

    /**
     * Allocation rows per insert statement. Five bind values per row keep each statement well below
     * PostgreSQL's limit of 65535 bind parameters, so any share count is written in bounded statements.
     */
    static final int ALLOCATION_ROWS_PER_STATEMENT = 4096;

    private final JooqAccess database;

    JooqFinancialHistoryStore(JooqAccess database) {
        this.database = database;
    }

    @Override
    public Optional<ExpenseVersion> latestExpenseVersion(UUID groupId, UUID key) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        DSLContext db = database.dsl();
        // Generated inverse FK correlates all three version coordinates (group, key, revision).
        AllocationsPath allocations = EXPENSES.allocations();
        Field<List<Allocation>> shares = DSL.multiset(DSL.select(allocations.PARTICIPANT_ID, allocations.AMOUNT_MINOR)
                .from(allocations))
                .convertFrom(rows -> rows.map(share ->
                        new Allocation(share.value1(), ExpenseAmount.fromStored(share.value2()))));
        return db.select(EXPENSES, shares)
                .from(EXPENSES)
                .where(EXPENSES.GROUP_ID.eq(groupId).and(EXPENSES.KEY.eq(key)))
                .orderBy(EXPENSES.REVISION.desc())
                .limit(1)
                .fetchOptional(row -> mapExpenseVersion(row.value1(), row.value2()));
    }

    private static ExpenseVersion mapExpenseVersion(ExpensesRecord row, List<Allocation> shares) {
        return new ExpenseVersion(row.getGroupId(), row.getKey(), new FinancialRevision(row.getRevision()),
                row.getPayerId(), row.getName(), row.getDescription(),
                ExpenseAmount.fromStored(row.getTotalAmountMinor()), splitStrategy(row.getSplitStrategy()),
                row.getDeleted(), shares);
    }

    @Override
    public void append(FinancialGroup advanced, UUID actorId, FinancialChange change) {
        Objects.requireNonNull(advanced, "advanced");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(change, "change");
        if (advanced.state() == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("Cannot append history to a provisioning Finance group: " + advanced.id());
        }
        switch (change) {
            case ExpenseChange expense -> appendExpense(advanced, actorId, expense);
        }
    }

    private void appendExpense(FinancialGroup advanced, UUID actorId, ExpenseChange change) {
        ExpenseVersion version = change.version();
        if (!version.groupId().equals(advanced.id()) || !version.revision().equals(advanced.currentRevision())) {
            throw new IllegalArgumentException("Expense version " + version.groupId() + "@" + version.revision().value()
                    + " does not match the advanced Finance group " + advanced);
        }
        DSLContext db = database.dsl();
        requireLifecycle(db, version, change.kind());
        long revision = version.revision().value();
        db.insertInto(EXPENSES)
                .set(EXPENSES.GROUP_ID, version.groupId())
                .set(EXPENSES.KEY, version.key())
                .set(EXPENSES.REVISION, revision)
                .set(EXPENSES.PAYER_ID, version.payerId())
                .set(EXPENSES.NAME, version.name())
                .set(EXPENSES.DESCRIPTION, version.description())
                .set(EXPENSES.TOTAL_AMOUNT_MINOR, (long) version.total().value())
                .set(EXPENSES.SPLIT_STRATEGY, databaseSplitStrategy(version.splitStrategy()))
                .set(EXPENSES.DELETED, version.deleted())
                .execute();
        List<Allocation> shares = version.shares();
        for (int from = 0; from < shares.size(); from += ALLOCATION_ROWS_PER_STATEMENT) {
            InsertValuesStep5<AllocationsRecord, UUID, UUID, Long, UUID, Long> insert = db.insertInto(ALLOCATIONS,
                    ALLOCATIONS.GROUP_ID, ALLOCATIONS.EXPENSE_KEY, ALLOCATIONS.EXPENSE_REVISION,
                    ALLOCATIONS.PARTICIPANT_ID, ALLOCATIONS.AMOUNT_MINOR);
            for (Allocation share : shares.subList(from, Math.min(from + ALLOCATION_ROWS_PER_STATEMENT, shares.size()))) {
                insert = insert.values(version.groupId(), version.key(), revision, share.participantId(),
                        (long) share.amount().value());
            }
            insert.execute();
        }
        db.insertInto(CHANGE_RECORDS)
                .set(CHANGE_RECORDS.GROUP_ID, version.groupId())
                .set(CHANGE_RECORDS.REVISION, revision)
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.expense)
                .set(CHANGE_RECORDS.KIND, databaseKind(change.kind()))
                .set(CHANGE_RECORDS.ACTOR_ID, actorId)
                .set(CHANGE_RECORDS.EXPENSE_KEY, version.key())
                .execute();
    }

    /**
     * One read under the caller's root lock: the root must still be at the advanced revision (so history
     * is never written at a coordinate the root does not have), and the key must follow its lifecycle:
     * create a new key, or follow its latest live version.
     */
    private static void requireLifecycle(DSLContext db, ExpenseVersion version, ChangeKind kind) {
        Condition sameKey = EXPENSES.GROUP_ID.eq(version.groupId()).and(EXPENSES.KEY.eq(version.key()));
        Field<Long> latestRevision = DSL.field(DSL.select(EXPENSES.REVISION).from(EXPENSES).where(sameKey)
                .orderBy(EXPENSES.REVISION.desc()).limit(1));
        Field<Boolean> latestDeleted = DSL.field(DSL.select(EXPENSES.DELETED).from(EXPENSES).where(sameKey)
                .orderBy(EXPENSES.REVISION.desc()).limit(1));
        Record3<Long, Long, Boolean> state = db.select(GROUPS.CURRENT_REVISION, latestRevision, latestDeleted)
                .from(GROUPS)
                .where(GROUPS.ID.eq(version.groupId()))
                .fetchOptional()
                .orElseThrow(() -> new IllegalArgumentException("Finance group is missing: " + version.groupId()));
        if (state.value1() != version.revision().value()) {
            throw new IllegalArgumentException("Finance group " + version.groupId() + " is at revision "
                    + state.value1() + ", not at the advanced revision " + version.revision().value());
        }
        Long latest = state.value2();
        if (kind == ChangeKind.CREATE) {
            if (latest != null) {
                throw new IllegalStateException("Expense key already exists: " + version.key());
            }
            return;
        }
        if (latest == null || state.value3()) {
            throw new IllegalStateException("Expense key has no live version to " + kind + ": " + version.key());
        }
        if (latest >= version.revision().value()) {
            throw new IllegalStateException("Expense key " + version.key() + " already has revision " + latest);
        }
    }

    private static SplitStrategy splitStrategy(
            de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy strategy) {
        return switch (strategy) {
            case equal -> SplitStrategy.EQUAL;
            case fixed -> SplitStrategy.FIXED;
        };
    }

    private static de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy
            databaseSplitStrategy(SplitStrategy strategy) {
        return switch (strategy) {
            case EQUAL -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.equal;
            case FIXED -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.fixed;
        };
    }

    private static de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind databaseKind(
            ChangeKind kind) {
        return switch (kind) {
            case CREATE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.create;
            case UPDATE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.update;
            case DELETE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.delete;
        };
    }
}
