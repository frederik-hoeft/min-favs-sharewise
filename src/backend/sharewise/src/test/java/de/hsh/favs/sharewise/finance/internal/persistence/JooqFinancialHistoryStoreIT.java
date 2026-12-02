package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ExpensesRecord;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/** History port mapping, latest-version reads and fail-closed append preconditions within one rollback-only segment. */
@Tag("integration")
class JooqFinancialHistoryStoreIT extends IntegrationTestBase {

    @Test
    void appendsCompleteVersionWithSharesAndJournalEntryAndReadsItBack() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            UUID payer = actor(scope, root.id());
            UUID participant = actor(scope, root.id());
            UUID key = history.newExpenseKey();
            FinancialGroup advanced = advance(scope, root);
            ExpenseVersion version = new ExpenseVersion(root.id(), key, advanced.currentRevision(), payer, "Pizza",
                    null, new ExpenseAmount(ExpenseAmount.MAX_VALUE), SplitStrategy.FIXED, false,
                    List.of(share(participant, ExpenseAmount.MAX_VALUE), share(payer, 0)));
            history.append(advanced, payer, new ExpenseChange(version, ChangeKind.CREATE));

            assertEquals(Optional.of(version), history.latestExpenseVersion(root.id(), key));
            ExpensesRecord row = db.selectFrom(EXPENSES).where(EXPENSES.GROUP_ID.eq(root.id())).fetchSingle();
            assertEquals(1L, row.getRevision());
            assertEquals(payer, row.getPayerId());
            assertEquals("Pizza", row.getName());
            assertNull(row.getDescription());
            assertEquals((long) ExpenseAmount.MAX_VALUE, row.getTotalAmountMinor());
            assertEquals(de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.fixed,
                    row.getSplitStrategy());
            assertEquals(false, row.getDeleted());
            assertEquals(2, db.fetchCount(ALLOCATIONS, ALLOCATIONS.GROUP_ID.eq(root.id())
                    .and(ALLOCATIONS.EXPENSE_KEY.eq(key)).and(ALLOCATIONS.EXPENSE_REVISION.eq(1L))));
            ChangeRecordsRecord journal = db.selectFrom(CHANGE_RECORDS)
                    .where(CHANGE_RECORDS.GROUP_ID.eq(root.id())).fetchSingle();
            assertEquals(1L, journal.getRevision());
            assertEquals(ChangeSubject.expense, journal.getSubject());
            assertEquals(de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.create,
                    journal.getKind());
            assertEquals(payer, journal.getActorId());
            assertEquals(key, journal.getExpenseKey());
            assertNull(journal.getNewState());
        }));
    }

    @Test
    void latestVersionIsTheGreatestRevisionIncludingTombstonesAndGroupLocal() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            FinancialGroup otherRoot = openRoot(scope);
            UUID payer = actor(scope, root.id());
            UUID participant = actor(scope, root.id());
            UUID first = history.newExpenseKey();
            UUID second = history.newExpenseKey();

            FinancialGroup r1 = advance(scope, root);
            ExpenseVersion created = new ExpenseVersion(root.id(), first, r1.currentRevision(), payer, "Pizza", null,
                    new ExpenseAmount(10), SplitStrategy.EQUAL, false, List.of(share(payer, 5), share(participant, 5)));
            history.append(r1, payer, new ExpenseChange(created, ChangeKind.CREATE));
            FinancialGroup r2 = advance(scope, r1);
            ExpenseVersion other = new ExpenseVersion(root.id(), second, r2.currentRevision(), participant, "Taxi",
                    "Airport", new ExpenseAmount(3), SplitStrategy.FIXED, false, List.of(share(payer, 3)));
            history.append(r2, participant, new ExpenseChange(other, ChangeKind.CREATE));
            FinancialGroup r3 = advance(scope, r2);
            ExpenseVersion corrected = new ExpenseVersion(root.id(), first, r3.currentRevision(), payer, "Pizza Friday",
                    "With drinks", new ExpenseAmount(12), SplitStrategy.FIXED, false,
                    List.of(share(payer, 0), share(participant, 12)));
            history.append(r3, payer, new ExpenseChange(corrected, ChangeKind.UPDATE));
            assertEquals(Optional.of(corrected), history.latestExpenseVersion(root.id(), first));
            FinancialGroup r4 = advance(scope, r3);
            ExpenseVersion tombstone = corrected.tombstoneAt(r4.currentRevision());
            history.append(r4, payer, new ExpenseChange(tombstone, ChangeKind.DELETE));

            assertEquals(Optional.of(tombstone), history.latestExpenseVersion(root.id(), first));
            assertEquals(Optional.of(other), history.latestExpenseVersion(root.id(), second));
            assertEquals(Optional.empty(), history.latestExpenseVersion(root.id(), UUID.randomUUID()));
            assertEquals(Optional.empty(), history.latestExpenseVersion(otherRoot.id(), first), "Keys are group-local");
            assertEquals(3, db.fetchCount(EXPENSES, EXPENSES.GROUP_ID.eq(root.id()).and(EXPENSES.KEY.eq(first))),
                    "Earlier versions remain unchanged");
            assertEquals(List.of(1L, 2L, 3L, 4L), db.select(CHANGE_RECORDS.REVISION).from(CHANGE_RECORDS)
                    .where(CHANGE_RECORDS.GROUP_ID.eq(root.id())).orderBy(CHANGE_RECORDS.REVISION)
                    .fetch(CHANGE_RECORDS.REVISION));
            assertEquals(List.of("create", "create", "update", "delete"), db.select(CHANGE_RECORDS.KIND)
                    .from(CHANGE_RECORDS).where(CHANGE_RECORDS.GROUP_ID.eq(root.id()))
                    .orderBy(CHANGE_RECORDS.REVISION).fetch(record -> record.value1().getLiteral()));
        }));
    }

    @Test
    void rejectsKeyLifecycleViolationsBeforeWriting() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            UUID payer = actor(scope, root.id());
            UUID key = history.newExpenseKey();
            FinancialGroup r1 = advance(scope, root);
            ExpenseVersion created = live(r1, key, payer);
            history.append(r1, payer, new ExpenseChange(created, ChangeKind.CREATE));

            FinancialGroup r2 = advance(scope, r1);
            UUID unknown = history.newExpenseKey();
            assertLifecycleRejected(() -> history.append(r2, payer, new ExpenseChange(live(r2, key, payer),
                    ChangeKind.CREATE)));
            assertLifecycleRejected(() -> history.append(r2, payer, new ExpenseChange(live(r2, unknown, payer),
                    ChangeKind.UPDATE)));
            assertLifecycleRejected(() -> history.append(r2, payer, new ExpenseChange(
                    deleted(r2, unknown, payer), ChangeKind.DELETE)));
            assertHistorySize(db, root.id(), 1);

            history.append(r2, payer, new ExpenseChange(created.tombstoneAt(r2.currentRevision()), ChangeKind.DELETE));
            FinancialGroup r3 = advance(scope, r2);
            assertLifecycleRejected(() -> history.append(r3, payer, new ExpenseChange(live(r3, key, payer),
                    ChangeKind.UPDATE)));
            assertLifecycleRejected(() -> history.append(r3, payer, new ExpenseChange(
                    created.tombstoneAt(r3.currentRevision()), ChangeKind.DELETE)));
            assertLifecycleRejected(() -> history.append(r3, payer, new ExpenseChange(live(r3, key, payer),
                    ChangeKind.CREATE)), "A deleted key is never reused");
            assertHistorySize(db, root.id(), 2);
        }));
    }

    @Test
    void rejectsSnapshotsThatAreNotTheAdvancedRootBeforeWriting() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            FinancialGroup otherRoot = openRoot(scope);
            UUID payer = actor(scope, root.id());
            FinancialGroup advanced = advance(scope, root);
            UUID key = history.newExpenseKey();
            ExpenseChange change = new ExpenseChange(live(advanced, key, payer), ChangeKind.CREATE);
            FinancialGroup otherGroup = new FinancialGroup(otherRoot.id(), FinancialGroupState.OPEN,
                    advanced.currentRevision());
            FinancialGroup otherRevision = new FinancialGroup(root.id(), FinancialGroupState.OPEN, new FinancialRevision(2));
            FinancialGroup provisioning = new FinancialGroup(root.id(), FinancialGroupState.PROVISIONING,
                    advanced.currentRevision());
            for (FinancialGroup mismatch : List.of(root, otherGroup, otherRevision, provisioning)) {
                assertTranslated(IllegalArgumentException.class, () -> history.append(mismatch, payer, change));
            }
            assertThrows(NullPointerException.class, () -> history.append(null, payer, change));
            assertThrows(NullPointerException.class, () -> history.append(advanced, null, change));
            assertThrows(NullPointerException.class, () -> history.append(advanced, payer, null));
            assertThrows(NullPointerException.class, () -> history.latestExpenseVersion(null, key));
            assertThrows(NullPointerException.class, () -> history.latestExpenseVersion(root.id(), null));
            assertHistorySize(db, root.id(), 0);
            assertHistorySize(db, otherRoot.id(), 0);
        }));
    }

    @Test
    void rejectsAFabricatedSnapshotWhoseRevisionTheRootHasNotAllocated() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            UUID payer = actor(scope, root.id());
            // Skips advanceRevision: the root stays at revision 0 while the snapshot claims revision 1.
            FinancialGroup fabricated = new FinancialGroup(root.id(), root.state(), root.currentRevision().next());
            ExpenseChange change = new ExpenseChange(live(fabricated, history.newExpenseKey(), payer), ChangeKind.CREATE);
            assertTranslated(IllegalArgumentException.class, () -> history.append(fabricated, payer, change));
            assertHistorySize(db, root.id(), 0);
            FinancialGroup advanced = advance(scope, root);
            FinancialGroup ahead = new FinancialGroup(root.id(), root.state(), advanced.currentRevision().next());
            ExpenseChange aheadChange = new ExpenseChange(live(ahead, history.newExpenseKey(), payer), ChangeKind.CREATE);
            assertTranslated(IllegalArgumentException.class, () -> history.append(ahead, payer, aheadChange));
            assertHistorySize(db, root.id(), 0);
            history.append(advanced, payer, new ExpenseChange(live(advanced, history.newExpenseKey(), payer),
                    ChangeKind.CREATE));
            assertHistorySize(db, root.id(), 1);
        }));
    }

    @Test
    void writesSharesBeyondTheBindParameterLimitOfOneStatement() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            // 13108 rows of five bind values each exceed PostgreSQL's 65535 parameters per statement.
            int count = 13_108;
            List<UUID> participants = db.fetch("""
                    insert into finance.actors (group_id, user_id, deleted, upstream_revision)
                    select ?::uuid, gen_random_uuid(), false, 1 from generate_series(1, ?::int)
                    returning user_id""", root.id(), count).getValues(0, UUID.class);
            List<Allocation> shares = new ArrayList<>(count);
            for (UUID participant : participants) {
                shares.add(share(participant, 1));
            }
            FinancialGroup advanced = advance(scope, root);
            UUID key = history.newExpenseKey();
            ExpenseVersion version = new ExpenseVersion(root.id(), key, advanced.currentRevision(), participants.getFirst(),
                    "Festival", null, new ExpenseAmount(count), SplitStrategy.EQUAL, false, shares);
            history.append(advanced, participants.getFirst(), new ExpenseChange(version, ChangeKind.CREATE));
            assertEquals(count, db.fetchCount(ALLOCATIONS, ALLOCATIONS.GROUP_ID.eq(root.id())));
            assertEquals(Optional.of(version), history.latestExpenseVersion(root.id(), key));
        }));
    }

    @Test
    void generatesDistinctUuidVersionSevenKeys() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            UUID first = history.newExpenseKey();
            UUID second = history.newExpenseKey();
            assertEquals(7, first.version());
            assertEquals(7, second.version());
            assertNotEquals(first, second);
        }));
    }

    @Test
    void propagatesReferenceViolationsAsDataIntegrityFailures() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            UUID payer = actor(scope, root.id());
            FinancialGroup advanced = advance(scope, root);
            // The participant is no actor of this group; the failure aborts this segment, so it comes last.
            ExpenseVersion version = new ExpenseVersion(root.id(), history.newExpenseKey(), advanced.currentRevision(),
                    payer, "Pizza", null, new ExpenseAmount(1), SplitStrategy.EQUAL, false,
                    List.of(share(UUID.randomUUID(), 1)));
            assertThrows(DataIntegrityViolationException.class,
                    () -> history.append(advanced, payer, new ExpenseChange(version, ChangeKind.CREATE)));
        }));
    }

    @Test
    void everyOperationRequiresAnActiveSegment() {
        runServiceTest(FinancialHistoryStore.class, (history, scope) -> {
            UUID group = UUID.randomUUID();
            UUID payer = UUID.randomUUID();
            FinancialGroup advanced = new FinancialGroup(group, FinancialGroupState.OPEN, new FinancialRevision(1));
            ExpenseChange change = new ExpenseChange(live(advanced, UUID.randomUUID(), payer), ChangeKind.CREATE);
            assertNoActiveSegment(history::newExpenseKey);
            assertNoActiveSegment(() -> history.latestExpenseVersion(group, UUID.randomUUID()));
            assertNoActiveSegment(() -> history.append(advanced, payer, change));
        });
    }

    private static ExpenseVersion live(FinancialGroup advanced, UUID key, UUID payer) {
        return new ExpenseVersion(advanced.id(), key, advanced.currentRevision(), payer, "Pizza", null,
                new ExpenseAmount(1), SplitStrategy.EQUAL, false, List.of(share(payer, 1)));
    }

    private static ExpenseVersion deleted(FinancialGroup advanced, UUID key, UUID payer) {
        return new ExpenseVersion(advanced.id(), key, advanced.currentRevision(), payer, "Pizza", null,
                new ExpenseAmount(1), SplitStrategy.EQUAL, true, List.of(share(payer, 1)));
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    private static FinancialGroup openRoot(IntegrationTestScope scope) {
        FinancialGroupStore roots = scope.resolve(FinancialGroupStore.class);
        return roots.activate(roots.ensureAndLock(UUID.randomUUID()));
    }

    private static UUID actor(IntegrationTestScope scope, UUID groupId) {
        UUID user = UUID.randomUUID();
        scope.resolve(FinancialActorStore.class).insert(new FinancialActor(groupId, user, MembershipState.ACTIVE, 1));
        return user;
    }

    private static FinancialGroup advance(IntegrationTestScope scope, FinancialGroup locked) {
        return scope.resolve(FinancialGroupStore.class).advanceRevision(locked);
    }

    private static void assertHistorySize(DSLContext db, UUID groupId, int versions) {
        assertEquals(versions, db.fetchCount(EXPENSES, EXPENSES.GROUP_ID.eq(groupId)));
        assertEquals(versions, db.fetchCount(CHANGE_RECORDS, CHANGE_RECORDS.GROUP_ID.eq(groupId)));
    }

    private static void inSegment(IntegrationTestScope scope, Consumer<DSLContext> work) {
        scope.resolve(Transactions.class).execute(() -> {
            work.accept(scope.resolve(JooqAccess.class).dsl());
            return TransactionOutcome.abstain(null);
        });
    }

    private static void assertLifecycleRejected(Executable operation) {
        assertLifecycleRejected(operation, "Key lifecycle violation");
    }

    private static void assertLifecycleRejected(Executable operation, String message) {
        InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class, operation,
                message);
        assertInstanceOf(IllegalStateException.class, failure.getCause(), message);
    }

    /** The real {@code @Repository} proxy translates argument and state exceptions, keeping the original cause. */
    private static void assertTranslated(Class<? extends RuntimeException> expected, Executable operation) {
        InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class, operation);
        assertInstanceOf(expected, failure.getCause());
    }

    private static void assertNoActiveSegment(Executable operation) {
        InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class, operation);
        assertEquals("No active logical transaction segment",
                assertInstanceOf(IllegalStateException.class, failure.getCause()).getMessage());
    }
}
