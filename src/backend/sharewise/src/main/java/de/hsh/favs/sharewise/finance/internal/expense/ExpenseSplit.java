package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitCalculator;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitConfiguration;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitIssue;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The complete division of a positive total among distinct participants; the shares sum to the total.
 */
record ExpenseSplit(SplitStrategy strategy, ExpenseAmount total, List<Allocation> shares) {

    ExpenseSplit {
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(total, "total");
        shares = List.copyOf(shares);
        if (total.value() == 0) {
            throw new IllegalArgumentException("Expense total must be positive");
        }
        Money sum = Money.ZERO;
        for (Allocation share : shares) {
            sum = sum.add(share.amount().toMoney());
        }
        if (amounts(shares).size() != shares.size() || !sum.equals(total.toMoney())) {
            throw new IllegalArgumentException("Shares must have distinct participants and sum to the total");
        }
    }

    /** Divides the total as requested; {@link SplitCalculator} alone decides validity and shares. */
    static Result<ExpenseSplit, SplitIssue> calculate(ExpenseAmount total, List<UUID> participants,
            SplitConfiguration configuration) {
        SplitStrategy strategy = switch (configuration) {
            case SplitConfiguration.Equal ignored -> SplitStrategy.EQUAL;
            case SplitConfiguration.Fixed ignored -> SplitStrategy.FIXED;
        };
        return SplitCalculator.calculateSplit(total.toMoney(), participants, configuration)
            .map(shares -> new ExpenseSplit(strategy, total, shares));
    }

    /** The split that a stored version holds. */
    static ExpenseSplit storedIn(ExpenseVersion version) {
        return new ExpenseSplit(version.splitStrategy(), version.total(), version.shares());
    }

    Set<UUID> participants() {
        return Set.copyOf(amounts(shares).keySet());
    }

    /**
     * The split a correction to this one stores. An equivalent request keeps the preceding shares
     * exactly as they were stored, so a later change of the remainder distribution cannot move money
     * in an expense whose division nobody changed.
     */
    ExpenseSplit retaining(ExpenseSplit preceding) {
        return isEquivalentTo(preceding) ? preceding : this;
    }

    /** Equal splits are determined by their participants, fixed splits by each participant's share. */
    private boolean isEquivalentTo(ExpenseSplit other) {
        if (strategy != other.strategy || !total.equals(other.total)) {
            return false;
        }
        Map<UUID, ExpenseAmount> requested = amounts(shares);
        Map<UUID, ExpenseAmount> stored = amounts(other.shares);
        return switch (strategy) {
            case EQUAL -> requested.keySet().equals(stored.keySet());
            case FIXED -> requested.equals(stored);
        };
    }

    private static Map<UUID, ExpenseAmount> amounts(List<Allocation> shares) {
        Map<UUID, ExpenseAmount> amounts = new HashMap<>();
        for (Allocation share : shares) {
            amounts.put(share.participantId(), share.amount());
        }
        return amounts;
    }
}
