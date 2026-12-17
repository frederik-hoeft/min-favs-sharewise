package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.SEEDED_AT;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.BalancePosition;
import de.hsh.favs.sharewise.finance.internal.query.BalanceReader;
import de.hsh.favs.sharewise.finance.internal.query.Balances;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/** BAL-T01–T06/T10: real PostgreSQL projection, exact historical selection and current actor status. */
@Tag("integration")
class JooqBalanceReaderIT extends IntegrationTestBase {

    private static final UUID A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID C = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID D = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final UUID E = UUID.fromString("90000000-0000-4000-8000-000000000001");
    private static final UUID ABSENT = UUID.fromString("a0000000-0000-4000-8000-000000000001");

    @Test
    void projectsExactPositionsAtEveryMixedRevisionBeforeAndAfterDeletion() {
        UUID group = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        UUID key = UUID.randomUUID(); // same logical key for both subjects and both groups
        ExpenseVersion first = expense(group, key, 1, 12000, List.of(share(A, 6000), share(B, 6000), share(C, 0)));
        ExpenseVersion corrected = expense(group, key, 3, 10000, List.of(share(A, 5000), share(B, 5000)));
        SettlementVersion payment = settlement(group, key, 2, B, A, 3000);
        SettlementVersion overpaid = payment.correctedAt(new FinancialRevision(4), new ExpenseAmount(7000));
        runServiceTest(BalanceReader.class, (unused, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.ARCHIVED, 8);
                seedActors(connection, group, MembershipState.ACTIVE, A, D);
                seedActors(connection, group, MembershipState.REMOVED, B, C, E);
                FinanceTestFixture.seedExpense(connection, first, ChangeKind.CREATE);
                FinanceTestFixture.seedSettlement(connection, payment, ChangeKind.CREATE, B, SEEDED_AT);
                FinanceTestFixture.seedExpense(connection, corrected, ChangeKind.UPDATE);
                FinanceTestFixture.seedSettlement(connection, overpaid, ChangeKind.UPDATE, A, SEEDED_AT);
                FinanceTestFixture.seedSettlement(connection, overpaid.tombstoneAt(new FinancialRevision(5)),
                    ChangeKind.DELETE, A, SEEDED_AT);
                FinanceTestFixture.seedExpense(connection, corrected.tombstoneAt(new FinancialRevision(6)), ChangeKind.DELETE);
                FinanceTestFixture.seedTransition(connection, group, 7, A, FinancialGroupState.CLOSED, SEEDED_AT);
                FinanceTestFixture.seedTransition(connection, group, 8, A, FinancialGroupState.ARCHIVED, SEEDED_AT);
                FinanceTestFixture.seedRoot(connection, elsewhere, FinancialGroupState.OPEN, 2);
                seedActors(connection, elsewhere, MembershipState.ACTIVE, A, B);
                FinanceTestFixture.seedExpense(connection, expense(elsewhere, key, 1, 100, List.of(share(B, 100))), ChangeKind.CREATE);
                FinanceTestFixture.seedSettlement(connection, settlement(elsewhere, key, 2, A, B, 100),
                    ChangeKind.CREATE, A, SEEDED_AT);
            });
            JooqStatementCapture capture = new JooqStatementCapture();
            JooqAccess access = scope.resolve(JooqAccess.class);
            BalanceReader reads = new JooqBalanceReader(() -> access.dsl().configuration()
                    .deriveAppending(new DefaultExecuteListenerProvider(capture)).dsl());
            scope.resolve(Transactions.class).execute(() -> {
                long[] totals = {0, 12000, 12000, 10000, 10000, 10000, 0, 0, 0};
                long[] alice = {0, 6000, 3000, 2000, -2000, 5000, 0, 0, 0};
                for (int revision = 0; revision <= 8; revision++) {
                    int bound = revision;
                    FinancialView<Balances> view = one(capture, () -> reads.balances(group, at(bound), ABSENT))
                        .resolved().orElseThrow();
                    FinancialGroupState state = revision == 8 ? FinancialGroupState.ARCHIVED
                        : revision == 7 ? FinancialGroupState.CLOSED : FinancialGroupState.OPEN;
                    assertEquals(new FinancialSnapshot(group, new FinancialRevision(revision), state), view.snapshot());
                    List<BalancePosition> expected = switch (revision) {
                        case 1, 2 -> List.of(active(A, alice[revision]), inactive(B, -alice[revision]), inactive(C, 0), active(D, 0));
                        case 3, 4, 5 -> List.of(active(A, alice[revision]), inactive(B, -alice[revision]), active(D, 0));
                        default -> List.of(active(A, 0), active(D, 0));
                    };
                    assertEquals(new Balances(Money.ofMinor(totals[revision]), Money.ofMinor(Math.abs(alice[revision])), expected),
                        view.projection(), "bound " + revision);
                }
                assertEquals(List.of(active(A, 0), active(D, 0), inactive(E, 0)),
                    one(capture, () -> reads.balances(group, RevisionBound.current(), E)).resolved().orElseThrow().projection().items());
                assertEquals(new Balances(Money.ofMinor(100), Money.ofMinor(200), List.of(active(A, 200), active(B, -200))),
                    one(capture, () -> reads.balances(elsewhere, RevisionBound.current(), ABSENT)).resolved().orElseThrow().projection());
                assertTrue(one(capture, () -> reads.balances(group, at(9), A)).resolved().isEmpty());
                assertTrue(one(capture, () -> reads.balances(group, at(Long.MAX_VALUE), A)).resolved().isEmpty());
                // Rejoin a former actor without allocating a financial revision. Historical membership is current.
                assertEquals(1, access.dsl().update(ACTORS).set(ACTORS.DELETED, false).set(ACTORS.UPSTREAM_REVISION, 3L)
                    .where(ACTORS.GROUP_ID.eq(group).and(ACTORS.USER_ID.eq(B))).execute());
                assertEquals(List.of(active(A, 3000), active(B, -3000), inactive(C, 0), active(D, 0)),
                    one(capture, () -> reads.balances(group, at(2), ABSENT)).resolved().orElseThrow().projection().items());
                return TransactionOutcome.abstain(null);
            });
        });
    }

    @Test
    void preservesIdenticalContributionsWideAggregatesAndFormerZeroNetPositions() {
        UUID group = UUID.randomUUID();
        int max = Integer.MAX_VALUE;
        runServiceTest(BalanceReader.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 5);
                seedActors(connection, group, MembershipState.ACTIVE, A);
                seedActors(connection, group, MembershipState.REMOVED, B);
                for (int revision = 1; revision <= 2; revision++) {
                    FinanceTestFixture.seedExpense(connection, expense(group, UUID.randomUUID(), revision, max,
                        List.of(share(B, max))), ChangeKind.CREATE);
                    FinanceTestFixture.seedSettlement(connection, settlement(group, UUID.randomUUID(), revision + 2, B, A, max),
                        ChangeKind.CREATE, A, SEEDED_AT);
                }
                FinanceTestFixture.seedSettlement(connection, settlement(group, UUID.randomUUID(), 5, A, B, 1000),
                    ChangeKind.CREATE, A, SEEDED_AT);
            });
            scope.resolve(Transactions.class).execute(() -> {
                Money total = Money.ofMinor(2L * max);
                assertEquals(new Balances(total, total, List.of(active(A, 2L * max), inactive(B, -2L * max))),
                    reads.balances(group, at(2), ABSENT).resolved().orElseThrow().projection());
                assertEquals(new Balances(total, Money.ofMinor(max), List.of(active(A, max), inactive(B, -max))),
                    reads.balances(group, at(3), ABSENT).resolved().orElseThrow().projection());
                Balances settled = reads.balances(group, at(4), ABSENT).resolved().orElseThrow().projection();
                assertEquals(new Balances(total, Money.ZERO, List.of(active(A, 0), inactive(B, 0))), settled);
                assertTrue(settled.isSettled());
                assertEquals(new Balances(total, Money.ofMinor(1000), List.of(active(A, 1000), inactive(B, -1000))),
                    reads.balances(group, RevisionBound.current(), ABSENT).resolved().orElseThrow().projection());
                return TransactionOutcome.abstain(null);
            });
        });
    }

    @Test
    void requiresAnActiveSegmentAndDistinguishesEmptyReadyFromUnresolved() {
        UUID empty = UUID.randomUUID();
        UUID zero = UUID.randomUUID();
        UUID pending = UUID.randomUUID();
        runServiceTest(BalanceReader.class, (reads, scope) -> {
            assertThrows(InvalidDataAccessApiUsageException.class, () -> reads.balances(empty, at(0), A));
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, empty, FinancialGroupState.OPEN, 0);
                FinanceTestFixture.seedRoot(connection, zero, FinancialGroupState.OPEN, 0);
                FinanceTestFixture.seedRoot(connection, pending, FinancialGroupState.PROVISIONING, 0);
                seedActors(connection, zero, MembershipState.ACTIVE, A);
                seedActors(connection, zero, MembershipState.REMOVED, B, C);
                seedActors(connection, pending, MembershipState.ACTIVE, A);
            });
            scope.resolve(Transactions.class).execute(() -> {
                assertEquals(new Balances(Money.ZERO, Money.ZERO, List.of()),
                    reads.balances(empty, RevisionBound.current(), ABSENT).resolved().orElseThrow().projection());
                assertEquals(new Balances(Money.ZERO, Money.ZERO, List.of(active(A, 0), inactive(B, 0))),
                    reads.balances(zero, at(0), B).resolved().orElseThrow().projection());
                assertEquals(List.of(active(A, 0)), reads.balances(zero, RevisionBound.current(), ABSENT)
                    .resolved().orElseThrow().projection().items());
                assertTrue(reads.balances(pending, at(0), A).resolved().isEmpty());
                assertTrue(reads.balances(pending, at(1), A).resolved().isEmpty());
                assertTrue(reads.balances(UUID.randomUUID(), at(0), A).root().group().isEmpty());
                return TransactionOutcome.abstain(null);
            });
        });
    }

    private static SnapshotRead<Balances> one(JooqStatementCapture capture, java.util.function.Supplier<SnapshotRead<Balances>> operation) {
        Captured<SnapshotRead<Balances>> result = capture.run(operation);
        assertEquals(1, result.sql().size(), result.sql()::toString);
        assertFalse(result.sql().getFirst().contains("for update"), result.sql().getFirst());
        return result.value();
    }

    private static RevisionBound at(long revision) { return RevisionBound.at(new FinancialRevision(revision)); }
    private static Allocation share(UUID actor, int amount) { return new Allocation(actor, new ExpenseAmount(amount)); }
    private static BalancePosition active(UUID actor, long amount) { return position(actor, MembershipState.ACTIVE, amount); }
    private static BalancePosition inactive(UUID actor, long amount) { return position(actor, MembershipState.REMOVED, amount); }
    private static BalancePosition position(UUID actor, MembershipState state, long amount) {
        return new BalancePosition(new ActorReference(actor, state), Money.ofMinor(amount));
    }
    private static ExpenseVersion expense(UUID group, UUID key, long revision, int amount, List<Allocation> shares) {
        return new ExpenseVersion(group, key, new FinancialRevision(revision), A, "Expense", null,
                new ExpenseAmount(amount), SplitStrategy.FIXED, false, shares);
    }
    private static SettlementVersion settlement(UUID group, UUID key, long revision, UUID sender, UUID recipient, int amount) {
        return new SettlementVersion(group, key, new FinancialRevision(revision), sender, recipient, new ExpenseAmount(amount), false);
    }
    private static void seedActors(Connection connection, UUID group, MembershipState state, UUID... ids) {
        for (UUID id : ids) FinanceTestFixture.seedActor(connection, new FinancialActor(group, id, state, 2));
    }
}
