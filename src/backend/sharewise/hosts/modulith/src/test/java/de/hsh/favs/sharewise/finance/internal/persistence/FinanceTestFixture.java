package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.SettlementsRecord;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ActorsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.AllocationsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ExpensesRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.GroupsRecord;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.InsertValuesStep5;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;

/**
 * Test-only committed Finance state for E2E tests. Seeds commit on, and reads observe, an
 * independent application-role connection, never the pooled connections of the operations under
 * test. Seeds bypass the projection operations to reach states they cannot produce, such as a
 * nonzero financial revision or a closed root.
 */
public final class FinanceTestFixture {

    /** A fixed past creation and update time for seeded rows, distinguishable from {@code now()}. */
    public static final OffsetDateTime SEEDED_AT = OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

    private FinanceTestFixture() {
    }

    /** All committed Finance roots, actors and history rows, ordered by key, for whole-state comparisons. */
    public record CommittedState(List<GroupsRecord> roots, List<ActorsRecord> actors, List<ExpensesRecord> expenses,
            List<AllocationsRecord> allocations, List<SettlementsRecord> settlements, List<ChangeRecordsRecord> changeRecords) {

        /** The state of a database in which nothing Finance-owned was committed. */
        public static CommittedState empty() {
            return new CommittedState(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    public static void seedRoot(IntegrationTestContext fixture, UUID id, FinancialGroupState state, long revision)
            throws SQLException {
        Objects.requireNonNull(fixture, "fixture");
        IntegrationTestContext.seedCommitted(fixture.database(), connection -> seedRoot(connection, id, state, revision));
    }

    /** Seeds a root on the given connection, for example the one of an Integration test's rollback transaction. */
    public static void seedRoot(Connection connection, UUID id, FinancialGroupState state, long revision) {
        db(connection).insertInto(GROUPS)
                .set(GROUPS.ID, Objects.requireNonNull(id, "id"))
                .set(GROUPS.STATE, toDatabase(state))
                .set(GROUPS.CURRENT_REVISION, revision)
                .set(GROUPS.CREATED_AT, SEEDED_AT)
                .execute();
    }

    /** Seeds an actor of an existing root with {@link #SEEDED_AT} as creation and update time. */
    public static void seedActor(IntegrationTestContext fixture, FinancialActor actor) throws SQLException {
        Objects.requireNonNull(fixture, "fixture");
        IntegrationTestContext.seedCommitted(fixture.database(), connection -> seedActor(connection, actor));
    }

    /** Seeds an actor on the given connection; see {@link #seedActor(IntegrationTestContext, FinancialActor)}. */
    public static void seedActor(Connection connection, FinancialActor actor) {
        Objects.requireNonNull(actor, "actor");
        db(connection).insertInto(ACTORS)
                .set(ACTORS.GROUP_ID, actor.groupId())
                .set(ACTORS.USER_ID, actor.userId())
                .set(ACTORS.DELETED, actor.state() == MembershipState.REMOVED)
                .set(ACTORS.UPSTREAM_REVISION, actor.upstreamRevision())
                .set(ACTORS.CREATED_AT, SEEDED_AT)
                .set(ACTORS.UPDATED_AT, SEEDED_AT)
                .execute();
    }

    /** Seeds the given number of active actors of an existing root in one statement and returns their user IDs. */
    public static List<UUID> seedActiveActors(IntegrationTestContext fixture, UUID groupId, int count)
            throws SQLException {
        Objects.requireNonNull(fixture, "fixture");
        Objects.requireNonNull(groupId, "groupId");
        List<UUID> users = new ArrayList<>(count);
        IntegrationTestContext.seedCommitted(fixture.database(), connection -> users.addAll(db(connection).fetch("""
                insert into finance.actors (group_id, user_id, deleted, upstream_revision, created_at, updated_at)
                select ?::uuid, gen_random_uuid(), false, 1, ?::timestamptz, ?::timestamptz from generate_series(1, ?::int)
                returning user_id""", groupId, SEEDED_AT, SEEDED_AT, count).getValues(0, UUID.class)));
        return users;
    }

    /**
     * Seeds a complete expense version, its shares and its journal entry, recorded for the payer, as
     * the history store would append them. The root is not changed: seed it at a revision of at least
     * the version's, and seed the payer and participants as actors first.
     */
    public static void seedExpense(IntegrationTestContext fixture, ExpenseVersion version, ChangeKind kind)
            throws SQLException {
        Objects.requireNonNull(fixture, "fixture");
        IntegrationTestContext.seedCommitted(fixture.database(), connection -> seedExpense(connection, version, kind));
    }

    /** Seeds an expense version on the given connection; see {@link #seedExpense(IntegrationTestContext, ExpenseVersion, ChangeKind)}. */
    public static void seedExpense(Connection connection, ExpenseVersion version, ChangeKind kind) {
        seedExpense(connection, version, kind, version.payerId(), SEEDED_AT);
    }

    /**
     * Seeds an expense version on the given connection with a journal entry recorded for the given
     * actor at the given time, for provenance that differs from the payer or between versions.
     */
    public static void seedExpense(Connection connection, ExpenseVersion version, ChangeKind kind, UUID actorId,
            OffsetDateTime recordedAt) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(recordedAt, "recordedAt");
        ExpenseChange change = new ExpenseChange(version, kind);
        long revision = version.revision().value();
        DSLContext db = db(connection);
        db.insertInto(EXPENSES)
                .set(EXPENSES.GROUP_ID, version.groupId())
                .set(EXPENSES.KEY, version.key())
                .set(EXPENSES.REVISION, revision)
                .set(EXPENSES.PAYER_ID, version.payerId())
                .set(EXPENSES.NAME, version.name())
                .set(EXPENSES.DESCRIPTION, version.description())
                .set(EXPENSES.TOTAL_AMOUNT_MINOR, (long) version.total().value())
                .set(EXPENSES.SPLIT_STRATEGY, toDatabase(version.splitStrategy()))
                .set(EXPENSES.DELETED, version.deleted())
                .execute();
        InsertValuesStep5<AllocationsRecord, UUID, UUID, Long, UUID, Long> shares = db.insertInto(ALLOCATIONS,
                ALLOCATIONS.GROUP_ID, ALLOCATIONS.EXPENSE_KEY, ALLOCATIONS.EXPENSE_REVISION,
                ALLOCATIONS.PARTICIPANT_ID, ALLOCATIONS.AMOUNT_MINOR);
        for (Allocation share : version.shares()) {
            shares = shares.values(version.groupId(), version.key(), revision, share.participantId(),
                    (long) share.amount().value());
        }
        shares.execute();
        db.insertInto(CHANGE_RECORDS)
                .set(CHANGE_RECORDS.GROUP_ID, version.groupId())
                .set(CHANGE_RECORDS.REVISION, revision)
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.expense)
                .set(CHANGE_RECORDS.KIND, toDatabase(change.kind()))
                .set(CHANGE_RECORDS.ACTOR_ID, actorId)
                .set(CHANGE_RECORDS.EXPENSE_KEY, version.key())
                .set(CHANGE_RECORDS.CREATED_AT, recordedAt)
                .execute();
    }

    /**
     * Seeds a lifecycle journal entry on the given connection. The root is not changed: seed it at a
     * revision of at least the entry's and with the state the journal implies, and seed the actor first.
     */
    public static void seedTransition(Connection connection, UUID groupId, long revision, UUID actorId,
            FinancialGroupState newState, OffsetDateTime recordedAt) {
        db(connection).insertInto(CHANGE_RECORDS)
                .set(CHANGE_RECORDS.GROUP_ID, Objects.requireNonNull(groupId, "groupId"))
                .set(CHANGE_RECORDS.REVISION, revision)
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.group)
                .set(CHANGE_RECORDS.KIND,
                        de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.update)
                .set(CHANGE_RECORDS.ACTOR_ID, Objects.requireNonNull(actorId, "actorId"))
                .set(CHANGE_RECORDS.NEW_STATE, toDatabase(newState))
                .set(CHANGE_RECORDS.CREATED_AT, Objects.requireNonNull(recordedAt, "recordedAt"))
                .execute();
    }

