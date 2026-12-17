package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * The exact group balance projection. Amounts are calculated by the reader; this value verifies
 * the final projection's invariants so an inconsistent result cannot establish archival eligibility.
 */
public record Balances(Money totalExpenses, Money remaining, List<BalancePosition> items) {

    public Balances {
        Objects.requireNonNull(totalExpenses, "totalExpenses");
        Objects.requireNonNull(remaining, "remaining");
        items = Objects.requireNonNull(items, "items").stream()
                .sorted(Comparator.comparing(position -> position.actor().userId(), UuidComparators.CANONICAL))
                .toList();
        if (totalExpenses.compareTo(Money.ZERO) < 0 || remaining.compareTo(Money.ZERO) < 0) {
            throw new IllegalStateException("Negative financial aggregate");
        }
        Money sum = Money.ZERO;
        Money positive = Money.ZERO;
        BalancePosition previous = null;
        for (BalancePosition item : items) {
            if (previous != null && previous.actor().userId().equals(item.actor().userId())) {
                throw new IllegalStateException("Duplicate balance actor: " + item.actor().userId());
            }
            sum = sum.add(item.balance());
            if (item.balance().compareTo(Money.ZERO) > 0) {
                positive = positive.add(item.balance());
            }
            previous = item;
        }
        if (!sum.equals(Money.ZERO) || !positive.equals(remaining)) {
            throw new IllegalStateException("Balance projection violates conservation or remaining amount");
        }
    }

    /** The financial predicate required by archival; lifecycle and authority remain separate. */
    public boolean isSettled() {
        return items.stream().allMatch(item -> item.balance().equals(Money.ZERO));
    }
}
