package de.hsh.favs.sharewise.finance.internal.persistence;

import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import java.math.BigDecimal;

/** Lossless mapping of a non-null SQL numeric aggregate, in integer minor units. */
final class PersistedMoney {

    private PersistedMoney() {}

    static Money fromNumeric(BigDecimal amount) {
        if (amount == null) {
            throw new IllegalStateException("Missing monetary aggregate");
        }
        try {
            return Money.ofMinor(amount.toBigIntegerExact());
        } catch (ArithmeticException failure) {
            throw new IllegalStateException("Monetary aggregate is not an integer minor amount", failure);
        }
    }
}
