package de.hsh.favs.sharewise.finance.internal.accounting;

import java.math.BigInteger;
import java.util.Objects;

/** Exact signed minor units, without a fixed-width aggregate limit. */
public record Money(BigInteger value, Currency currency) implements Comparable<Money> {

    public static final Money ZERO = ofMinor(0);

    public Money {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money ofMinor(long value) {
        return ofMinor(BigInteger.valueOf(value));
    }

    public static Money ofMinor(BigInteger value) {
        return new Money(value, Currency.EUR);
    }

    public Money add(Money other) {
        requireSameCurrency(other);
        return new Money(value.add(other.value), currency);
    }

    public Money subtract(Money other) {
        requireSameCurrency(other);
        return new Money(value.subtract(other.value), currency);
    }

    public Money negate() {
        return new Money(value.negate(), currency);
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return value.compareTo(other.value);
    }

    private void requireSameCurrency(Money other) {
        if (currency != other.currency) {
            throw new IllegalArgumentException("Currency mismatch");
        }
    }
}
