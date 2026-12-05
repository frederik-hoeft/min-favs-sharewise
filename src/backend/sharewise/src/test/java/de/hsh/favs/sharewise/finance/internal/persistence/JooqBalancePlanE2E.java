package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.SEEDED_AT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.shared.infra.di.ServiceScopeFactory;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestHarness;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.Record;
import org.jooq.Result;
import org.jooq.conf.ParamType;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** BAL-T10/D5: runnable representative execution-plan evidence, without brittle timing thresholds. */
@Tag("e2e")
class JooqBalancePlanE2E extends E2ETestBase {

    private static final UUID A = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    private static final UUID B = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be402");
    private static final UUID C = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be403");
    private static final UUID D = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be404");
    private static final int EXPENSES = 120;
    private static final int SETTLEMENTS = 60;
    private static final long EARLIER = EXPENSES + SETTLEMENTS;
    private static final long HEAD = 2 * EARLIER + EXPENSES / 4 + SETTLEMENTS / 4;

    @Test
    void capturesCurrentAndHistoricalPlansWithVersionsAllocationsAndTombstones() {
        UUID group = UUID.randomUUID();
        runTest(fixture -> {
            IntegrationTestContext.seedCommitted(fixture.database(), connection -> seedHistory(connection, group));
            // Refresh statistics only after the seed commits, in this exclusively owned database.
            // The runtime role does not need maintenance privileges.
            try (Connection admin = fixture.database().connectAsAdmin(); Statement analyze = admin.createStatement()) {
                analyze.execute("ANALYZE finance.groups, finance.actors, finance.expenses, finance.allocations, "
                    + "finance.settlements, finance.change_records");
            }
            new OperationTestHarness(fixture.context().getBean(ServiceScopeFactory.class)).inOperationScope(scope -> {
                JooqAccess access = scope.resolve(JooqAccess.class);
                List<String> sql = new ArrayList<>();
                ExecuteListener capture = new ExecuteListener() {
                    @Override public void executeStart(ExecuteContext context) {
                        sql.add(context.query().getSQL(ParamType.INLINED));
                    }
                };
                BalanceReader reads = new JooqBalanceReader(() -> access.dsl().configuration()
                    .deriveAppending(new DefaultExecuteListenerProvider(capture)).dsl());
                return scope.resolve(Transactions.class).execute(() -> {
                    for (RevisionBound bound : List.of(RevisionBound.current(), RevisionBound.at(new FinancialRevision(EARLIER)))) {
                        sql.clear();
                        FinancialView<Balances> view = reads.balances(group, bound, A).resolved().orElseThrow();
                        boolean historical = bound.maximum().isPresent();
                        assertEquals(new FinancialRevision(historical ? EARLIER : HEAD), view.snapshot().revision());
                        assertEquals(historical ? expected(120, 60, 1000, 100) : expected(90, 45, 1200, 200),
                            view.projection());
                        assertEquals(1, sql.size(), sql::toString);
                        String statement = sql.getFirst();
                        assertFalse(statement.toLowerCase(java.util.Locale.ROOT).contains("for update"), statement);
                        // The statement is the adapter's own rendered SELECT with fixture values inlined,
                        // not user-provided SQL. EXPLAIN executes it separately for diagnostic evidence.
                        Result<Record> plan = access.dsl().fetch("EXPLAIN (ANALYZE, BUFFERS) " + statement);
                        String report = String.join("\n", plan.getValues(0, String.class));
                        assertTrue(report.contains("Execution Time"), report);
                        System.out.println("Balance plan: " + (historical ? "historical" : "head") + ", revision "
                            + view.snapshot().revision().value() + ", " + HEAD + " journal rows, "
                            + (historical ? 120 : 90) + " effective expenses, " + (historical ? 60 : 45)
                            + " effective settlements (committed, analyzed)\n" + report);
                    }
                    return TransactionOutcome.abstain(null);
                });
            });
        }, ProductionEntityScanConfiguration.class);
    }

    private static void seedHistory(Connection connection, UUID group) {
        FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, HEAD);
        for (UUID actor : List.of(A, B, C, D)) {
            FinanceTestFixture.seedActor(connection, new FinancialActor(group, actor,
                actor.equals(B) ? MembershipState.REMOVED : MembershipState.ACTIVE, 2));
        }
        List<UUID> expenses = new ArrayList<>();
        List<UUID> settlements = new ArrayList<>();
        long revision = 0;
        for (int index = 0; index < EXPENSES; index++) {
            UUID key = UUID.randomUUID();
            expenses.add(key);
            FinanceTestFixture.seedExpense(connection, expense(group, key, ++revision, 1000, false), ChangeKind.CREATE);
        }
        for (int index = 0; index < SETTLEMENTS; index++) {
            UUID key = UUID.randomUUID();
            settlements.add(key);
            FinanceTestFixture.seedSettlement(connection, settlement(group, key, ++revision, 100, false), ChangeKind.CREATE, A, SEEDED_AT);
        }
        for (UUID key : expenses) {
            FinanceTestFixture.seedExpense(connection, expense(group, key, ++revision, 1200, false), ChangeKind.UPDATE);
        }
        for (UUID key : settlements) {
            FinanceTestFixture.seedSettlement(connection, settlement(group, key, ++revision, 200, false), ChangeKind.UPDATE, A, SEEDED_AT);
        }
        for (UUID key : expenses.subList(0, EXPENSES / 4)) {
            FinanceTestFixture.seedExpense(connection, expense(group, key, ++revision, 1200, true), ChangeKind.DELETE);
        }
        for (UUID key : settlements.subList(0, SETTLEMENTS / 4)) {
            FinanceTestFixture.seedSettlement(connection, settlement(group, key, ++revision, 200, true), ChangeKind.DELETE, A, SEEDED_AT);
        }
        assertEquals(HEAD, revision);
    }

    private static ExpenseVersion expense(UUID group, UUID key, long revision, int amount, boolean deleted) {
        return new ExpenseVersion(group, key, new FinancialRevision(revision), A, "Dinner", null,
            new ExpenseAmount(amount), SplitStrategy.FIXED, deleted, List.of(
                new Allocation(A, new ExpenseAmount(amount / 4)), new Allocation(B, new ExpenseAmount(amount / 4)),
                new Allocation(C, new ExpenseAmount(amount / 4)), new Allocation(D, new ExpenseAmount(amount / 4))));
    }

    private static SettlementVersion settlement(UUID group, UUID key, long revision, int amount, boolean deleted) {
        return new SettlementVersion(group, key, new FinancialRevision(revision), B, A, new ExpenseAmount(amount), deleted);
    }

    private static Balances expected(int expenses, int settlements, int total, int payment) {
        // Fixture has equal quarter shares and every repayment is B -> A. All positions are known
        // without using the provider's effective selection or aggregate implementation.
        long quarter = (long) expenses * total / 4;
        long repaid = (long) settlements * payment;
        long credit = 3 * quarter - repaid;
        return new Balances(Money.ofMinor((long) expenses * total), Money.ofMinor(credit), List.of(
            position(A, MembershipState.ACTIVE, credit), position(B, MembershipState.REMOVED, repaid - quarter),
            position(C, MembershipState.ACTIVE, -quarter), position(D, MembershipState.ACTIVE, -quarter)));
    }

    private static BalancePosition position(UUID actor, MembershipState state, long amount) {
        return new BalancePosition(new ActorReference(actor, state), Money.ofMinor(amount));
    }
}
