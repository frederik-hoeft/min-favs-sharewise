package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitBlockedBy;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.backendPid;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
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
import de.hsh.favs.sharewise.shared.infra.di.ServiceScopeFactory;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestHarness;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestScope;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** BAL-T09: the balance capability composes with the real locked write segment, not a new transaction. */
@Tag("e2e")
class BalanceArchivalHandoffE2E extends E2ETestBase {

    private static final UUID A = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    private static final UUID B = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be402");

    @Test
    void lockedReaderSeesOwnWritesAndRollbackBeforeCompetingWriterContinues() {
        runTest(fixture -> {
            UUID group = UUID.randomUUID();
            IntegrationTestContext.seedCommitted(fixture.database(), connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 1);
                FinanceTestFixture.seedActor(connection, new FinancialActor(group, A, MembershipState.ACTIVE, 1));
                FinanceTestFixture.seedActor(connection, new FinancialActor(group, B, MembershipState.REMOVED, 2));
                FinanceTestFixture.seedExpense(connection, new ExpenseVersion(group, UUID.randomUUID(),
                    new FinancialRevision(1), A, "Dinner", null, new ExpenseAmount(100), SplitStrategy.FIXED, false,
                    List.of(new Allocation(B, new ExpenseAmount(100)))), ChangeKind.CREATE);
            });
            Balances outstanding = positions(100);
            Balances settled = positions(0);
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                CompletableFuture<Integer> contenderPid = new CompletableFuture<>();
                Future<Balances> contender = inSegment(fixture, scope -> {
                    FinancialGroupStore roots = scope.resolve(FinancialGroupStore.class);
                    BalanceReader reads = scope.resolve(BalanceReader.class);
                    DSLContext db = scope.resolve(JooqAccess.class).dsl();
                    FinancialGroup locked = roots.lockExisting(group).group().orElseThrow();
                    assertEquals(outstanding, atLockedHead(reads, locked));
                    assertFalse(outstanding.isSettled());
                    assertTrue(reads.balances(group, RevisionBound.at(new FinancialRevision(2)), A).resolved().isEmpty());

                    Future<Balances> pending = workers.submit(() -> inSegment(fixture, other -> {
                        contenderPid.complete(backendPid(other.resolve(JooqAccess.class).dsl()));
                        FinancialGroupStore otherRoots = other.resolve(FinancialGroupStore.class);
                        FinancialGroup observed = otherRoots.lockExisting(group).group().orElseThrow();
                        assertEquals(locked, observed, "the aborted repayment must not advance the head");
                        BalanceReader otherReads = other.resolve(BalanceReader.class);
                        assertEquals(outstanding, atLockedHead(otherReads, observed));
                        FinancialGroup advanced = repay(other, observed);
                        return TransactionOutcome.commit(atLockedHead(otherReads, advanced));
                    }));
                    awaitBlockedBy(db, contenderPid, pending);
                    FinancialGroup advanced = repay(scope, locked);
                    Balances own = atLockedHead(reads, advanced);
                    assertEquals(settled, own);
                    assertTrue(own.isSettled());
                    assertEquals(outstanding, reads.balances(group, RevisionBound.at(locked.currentRevision()), A)
                        .resolved().orElseThrow().projection());
                    assertFalse(pending.isDone(), "the read must not release the caller's root lock");
                    return TransactionOutcome.rollback(pending);
                });
                assertEquals(settled, await(contender));
            }
            // Exactly the competing repayment committed, after seeing the original outstanding balance.
            inSegment(fixture, scope -> {
                FinancialGroup locked = scope.resolve(FinancialGroupStore.class).lockExisting(group).group().orElseThrow();
                assertEquals(new FinancialRevision(2), locked.currentRevision());
                assertEquals(settled, atLockedHead(scope.resolve(BalanceReader.class), locked));
                return TransactionOutcome.abstain(null);
            });
        }, ProductionEntityScanConfiguration.class);
    }

    private static FinancialGroup repay(OperationTestScope scope, FinancialGroup locked) {
        FinancialGroup advanced = scope.resolve(FinancialGroupStore.class).advanceRevision(locked);
        SettlementVersion payment = new SettlementVersion(locked.id(), UUID.randomUUID(), advanced.currentRevision(),
            B, A, new ExpenseAmount(100), false);
        scope.resolve(FinancialLedgerStore.class).append(advanced, A, new SettlementChange(payment, ChangeKind.CREATE));
        return advanced;
    }

    /** Test the promised coordinate and root facts, without implementing the future archival operation. */
    private static Balances atLockedHead(BalanceReader reads, FinancialGroup locked) {
        SnapshotRead<Balances> observed = reads.balances(locked.id(), RevisionBound.at(locked.currentRevision()), A);
        assertEquals(locked, observed.root().group().orElseThrow());
        FinancialView<Balances> view = observed.resolved().orElseThrow();
        assertEquals(new FinancialSnapshot(locked.id(), locked.currentRevision(), locked.state()), view.snapshot());
        return view.projection();
    }

    private static Balances positions(long amount) {
        return new Balances(Money.ofMinor(100), Money.ofMinor(amount), List.of(
            new BalancePosition(new ActorReference(A, MembershipState.ACTIVE), Money.ofMinor(amount)),
            new BalancePosition(new ActorReference(B, MembershipState.REMOVED), Money.ofMinor(-amount))));
    }

    private static <T> T inSegment(IntegrationTestContext fixture, Function<OperationTestScope, TransactionOutcome<T>> work) {
        return new OperationTestHarness(fixture.context().getBean(ServiceScopeFactory.class)).inOperationScope(scope ->
            scope.resolve(Transactions.class).execute(() -> {
                scope.resolve(JooqAccess.class).dsl().execute("set local statement_timeout = '15s'");
                return work.apply(scope);
            }));
    }
}
