package de.hsh.favs.sharewise.finance.internal.accounting;

import static org.junit.jupiter.api.Assertions.*;

import de.hsh.favs.sharewise.shared.result.Result;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class MoneyTests {
    @Test
    void exactSignedArithmeticBeyondPrimitiveBounds() {
        Money a = Money.ofMinor(new BigInteger("9223372036854775807"));
        Money b = Money.ofMinor(1);
        Money sum = a.add(b);
        assertEquals(new BigInteger("9223372036854775808"), sum.value());
        assertEquals(a, sum.subtract(b));
        assertEquals(Money.ZERO, sum.add(sum.negate()));
        assertEquals(new BigInteger("-9223372036854775808"), sum.negate().value());
        assertTrue(sum.compareTo(a) > 0);
        assertEquals(Currency.EUR, sum.currency());
        assertEquals(2, sum.currency().minorDigits());
        assertEquals(new BigInteger("9223372036854775807"), a.value());
        assertEquals(Money.ofMinor(-1), Money.ZERO.subtract(b));
        assertThrows(NullPointerException.class, () -> new Money(null, Currency.EUR));
        assertThrows(NullPointerException.class, () -> new Money(BigInteger.ZERO, null));
    }

    @Test
    void checkedWideningAndNarrowing() {
        for (int value : new int[]{0, 1, Integer.MAX_VALUE}) {
            ExpenseAmount expense = new ExpenseAmount(value);
            assertEquals(Money.ofMinor(value), expense.toMoney());
            assertEquals(Result.ok(expense), ExpenseAmount.tryFromMoney(expense.toMoney()));
            assertEquals(expense, ExpenseAmount.fromStored(value));
        }
        for (BigInteger invalid : new BigInteger[]{BigInteger.valueOf(-1), new BigInteger("2147483648"),
                new BigInteger("18446744073709551614"), new BigInteger("-18446744073709551614")}) {
            assertEquals(Result.err(ExpenseAmount.Issue.OUT_OF_RANGE), ExpenseAmount.tryFromMoney(Money.ofMinor(invalid)));
        }
        assertThrows(ArithmeticException.class, () -> ExpenseAmount.fromStored(2147483648L));
        assertThrows(IllegalArgumentException.class, () -> ExpenseAmount.fromStored(-1));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseAmount(-1));
        assertEquals(Money.ofMinor(4294967294L), new ExpenseAmount(Integer.MAX_VALUE).toMoney()
                .add(new ExpenseAmount(Integer.MAX_VALUE).toMoney()));
    }
}
