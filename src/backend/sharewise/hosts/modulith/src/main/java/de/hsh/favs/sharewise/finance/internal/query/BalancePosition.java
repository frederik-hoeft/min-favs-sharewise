package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import java.util.Objects;

/** A retained actor's exact signed net position and current membership status. */
public record BalancePosition(ActorReference actor, Money balance) {

    public BalancePosition {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(balance, "balance");
    }
}