    /** Seeds a committed Settlement with its journal entry; see the {@code Connection} variant. */
    public static void seedSettlement(IntegrationTestContext fixture, UUID groupId, long revision, UUID sender,
            UUID recipient) throws SQLException {
        Objects.requireNonNull(fixture, "fixture");
        IntegrationTestContext.seedCommitted(fixture.database(),
                connection -> seedSettlement(connection, groupId, revision, sender, recipient));
    }

    /** Seeds a five-cent creation with a fresh key; the root and actors must be seeded already. */
    public static void seedSettlement(Connection connection, UUID groupId, long revision, UUID sender,
            UUID recipient) {
        seedSettlement(connection, new SettlementVersion(groupId, UUID.randomUUID(), new FinancialRevision(revision),
                sender, recipient, new ExpenseAmount(5), false), ChangeKind.CREATE, sender, SEEDED_AT);
    }

    /** Seeds an exact Settlement version and provenance without advancing the root. */
    public static void seedSettlement(Connection connection, SettlementVersion version, ChangeKind kind, UUID author,
            OffsetDateTime recordedAt) {
        SettlementChange change = new SettlementChange(version, kind);
        DSLContext db = db(connection);
        db.insertInto(SETTLEMENTS)
                .set(SETTLEMENTS.GROUP_ID, version.groupId())
                .set(SETTLEMENTS.KEY, version.key())
                .set(SETTLEMENTS.REVISION, version.revision().value())
                .set(SETTLEMENTS.SENDER_ID, version.senderId())
                .set(SETTLEMENTS.RECIPIENT_ID, version.recipientId())
                .set(SETTLEMENTS.AMOUNT_MINOR, (long) version.amount().value())
                .set(SETTLEMENTS.DELETED, version.deleted())
                .execute();
        db.insertInto(CHANGE_RECORDS)
                .set(CHANGE_RECORDS.GROUP_ID, version.groupId())
                .set(CHANGE_RECORDS.REVISION, version.revision().value())
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.settlement)
                .set(CHANGE_RECORDS.KIND, toDatabase(change.kind()))
                .set(CHANGE_RECORDS.ACTOR_ID, author)
                .set(CHANGE_RECORDS.SETTLEMENT_KEY, version.key())
                .set(CHANGE_RECORDS.CREATED_AT, recordedAt)
                .execute();
    }

    public static List<SettlementVersion> settlementVersions(IntegrationTestContext fixture, UUID groupId)
            throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            return db(connection).selectFrom(SETTLEMENTS).where(SETTLEMENTS.GROUP_ID.eq(groupId))
                    .orderBy(SETTLEMENTS.KEY, SETTLEMENTS.REVISION)
                    .fetch(row -> new SettlementVersion(row.getGroupId(), row.getKey(),
                            new FinancialRevision(row.getRevision()), row.getSenderId(), row.getRecipientId(),
                            ExpenseAmount.fromStored(row.getAmountMinor()), row.getDeleted()));
        }
    }

    /** The group's committed expense versions with their shares, ordered by key and revision. */
    public static List<ExpenseVersion> expenseVersions(IntegrationTestContext fixture, UUID groupId)
            throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            DSLContext db = db(connection);
            List<ExpenseVersion> versions = new ArrayList<>();
            for (ExpensesRecord row : db.selectFrom(EXPENSES).where(EXPENSES.GROUP_ID.eq(groupId))
                    .orderBy(EXPENSES.KEY, EXPENSES.REVISION).fetch()) {
                List<Allocation> shares = db.selectFrom(ALLOCATIONS)
                        .where(ALLOCATIONS.GROUP_ID.eq(groupId).and(ALLOCATIONS.EXPENSE_KEY.eq(row.getKey()))
                                .and(ALLOCATIONS.EXPENSE_REVISION.eq(row.getRevision())))
                        .fetch(share -> new Allocation(share.getParticipantId(),
                                ExpenseAmount.fromStored(share.getAmountMinor())));
                versions.add(new ExpenseVersion(groupId, row.getKey(), new FinancialRevision(row.getRevision()),
                        row.getPayerId(), row.getName(), row.getDescription(),
                        ExpenseAmount.fromStored(row.getTotalAmountMinor()), toDomain(row.getSplitStrategy()),
                        row.getDeleted(), shares));
            }
            return versions;
        }
    }

    /** The group's committed journal entries, ordered by revision. */
    public static List<ChangeRecordsRecord> changeRecords(IntegrationTestContext fixture, UUID groupId)
            throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            return db(connection).selectFrom(CHANGE_RECORDS).where(CHANGE_RECORDS.GROUP_ID.eq(groupId))
                    .orderBy(CHANGE_RECORDS.REVISION).fetch();
        }
    }

    public static Optional<FinancialGroup> root(IntegrationTestContext fixture, UUID id) throws SQLException {
        return rootRow(fixture, id).map(row -> new FinancialGroup(row.getId(), toDomain(row.getState()),
                new FinancialRevision(row.getCurrentRevision())));
    }

    public static Optional<GroupsRecord> rootRow(IntegrationTestContext fixture, UUID id) throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            return db(connection).selectFrom(GROUPS).where(GROUPS.ID.eq(id)).fetchOptional();
        }
    }

    /** The group's committed actors, ordered by user ID. */
    public static List<FinancialActor> actors(IntegrationTestContext fixture, UUID groupId) throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            return db(connection).selectFrom(ACTORS).where(ACTORS.GROUP_ID.eq(groupId)).orderBy(ACTORS.USER_ID)
                    .fetch(FinanceTestFixture::toDomain);
        }
    }

    public static ActorsRecord actorRow(IntegrationTestContext fixture, UUID groupId, UUID userId)
            throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            return db(connection).selectFrom(ACTORS)
                    .where(ACTORS.GROUP_ID.eq(groupId).and(ACTORS.USER_ID.eq(userId))).fetchSingle();
        }
    }

    public static CommittedState committedState(IntegrationTestContext fixture) throws SQLException {
        try (Connection connection = fixture.connectAsApplication()) {
            DSLContext db = db(connection);
            return new CommittedState(db.selectFrom(GROUPS).orderBy(GROUPS.ID).fetch(),
                    db.selectFrom(ACTORS).orderBy(ACTORS.GROUP_ID, ACTORS.USER_ID).fetch(),
                    db.selectFrom(EXPENSES).orderBy(EXPENSES.GROUP_ID, EXPENSES.KEY, EXPENSES.REVISION).fetch(),
                    db.selectFrom(ALLOCATIONS).orderBy(ALLOCATIONS.GROUP_ID, ALLOCATIONS.EXPENSE_KEY,
                            ALLOCATIONS.EXPENSE_REVISION, ALLOCATIONS.PARTICIPANT_ID).fetch(),
                    db.selectFrom(SETTLEMENTS).orderBy(SETTLEMENTS.GROUP_ID, SETTLEMENTS.KEY, SETTLEMENTS.REVISION).fetch(),
                    db.selectFrom(CHANGE_RECORDS).orderBy(CHANGE_RECORDS.GROUP_ID, CHANGE_RECORDS.REVISION).fetch());
        }
    }

    /** Holds an existing root's lock on an independent connection until the caller ends its transaction. */
    public static Connection lockRoot(IntegrationTestContext fixture, UUID id) throws SQLException {
        return PostgresLockWaits.holdLocks(fixture, "SELECT id FROM finance.groups WHERE id = ? FOR UPDATE", id);
    }

    private static DSLContext db(Connection connection) {
        return DSL.using(connection, SQLDialect.POSTGRES);
    }

    private static FinancialActor toDomain(ActorsRecord row) {
        return new FinancialActor(row.getGroupId(), row.getUserId(),
                row.getDeleted() ? MembershipState.REMOVED : MembershipState.ACTIVE, row.getUpstreamRevision());
    }

    private static FinancialGroupState toDomain(GroupState state) {
        return switch (state) {
            case provisioning -> FinancialGroupState.PROVISIONING;
            case open -> FinancialGroupState.OPEN;
            case closed -> FinancialGroupState.CLOSED;
            case archived -> FinancialGroupState.ARCHIVED;
        };
    }

    private static SplitStrategy toDomain(
            de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy strategy) {
        return switch (strategy) {
            case equal -> SplitStrategy.EQUAL;
            case fixed -> SplitStrategy.FIXED;
        };
    }

    private static de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy toDatabase(
            SplitStrategy strategy) {
        return switch (strategy) {
            case EQUAL -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.equal;
            case FIXED -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.fixed;
        };
    }

    private static de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind toDatabase(
            ChangeKind kind) {
        return switch (kind) {
            case CREATE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.create;
            case UPDATE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.update;
            case DELETE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.delete;
        };
    }

    private static GroupState toDatabase(FinancialGroupState state) {
        return switch (Objects.requireNonNull(state, "state")) {
            case PROVISIONING -> GroupState.provisioning;
            case OPEN -> GroupState.open;
            case CLOSED -> GroupState.closed;
            case ARCHIVED -> GroupState.archived;
        };
    }
}
