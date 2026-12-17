package de.hsh.favs.sharewise.finance.internal.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class FinancialRevisionTests {
    @Test
    void nextIsExactAndDoesNotMutateThePreviousCoordinate() {
        for (long value : new long[]{0, 42, Long.MAX_VALUE - 1}) {
            FinancialRevision revision = new FinancialRevision(value);
            assertEquals(new FinancialRevision(value + 1), revision.next());
            assertEquals(value, revision.value());
        }
    }

    @Test
    void maximumHasNoSuccessor() {
        FinancialRevision maximum = new FinancialRevision(Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, maximum::next);
        assertEquals(Long.MAX_VALUE, maximum.value());
    }
}
