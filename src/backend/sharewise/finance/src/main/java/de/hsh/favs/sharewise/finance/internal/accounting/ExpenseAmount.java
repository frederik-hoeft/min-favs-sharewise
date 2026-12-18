package de.hsh.favs.sharewise.finance.internal.accounting;

import de.hsh.favs.sharewise.shared.result.Result;
import java.math.BigInteger;

/** Bounded nonnegative EUR minor units. A total separately requires positivity. */
public record ExpenseAmount(int value) {

    public static final int MAX_VALUE = Integer.MAX_VALUE;
    private static final BigInteger MAX_MINOR = BigInteger.valueOf(MAX_VALUE);

    public ExpenseAmount {
        if (value < 0) {
            throw new IllegalArgumentException("Expense amount must be nonnegative");
        }
    }

    /** Exact trusted persistence conversion; invalid stored values indicate a contract violation. */
    public static ExpenseAmount fromStored(long value) {
        return new ExpenseAmount(Math.toIntExact(value));
    }

    /** Expected input narrowing: do not throw for a candidate outside the constituent range. */
    public static Result<ExpenseAmount, Issue> tryFromMoney(Money money) {
        BigInteger minor = money.value();
        if (money.currency() != Currency.EUR) {
            throw new IllegalArgumentException("Expected EUR");
        }
        if (minor.signum() < 0 || minor.compareTo(MAX_MINOR) > 0) {
            return Result.err(Issue.OUT_OF_RANGE);
        }
        return Result.ok(new ExpenseAmount(minor.intValueExact()));
    }

    public Money toMoney() {
        return Money.ofMinor(value);
    }

    public enum Issue { OUT_OF_RANGE }
}
