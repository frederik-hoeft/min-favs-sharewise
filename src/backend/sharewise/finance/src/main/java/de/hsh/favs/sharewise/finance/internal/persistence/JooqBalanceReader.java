package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.BalancePosition;
import de.hsh.favs.sharewise.finance.internal.query.BalanceReader;
import de.hsh.favs.sharewise.finance.internal.query.Balances;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jooq.CommonTableExpression;
import org.jooq.Field;
import org.jooq.Record2;
import org.jooq.Record3;
import org.jooq.Record5;
import org.jooq.Result;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/** Exact database-side accounting over both effective monetary relations at one snapshot. */
@Repository
@Scope("operation")
class JooqBalanceReader implements BalanceReader {

    private final JooqAccess database;

    JooqBalanceReader(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public SnapshotRead<Balances> balances(UUID groupId, RevisionBound bound, UUID callerId) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(callerId, "callerId");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        Field<Result<Record3<BigDecimal, BigDecimal, Result<Record3<UUID, Boolean, BigDecimal>>>>> projection =
                projection(snapshot, callerId);
        return snapshot.fetch(database.dsl(), groupId, List.of(projection), (resolved, row) -> {
            Result<Record3<BigDecimal, BigDecimal, Result<Record3<UUID, Boolean, BigDecimal>>>> rows = row.get(projection);
            if (rows.size() != 1) {
                throw new IllegalStateException("Expected exactly one balance projection for " + resolved);
            }
            Record3<BigDecimal, BigDecimal, Result<Record3<UUID, Boolean, BigDecimal>>> balance = rows.getFirst();
            List<BalancePosition> items = balance.value3().map(item -> new BalancePosition(
                    new ActorReference(item.value1(), PersistedStates.membershipState(item.value2())),
                    PersistedMoney.fromNumeric(item.value3())));
            return new Balances(PersistedMoney.fromNumeric(balance.value1()),
                    PersistedMoney.fromNumeric(balance.value2()), items);
        });
    }

    /**
     * A single correlated projection row, with a nested actor-position relation. The CTEs keep
     * effective selection and net aggregation shared by their consumers within the statement;
     * PostgreSQL chooses the materialization strategy. Nothing is fetched until SnapshotQuery.
     */
    private static Field<Result<Record3<BigDecimal, BigDecimal, Result<Record3<UUID, Boolean, BigDecimal>>>>> projection(
            SnapshotQuery snapshot, UUID callerId) {
        Expenses expense = EXPENSES.as("balance_expense");
        Settlements settlement = SETTLEMENTS.as("balance_settlement");
        CommonTableExpression<Record5<UUID, UUID, Long, UUID, BigDecimal>> expenses =
                DSL.name("effective_expenses").fields("group_id", "key", "revision", "payer_id", "amount")
                .as(DSL.select(expense.GROUP_ID, expense.KEY, expense.REVISION, expense.PAYER_ID,
                        expense.TOTAL_AMOUNT_MINOR.cast(SQLDataType.NUMERIC))
                    .from(expense).where(EffectiveVersions.expenses(expense, snapshot).and(snapshot.readable())));
        CommonTableExpression<Record3<UUID, UUID, BigDecimal>> settlements =
                DSL.name("effective_settlements").fields("sender_id", "recipient_id", "amount")
                .as(DSL.select(settlement.SENDER_ID, settlement.RECIPIENT_ID, settlement.AMOUNT_MINOR.cast(SQLDataType.NUMERIC))
                    .from(settlement).where(EffectiveVersions.settlements(settlement, snapshot).and(snapshot.readable())));

        Field<BigDecimal> expenseAmount = expenses.field("amount", BigDecimal.class);
        Field<BigDecimal> settlementAmount = settlements.field("amount", BigDecimal.class);
        CommonTableExpression<Record2<UUID, BigDecimal>> contributions =
                DSL.name("contributions").fields("actor_id", "amount").as(
                    DSL.select(expenses.field("payer_id", UUID.class), expenseAmount).from(expenses)
                    .unionAll(DSL.select(ALLOCATIONS.PARTICIPANT_ID, ALLOCATIONS.AMOUNT_MINOR.cast(SQLDataType.NUMERIC).neg())
                        .from(expenses).join(ALLOCATIONS).on(ALLOCATIONS.GROUP_ID.eq(expenses.field("group_id", UUID.class))
                            .and(ALLOCATIONS.EXPENSE_KEY.eq(expenses.field("key", UUID.class)))
                            .and(ALLOCATIONS.EXPENSE_REVISION.eq(expenses.field("revision", Long.class)))))
                    .unionAll(DSL.select(settlements.field("sender_id", UUID.class), settlementAmount).from(settlements))
                    .unionAll(DSL.select(settlements.field("recipient_id", UUID.class), settlementAmount.neg()).from(settlements)));

        Field<UUID> contributor = contributions.field("actor_id", UUID.class);
        CommonTableExpression<Record2<UUID, BigDecimal>> positions = DSL.name("positions").fields("actor_id", "balance")
                .as(DSL.select(contributor, DSL.sum(contributions.field("amount", BigDecimal.class)))
                    .from(contributions).groupBy(contributor));
        Field<UUID> actor = positions.field("actor_id", UUID.class);
        Field<BigDecimal> balance = positions.field("balance", BigDecimal.class);
        Field<BigDecimal> totalExpenses = DSL.field(DSL.select(DSL.coalesce(DSL.sum(expenseAmount), BigDecimal.ZERO))
                .from(expenses));
        Field<BigDecimal> remaining = DSL.field(DSL.select(DSL.coalesce(
                DSL.sum(balance).filterWhere(balance.gt(BigDecimal.ZERO)), BigDecimal.ZERO)).from(positions));
        // Presence of a grouped contribution, rather than a nonzero sum, retains former actors.
        Field<Result<Record3<UUID, Boolean, BigDecimal>>> items = DSL.multiset(
                DSL.select(ACTORS.USER_ID, ACTORS.DELETED, DSL.coalesce(balance, BigDecimal.ZERO))
                    .from(ACTORS).leftJoin(positions).on(ACTORS.USER_ID.eq(actor))
                    .where(ACTORS.GROUP_ID.eq(GROUPS.ID).and(snapshot.readable())
                        .and(ACTORS.DELETED.isFalse().or(actor.isNotNull()).or(ACTORS.USER_ID.eq(callerId)))));
        return DSL.multiset(DSL.with(expenses, settlements, contributions, positions)
                .select(totalExpenses, remaining, items).where(snapshot.readable()));
    }
}
