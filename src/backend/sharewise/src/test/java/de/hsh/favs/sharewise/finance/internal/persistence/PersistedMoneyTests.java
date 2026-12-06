package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class PersistedMoneyTests {

    @Test
    void mapsNumericWithoutFixedWidthLimitOrRounding() {
        for (String value : new String[]{"0", "9223372036854775808", "-9223372036854775809"}) {
            assertEquals(Money.ofMinor(new BigInteger(value)), PersistedMoney.fromNumeric(new BigDecimal(value)));
        }
        assertEquals(Money.ofMinor(42), PersistedMoney.fromNumeric(new BigDecimal("42.000")));
    }

    @Test
    void rejectsNullAndFractionalResults() {
        assertThrows(IllegalStateException.class, () -> PersistedMoney.fromNumeric(null));
        assertThrows(IllegalStateException.class, () -> PersistedMoney.fromNumeric(new BigDecimal("0.01")));
    }
}
