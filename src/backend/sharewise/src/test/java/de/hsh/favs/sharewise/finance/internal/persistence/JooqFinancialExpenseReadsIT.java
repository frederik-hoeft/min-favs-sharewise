package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseDetail;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseList;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseSummary;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadStore;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestScope;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import java.sql.Connection;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * Expense list and detail projections on PostgreSQL (QRY-T05 to T08 at store level): effective
 * selection at every bound, exact provenance, stored shares and actor sets, each read in one
 * statement within one rollback-only segment after the state was seeded.
 *
 * <p>User IDs are chosen so that canonical lexical order differs from Java's signed
 * {@code UUID.compareTo}: IDs starting with {@code 8} or above sort last canonically, but first signed.
 */
@Tag("integration")
class JooqFinancialExpenseReadsIT extends IntegrationTestBase {

    private static final UUID PAYER = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final UUID AUTHOR = UUID.fromString("a0000000-0000-4000-8000-000000000001");
    private static final UUID A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID C = UUID.fromString("30000000-0000-4000-8000-000000000001");

    @Test
    void selectsTheEffectiveVersionWithItsOwnProvenanceAtEveryBound() {
        History history = new History();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(history::seed);
            UUID caller = UUID.randomUUID();
            inSegment(scope, () -> {
                // T05: absent, v1, v1, v3, v3, absent; the unrelated expenses as of each bound.
                List<List<ExpenseSummary>> lists = List.of(
                        List.of(),
                        List.of(history.summary(history.v1)),
                        List.of(history.summary(history.unrelatedOne), history.summary(history.v1)),
                        List.of(history.summary(history.v3), history.summary(history.unrelatedOne)),
                        List.of(history.summary(history.unrelatedTwo), history.summary(history.v3),
                                history.summary(history.unrelatedOne)),
                        List.of(history.summary(history.unrelatedTwo), history.summary(history.unrelatedOne)));
                List<Optional<ExpenseVersion>> details = List.of(Optional.empty(), Optional.of(history.v1),
                        Optional.of(history.v1), Optional.of(history.v3), Optional.of(history.v3), Optional.empty());
                for (int revision = 0; revision <= 5; revision++) {
                    RevisionBound bound = at(revision);
                    FinancialView<ExpenseList> list = reads.expenses(history.group, bound, caller).resolved()
                            .orElseThrow();
                    assertEquals(new FinancialSnapshot(history.group, new FinancialRevision(revision),
                            FinancialGroupState.OPEN), list.snapshot(), "bound " + revision);
                    // T06: each item's change is the selected version's own entry, compared to the microsecond.
                    assertEquals(lists.get(revision), list.projection().items(), "list at " + revision);
                    Optional<ExpenseDetail> detail = reads.expense(history.group, history.key, bound, caller)
                            .resolved().orElseThrow().projection();
                    assertEquals(details.get(revision).map(history::summary), detail.map(ExpenseDetail::expense),
                            "detail at " + revision);
                    assertEquals(details.get(revision).map(ExpenseVersion::shares), detail.map(ExpenseDetail::shares),
                            "shares at " + revision);
                }
                assertEquals(lists.get(5), reads.expenses(history.group, RevisionBound.current(), caller)
                        .resolved().orElseThrow().projection().items());
                assertEquals(Optional.empty(), reads.expense(history.group, history.key, RevisionBound.current(),
                        caller).resolved().orElseThrow().projection());

                // The correction's author is not its payer, and both are referenced; the caller has no actor.
                assertEquals(List.of(active(PAYER), active(AUTHOR)),
                        reads.expenses(history.group, at(3), caller).resolved().orElseThrow().projection().actors());
                assertEquals(List.of(active(A), active(PAYER), active(AUTHOR)), reads.expense(history.group,
                        history.key, at(3), caller).resolved().orElseThrow().projection().orElseThrow().actors());
            });
        });
    }

    @Test
    void returnsStoredSharesExactlyWithAFormerParticipant() {
        UUID group = UUID.randomUUID();
        UUID remainder = UUID.randomUUID();
        UUID zero = UUID.randomUUID();
        // Today's equal split gives the remainder to A, the lowest ID; this stored version gave it to C.
        ExpenseVersion stored = version(group, remainder, 1, A, "Remainder", SplitStrategy.EQUAL,
                List.of(share(C, 34), share(A, 33), share(B, 33)));
        ExpenseVersion zeroShare = version(group, zero, 2, B, "Zero", SplitStrategy.FIXED,
                List.of(share(C, 50), share(A, 0)));
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 2);
                seedActors(connection, group, MembershipState.ACTIVE, A, B);
                // C left the group after both expenses: their shares stay, with their current status.
                seedActors(connection, group, MembershipState.REMOVED, C);
                FinanceTestFixture.seedExpense(connection, stored, ChangeKind.CREATE);
                FinanceTestFixture.seedExpense(connection, zeroShare, ChangeKind.CREATE);
            });
            inSegment(scope, () -> {
                ExpenseDetail remainderDetail = reads.expense(group, remainder, RevisionBound.current(), A).resolved()
                        .orElseThrow().projection().orElseThrow();
                assertEquals(List.of(share(A, 33), share(B, 33), share(C, 34)), remainderDetail.shares());
                assertEquals(3, remainderDetail.expense().participantCount());
                assertEquals(List.of(active(A), active(B), removed(C)), remainderDetail.actors());

                ExpenseDetail zeroDetail = reads.expense(group, zero, RevisionBound.current(), A).resolved()
                        .orElseThrow().projection().orElseThrow();
                assertEquals(List.of(share(A, 0), share(C, 50)), zeroDetail.shares());
                assertEquals(SplitStrategy.FIXED, zeroDetail.expense().splitStrategy());
                assertEquals(List.of(active(A), active(B), removed(C)), zeroDetail.actors());

                assertEquals(List.of(2, 3), reads.expenses(group, RevisionBound.current(), A).resolved().orElseThrow()
                        .projection().items().stream().map(ExpenseSummary::participantCount).toList());
            });
        });
    }

    /** The caller situations of QRY-T08 with the actor sets they produce. */
    enum Caller {
        PAYER_OF_THE_EXPENSE(ActorSetGroup.PAYER, List.of(ActorSetGroup.PAYER),
                List.of(ActorSetGroup.PARTICIPANT, ActorSetGroup.PAYER)),
        PARTICIPANT_ONLY(ActorSetGroup.PARTICIPANT, List.of(ActorSetGroup.PARTICIPANT, ActorSetGroup.PAYER),
                List.of(ActorSetGroup.PARTICIPANT, ActorSetGroup.PAYER)),
        UNINVOLVED_ACTIVE(ActorSetGroup.UNINVOLVED, List.of(ActorSetGroup.PAYER, ActorSetGroup.UNINVOLVED),
                List.of(ActorSetGroup.PARTICIPANT, ActorSetGroup.PAYER, ActorSetGroup.UNINVOLVED)),
        INACTIVE(ActorSetGroup.INACTIVE, List.of(ActorSetGroup.INACTIVE, ActorSetGroup.PAYER),
                List.of(ActorSetGroup.PARTICIPANT, ActorSetGroup.INACTIVE, ActorSetGroup.PAYER)),
        WITHOUT_ACTOR(ActorSetGroup.WITHOUT_ACTOR, List.of(ActorSetGroup.PAYER),
                List.of(ActorSetGroup.PARTICIPANT, ActorSetGroup.PAYER));

        final UUID id;
        final List<UUID> listActors;
        final List<UUID> detailActors;

        Caller(UUID id, List<UUID> listActors, List<UUID> detailActors) {
            this.id = id;
            this.listActors = listActors;
            this.detailActors = detailActors;
        }
    }

    /** Users of the actor-set group, listed in their canonical order where the enum lists them. */
    private static final class ActorSetGroup {
        static final UUID PARTICIPANT = UUID.fromString("11000000-0000-4000-8000-000000000001");
        static final UUID INACTIVE = UUID.fromString("22000000-0000-4000-8000-000000000001");
        static final UUID WITHOUT_ACTOR = UUID.fromString("33000000-0000-4000-8000-000000000001");
        static final UUID PAYER = UUID.fromString("88000000-0000-4000-8000-000000000001");
        static final UUID UNINVOLVED = UUID.fromString("aa000000-0000-4000-8000-000000000001");
    }

    @ParameterizedTest
    @EnumSource(Caller.class)
    void actorSetsHoldReferencedActorsAndARetainedCallerWithCurrentStatus(Caller caller) {
        UUID group = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 2);
                seedActors(connection, group, MembershipState.ACTIVE, ActorSetGroup.PAYER, ActorSetGroup.UNINVOLVED);
                // The participant left after revision 1; INACTIVE was never involved.
                seedActors(connection, group, MembershipState.REMOVED, ActorSetGroup.PARTICIPANT,
                        ActorSetGroup.INACTIVE);
                FinanceTestFixture.seedExpense(connection, version(group, key, 1, ActorSetGroup.PAYER, "Shared",
                        SplitStrategy.EQUAL, List.of(share(ActorSetGroup.PAYER, 50),
                                share(ActorSetGroup.PARTICIPANT, 50))), ChangeKind.CREATE);
                FinanceTestFixture.seedExpense(connection, version(group, UUID.randomUUID(), 2, ActorSetGroup.PAYER,
                        "Alone", SplitStrategy.EQUAL, List.of(share(ActorSetGroup.PAYER, 10))), ChangeKind.CREATE);
            });
            inSegment(scope, () -> {
                for (RevisionBound bound : List.of(at(1), RevisionBound.current())) {
                    assertEquals(references(caller.listActors), reads.expenses(group, bound, caller.id).resolved()
                            .orElseThrow().projection().actors(), "list at " + bound);
                    assertEquals(references(caller.detailActors), reads.expense(group, key, bound, caller.id)
                            .resolved().orElseThrow().projection().orElseThrow().actors(), "detail at " + bound);
                }
            });
        });
    }

    @Test
    void anActivatedGroupAtRevisionZeroIsAnEmptySnapshot() {
        UUID group = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 0);
                seedActors(connection, group, MembershipState.ACTIVE, A, B);
            });
            inSegment(scope, () -> {
                for (RevisionBound bound : List.of(RevisionBound.current(), at(0))) {
                    FinancialView<ExpenseList> list = reads.expenses(group, bound, A).resolved().orElseThrow();
                    assertEquals(new FinancialSnapshot(group, new FinancialRevision(0), FinancialGroupState.OPEN),
                            list.snapshot());
                    assertEquals(new ExpenseList(List.of(), List.of(active(A))), list.projection());
                    assertEquals(Optional.empty(), reads.expense(group, UUID.randomUUID(), bound, A).resolved()
                            .orElseThrow().projection());
                }
            });
        });
    }

    @Test
    void closedAndArchivedGroupsAreReadable() {
        UUID closed = UUID.randomUUID();
        UUID archived = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, closed, FinancialGroupState.CLOSED, 1);
                FinanceTestFixture.seedRoot(connection, archived, FinancialGroupState.ARCHIVED, 1);
                seedActors(connection, closed, MembershipState.ACTIVE, A);
                seedActors(connection, archived, MembershipState.ACTIVE, A);
                FinanceTestFixture.seedExpense(connection, version(closed, key, 1, A, "Closed", SplitStrategy.EQUAL,
                        List.of(share(A, 10))), ChangeKind.CREATE);
                FinanceTestFixture.seedExpense(connection, version(archived, key, 1, A, "Archived",
                        SplitStrategy.EQUAL, List.of(share(A, 10))), ChangeKind.CREATE);
            });
            inSegment(scope, () -> {
                for (UUID group : List.of(closed, archived)) {
                    assertEquals(1, reads.expenses(group, RevisionBound.current(), A).resolved().orElseThrow()
                            .projection().items().size());
                    assertTrue(reads.expense(group, key, at(1), A).resolved().orElseThrow().projection().isPresent());
                }
            });
        });
    }

    @Test
    void readsAreGroupLocal() {
        UUID group = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID foreignKey = UUID.randomUUID();
        UUID ownKey = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 1);
                FinanceTestFixture.seedRoot(connection, other, FinancialGroupState.OPEN, 2);
                seedActors(connection, group, MembershipState.ACTIVE, A);
                seedActors(connection, other, MembershipState.ACTIVE, A, B);
                FinanceTestFixture.seedExpense(connection, version(group, ownKey, 1, A, "Own", SplitStrategy.EQUAL,
                        List.of(share(A, 10))), ChangeKind.CREATE);
                FinanceTestFixture.seedExpense(connection, version(other, foreignKey, 1, B, "Foreign",
                        SplitStrategy.EQUAL, List.of(share(B, 10))), ChangeKind.CREATE);
                // The same key in both groups is two unrelated expenses.
                FinanceTestFixture.seedExpense(connection, version(other, ownKey, 2, B, "Same key",
                        SplitStrategy.EQUAL, List.of(share(B, 10))), ChangeKind.CREATE);
            });
            inSegment(scope, () -> {
                ExpenseList list = reads.expenses(group, RevisionBound.current(), B).resolved().orElseThrow()
                        .projection();
                assertEquals(List.of(ownKey), list.items().stream().map(ExpenseSummary::key).toList());
                assertEquals(List.of(active(A)), list.actors());
                assertEquals(Optional.empty(), reads.expense(group, foreignKey, RevisionBound.current(), B)
                        .resolved().orElseThrow().projection());
                assertEquals("Own", reads.expense(group, ownKey, RevisionBound.current(), B).resolved().orElseThrow()
                        .projection().orElseThrow().expense().name());
            });
        });
    }

    @Test
    void missingProvisioningAndExceededReadsHaveNoResolution() {
        UUID provisioning = UUID.randomUUID();
        UUID ready = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, provisioning, FinancialGroupState.PROVISIONING, 0);
                FinanceTestFixture.seedRoot(connection, ready, FinancialGroupState.OPEN, 0);
            });
            inSegment(scope, () -> {
                UUID missing = UUID.randomUUID();
                assertEquals(Optional.empty(), reads.expenses(missing, RevisionBound.current(), A).root().group());
                assertEquals(Optional.empty(), reads.expense(missing, A, RevisionBound.current(), A).root().group());
                for (SnapshotRead<?> read : List.of(
                        reads.expenses(provisioning, RevisionBound.current(), A),
                        reads.expense(provisioning, A, RevisionBound.current(), A),
                        reads.expenses(ready, at(1), A),
                        reads.expense(ready, A, at(1), A))) {
                    assertTrue(read.root().group().isPresent());
                    assertEquals(Optional.empty(), read.resolved());
                }
                assertEquals(Optional.of(new FinancialGroup(ready, FinancialGroupState.OPEN, new FinancialRevision(0))),
                        reads.expenses(ready, at(Long.MAX_VALUE), A).root().group());
            });
        });
    }

    @Test
    void aVersionWithoutItsJournalEntryFailsTheRead() {
        UUID group = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 1);
                seedActors(connection, group, MembershipState.ACTIVE, A);
                DSLContext db = DSL.using(connection, SQLDialect.POSTGRES);
                db.insertInto(EXPENSES).set(EXPENSES.GROUP_ID, group).set(EXPENSES.KEY, key)
                        .set(EXPENSES.REVISION, 1L).set(EXPENSES.PAYER_ID, A).set(EXPENSES.NAME, "Unrecorded")
                        .set(EXPENSES.TOTAL_AMOUNT_MINOR, 10L)
                        .set(EXPENSES.SPLIT_STRATEGY,
                                de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.equal)
                        .execute();
                db.insertInto(ALLOCATIONS).set(ALLOCATIONS.GROUP_ID, group).set(ALLOCATIONS.EXPENSE_KEY, key)
                        .set(ALLOCATIONS.EXPENSE_REVISION, 1L).set(ALLOCATIONS.PARTICIPANT_ID, A)
                        .set(ALLOCATIONS.AMOUNT_MINOR, 10L).execute();
            });
            inSegment(scope, () -> {
                assertDataContractFailure(() -> reads.expenses(group, RevisionBound.current(), A));
                assertDataContractFailure(() -> reads.expense(group, key, RevisionBound.current(), A));
            });
        });
    }

    @Test
    void everyExpenseReadIsOneStatementWithoutALock() {
        History history = new History();
        UUID provisioning = UUID.randomUUID();
        runIntegrationTest(scope -> {
            scope.seed(connection -> {
                history.seed(connection);
                FinanceTestFixture.seedRoot(connection, provisioning, FinancialGroupState.PROVISIONING, 0);
            });
            JooqStatementCapture capture = new JooqStatementCapture();
            FinancialReadStore reads = capturedBy(capture, scope);
            inSegment(scope, () -> {
                Captured<SnapshotRead<ExpenseList>> current = capture.run(() ->
                        reads.expenses(history.group, RevisionBound.current(), A));
                assertEquals(2, current.value().resolved().orElseThrow().projection().items().size());
                List<Captured<? extends SnapshotRead<?>>> captured = List.of(current,
                        capture.run(() -> reads.expense(history.group, history.key, at(3), A)),
                        capture.run(() -> reads.expense(history.group, history.key, RevisionBound.current(), A)),
                        capture.run(() -> reads.expenses(history.group, at(6), A)),
                        capture.run(() -> reads.expense(history.group, history.key, at(6), A)),
                        capture.run(() -> reads.expenses(provisioning, RevisionBound.current(), A)),
                        capture.run(() -> reads.expense(UUID.randomUUID(), history.key, RevisionBound.current(), A)));
                for (Captured<? extends SnapshotRead<?>> read : captured) {
                    assertEquals(1, read.sql().size(), () -> read.sql().size() + " statements: " + read.sql());
                    assertTrue(read.sql().getFirst().startsWith("select"), read.sql().getFirst());
                    assertFalse(read.sql().getFirst().contains("for update"), "A read takes no lock");
                }
            });
        });
    }

    /**
     * One key created at 1, corrected at 3 by another author with changed name, description, total
     * and shares, and removed at 5, with unrelated expenses at 2 and 4. Every journal entry has its own
     * time with microsecond precision and a non-UTC offset.
     */
    private static final class History {

        final UUID group = UUID.randomUUID();
        final UUID key = UUID.randomUUID();
        final ExpenseVersion v1 = version(group, key, 1, PAYER, "First", SplitStrategy.EQUAL,
                List.of(share(A, 60), share(B, 40)));
        final ExpenseVersion unrelatedOne = version(group, UUID.randomUUID(), 2, PAYER, "Unrelated one",
                SplitStrategy.FIXED, List.of(share(A, 10)));
        final ExpenseVersion v3 = new ExpenseVersion(group, key, new FinancialRevision(3), PAYER, "Second",
                "Corrected", new ExpenseAmount(300), SplitStrategy.FIXED, false, List.of(share(A, 300)));
        final ExpenseVersion unrelatedTwo = version(group, UUID.randomUUID(), 4, B, "Unrelated two",
                SplitStrategy.EQUAL, List.of(share(B, 20)));
        final ExpenseVersion removal = v3.tombstoneAt(new FinancialRevision(5));

        void seed(Connection connection) {
            FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 5);
            seedActors(connection, group, MembershipState.ACTIVE, PAYER, AUTHOR, A, B);
            seed(connection, v1, ChangeKind.CREATE);
            seed(connection, unrelatedOne, ChangeKind.CREATE);
            seed(connection, v3, ChangeKind.UPDATE);
            seed(connection, unrelatedTwo, ChangeKind.CREATE);
            seed(connection, removal, ChangeKind.DELETE);
        }

        private void seed(Connection connection, ExpenseVersion version, ChangeKind kind) {
            long revision = version.revision().value();
            FinanceTestFixture.seedExpense(connection, version, kind, author(revision), recordedAt(revision));
        }

        /** The summary with the provenance of the version's own journal entry. */
        ExpenseSummary summary(ExpenseVersion version) {
            long revision = version.revision().value();
            return new ExpenseSummary(version.key(), new ChangeMetadata(author(revision), version.revision(),
                    recordedAt(revision).toInstant()), version.payerId(), version.name(), version.description(),
                    version.total(), version.splitStrategy(), version.shares().size());
        }

        private UUID author(long revision) {
            return switch ((int) revision) {
                case 3 -> AUTHOR;
                case 4 -> B;
                default -> PAYER;
            };
        }

        private static OffsetDateTime recordedAt(long revision) {
            return OffsetDateTime.of(2026, 3, 4, 5, 6, (int) revision, 123_456_000 + (int) revision * 1_000,
                    ZoneOffset.ofHours(2));
        }
    }

    /** A violated data contract reaches the caller translated, with the adapter's diagnostic as its cause. */
    private static void assertDataContractFailure(Supplier<?> read) {
        InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class, read::get);
        assertTrue(failure.getCause() instanceof IllegalStateException cause
                && cause.getMessage().contains("no journal entry"), () -> String.valueOf(failure.getCause()));
    }

    private static void inSegment(IntegrationTestScope scope, Runnable work) {
        scope.resolve(Transactions.class).execute(() -> {
            work.run();
            return TransactionOutcome.abstain(null);
        });
    }

    /** The production adapter on the segment's own connection, additionally observed by the capture. */
    private static FinancialReadStore capturedBy(JooqStatementCapture capture, IntegrationTestScope scope) {
        JooqAccess access = scope.resolve(JooqAccess.class);
        return new JooqFinancialReadStore(() -> access.dsl().configuration()
                .deriveAppending(new DefaultExecuteListenerProvider(capture)).dsl());
    }

    private static void seedActors(Connection connection, UUID group, MembershipState state, UUID... users) {
        for (UUID user : users) {
            FinanceTestFixture.seedActor(connection, new FinancialActor(group, user, state, 1));
        }
    }

    private static ExpenseVersion version(UUID group, UUID key, long revision, UUID payer, String name,
            SplitStrategy strategy, List<Allocation> shares) {
        int total = 0;
        for (Allocation share : shares) {
            total += share.amount().value();
        }
        return new ExpenseVersion(group, key, new FinancialRevision(revision), payer, name, null,
                new ExpenseAmount(total), strategy, false, shares);
    }

    private static List<ActorReference> references(List<UUID> users) {
        List<ActorReference> references = new ArrayList<>(users.size());
        for (UUID user : users) {
            MembershipState state = user.equals(ActorSetGroup.PARTICIPANT) || user.equals(ActorSetGroup.INACTIVE)
                    ? MembershipState.REMOVED : MembershipState.ACTIVE;
            references.add(new ActorReference(user, state));
        }
        return references;
    }

    private static RevisionBound at(long revision) {
        return RevisionBound.at(new FinancialRevision(revision));
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    private static ActorReference active(UUID user) {
        return new ActorReference(user, MembershipState.ACTIVE);
    }

    private static ActorReference removed(UUID user) {
        return new ActorReference(user, MembershipState.REMOVED);
    }
}
