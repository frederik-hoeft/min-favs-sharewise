package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialChange;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.LifecycleChange;
import de.hsh.favs.sharewise.finance.internal.history.MonetaryChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.AllocationsPath;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.AllocationsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ExpensesRecord;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.InsertValuesStep5;
import org.jooq.Record2;
import org.jooq.Record3;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * jOOQ adapter of {@link FinancialLedgerStore}. As a {@code @Repository}, its argument and state
 * exceptions reach callers translated by Spring as {@code InvalidDataAccessApiUsageException}; the
 * port documents the caller-visible contract. Statements run in the caller's segment and are
 * never committed here.
 */
@Repository
@Scope("operation")
class JooqFinancialLedgerStore implements FinancialLedgerStore {

    /**
     * Allocation rows per insert statement. Five bind values per row keep each statement well below
     * PostgreSQL's limit of 65535 bind parameters, so any share count is written in bounded statements.
     */
    static final int ALLOCATION_ROWS_PER_STATEMENT = 4096;

    private final JooqAccess database;

    JooqFinancialLedgerStore(JooqAccess database) {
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
                ExpenseAmount.fromStored(row.getTotalAmountMinor()),
                PersistedStates.splitStrategy(row.getSplitStrategy()), row.getDeleted(), shares);
    }

    @Override
    public Optional<SettlementVersion> latestSettlementVersion(UUID groupId, UUID key) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        return database.dsl().selectFrom(SETTLEMENTS)
                .where(SETTLEMENTS.GROUP_ID.eq(groupId).and(SETTLEMENTS.KEY.eq(key)))
                .orderBy(SETTLEMENTS.REVISION.desc()).limit(1)
                .fetchOptional(row -> new SettlementVersion(row.getGroupId(), row.getKey(),
                        new FinancialRevision(row.getRevision()), row.getSenderId(), row.getRecipientId(),
                        ExpenseAmount.fromStored(row.getAmountMinor()), row.getDeleted()));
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
            case MonetaryChange monetary -> appendMonetary(advanced, actorId, monetary);
            case LifecycleChange lifecycle -> appendLifecycle(advanced, actorId, lifecycle);
        }
    }

    /**
     * The journal entry of a lifecycle transition whose state the root store already wrote at this
     * revision; an entry never contradicts the materialized state it records.
     */
    private void appendLifecycle(FinancialGroup advanced, UUID actorId, LifecycleChange change) {
        if (!change.groupId().equals(advanced.id()) || !change.revision().equals(advanced.currentRevision())
                || advanced.state() != change.newState()) {
            throw new IllegalArgumentException("Lifecycle change " + change + " does not match the transitioned Finance group "
                    + advanced);
        }
        DSLContext db = database.dsl();
        GroupState stored = db.select(GROUPS.STATE).from(GROUPS)
                .where(GROUPS.ID.eq(change.groupId()).and(GROUPS.CURRENT_REVISION.eq(change.revision().value())))
                .fetchOptional(GROUPS.STATE)
                .orElseThrow(() -> new IllegalArgumentException("Finance group " + change.groupId()
                        + " is not at revision " + change.revision().value()));
        if (stored != PersistedStates.databaseState(change.newState())) {
            throw new IllegalStateException("Finance group " + change.groupId() + " is " + stored
                    + ", not the recorded lifecycle state " + change.newState());
        }
        db.insertInto(CHANGE_RECORDS)
                .set(CHANGE_RECORDS.GROUP_ID, change.groupId())
                .set(CHANGE_RECORDS.REVISION, change.revision().value())
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.group)
                .set(CHANGE_RECORDS.KIND, PersistedStates.databaseKind(ChangeKind.UPDATE))
                .set(CHANGE_RECORDS.ACTOR_ID, actorId)
                .set(CHANGE_RECORDS.NEW_STATE, stored)
                .execute();
    }

    private void appendMonetary(FinancialGroup advanced, UUID actorId, MonetaryChange change) {
        if (!change.groupId().equals(advanced.id()) || !change.revision().equals(advanced.currentRevision())) {
            throw new IllegalArgumentException("Monetary version " + change.groupId() + "@" + change.revision().value()
                    + " does not match the advanced Finance group " + advanced);
        }
        DSLContext db = database.dsl();
        ChangeSubject subject = switch (change) {
            case ExpenseChange expense -> {
                requireLifecycle(db, change, EXPENSES, EXPENSES.GROUP_ID, EXPENSES.KEY,
                        EXPENSES.REVISION, EXPENSES.DELETED);
                insertExpense(db, expense.version());
                yield ChangeSubject.expense;
            }
            case SettlementChange settlement -> {
                requireLifecycle(db, change, SETTLEMENTS, SETTLEMENTS.GROUP_ID, SETTLEMENTS.KEY,
                        SETTLEMENTS.REVISION, SETTLEMENTS.DELETED);
                insertSettlement(db, settlement.version());
                yield ChangeSubject.settlement;
            }
        };
        db.insertInto(CHANGE_RECORDS)
                .set(CHANGE_RECORDS.GROUP_ID, change.groupId())
                .set(CHANGE_RECORDS.REVISION, change.revision().value())
                .set(CHANGE_RECORDS.SUBJECT, subject)
                .set(CHANGE_RECORDS.KIND, PersistedStates.databaseKind(change.kind()))
                .set(CHANGE_RECORDS.ACTOR_ID, actorId)
                .set(CHANGE_RECORDS.EXPENSE_KEY, subject == ChangeSubject.expense ? change.key() : null)
                .set(CHANGE_RECORDS.SETTLEMENT_KEY, subject == ChangeSubject.settlement ? change.key() : null)
                .execute();
    }

    private static void insertExpense(DSLContext db, ExpenseVersion version) {
        long revision = version.revision().value();
        db.insertInto(EXPENSES)
                .set(EXPENSES.GROUP_ID, version.groupId())
                .set(EXPENSES.KEY, version.key())
                .set(EXPENSES.REVISION, revision)
                .set(EXPENSES.PAYER_ID, version.payerId())
                .set(EXPENSES.NAME, version.name())
                .set(EXPENSES.DESCRIPTION, version.description())
                .set(EXPENSES.TOTAL_AMOUNT_MINOR, (long) version.total().value())
                .set(EXPENSES.SPLIT_STRATEGY, PersistedStates.databaseSplitStrategy(version.splitStrategy()))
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
    }

    private static void insertSettlement(DSLContext db, SettlementVersion version) {
        db.insertInto(SETTLEMENTS)
                .set(SETTLEMENTS.GROUP_ID, version.groupId())
                .set(SETTLEMENTS.KEY, version.key())
                .set(SETTLEMENTS.REVISION, version.revision().value())
                .set(SETTLEMENTS.SENDER_ID, version.senderId())
                .set(SETTLEMENTS.RECIPIENT_ID, version.recipientId())
                .set(SETTLEMENTS.AMOUNT_MINOR, (long) version.amount().value())
                .set(SETTLEMENTS.DELETED, version.deleted())
                .execute();
    }

    /**
     * One read under the caller's root lock: the root must still be at the supplied revision (coordinate
     * consistency, not proof of allocation in this segment), and the key must follow its lifecycle:
     * create a new key, or follow its latest live version.
     */
    private static void requireLifecycle(DSLContext db, MonetaryChange change, Table<?> versions,
            Field<UUID> groupId, Field<UUID> key, Field<Long> revision, Field<Boolean> deleted) {
        // One latest-row probe, left joined so a new key still returns the persisted root head.
        Field<Long> latestRevision = revision.as("latest_revision");
        Field<Boolean> latestDeleted = deleted.as("latest_deleted");
        Table<Record2<Long, Boolean>> latestVersion = db.select(latestRevision, latestDeleted).from(versions)
                .where(groupId.eq(change.groupId()).and(key.eq(change.key())))
                .orderBy(revision.desc()).limit(1).asTable("latest_version");
        Record3<Long, Long, Boolean> state = db.select(GROUPS.CURRENT_REVISION,
                latestVersion.field(latestRevision), latestVersion.field(latestDeleted))
                .from(GROUPS).leftJoin(latestVersion).on(DSL.trueCondition())
                .where(GROUPS.ID.eq(change.groupId()))
                .fetchOptional()
                .orElseThrow(() -> new IllegalArgumentException("Finance group is missing: " + change.groupId()));
        if (state.value1() != change.revision().value()) {
            throw new IllegalArgumentException("Finance group " + change.groupId() + " is at revision "
                    + state.value1() + ", not at the advanced revision " + change.revision().value());
        }
        Long latest = state.value2();
        if (change.kind() == ChangeKind.CREATE) {
            if (latest != null) {
                throw new IllegalStateException("Monetary key already exists: " + change.key());
            }
            return;
        }
        if (latest == null || state.value3()) {
            throw new IllegalStateException("Monetary key has no live version to " + change.kind() + ": " + change.key());
        }
        if (latest >= change.revision().value()) {
            throw new IllegalStateException("Monetary key " + change.key() + " already has revision " + latest);
        }
    }
}
