package de.hsh.favs.sharewise.finance.internal.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BalancesTests {

    private static final UUID FIRST = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("80000000-0000-4000-8000-000000000001");

    @Test
    void emptyAndZeroPositionsAreSettled() {
        assertTrue(new Balances(Money.ZERO, Money.ZERO, List.of()).isSettled());
        assertTrue(new Balances(Money.ofMinor(100), Money.ZERO,
                List.of(position(FIRST, Money.ZERO), position(SECOND, Money.ZERO))).isSettled());
    }

    @Test
    void preservesExactPositionsAndCanonicalImmutableOrdering() {
        Money huge = Money.ofMinor(new BigInteger("18446744073709551614"));
        BalancePosition first = position(FIRST, huge);
        BalancePosition second = position(SECOND, huge.negate());
        List<BalancePosition> source = new ArrayList<>(List.of(second, first));
        Balances balances = new Balances(huge, huge, source);
        source.clear();
        assertEquals(List.of(first, second), balances.items());
        assertThrows(UnsupportedOperationException.class, () -> balances.items().clear());
        assertFalse(balances.isSettled());
    }

    @Test
    void rejectsNegativeTotalsDuplicateActorsAndInconsistentPositions() {
        Money one = Money.ofMinor(1);
        assertThrows(IllegalStateException.class, () -> new Balances(one.negate(), Money.ZERO, List.of()));
        assertThrows(IllegalStateException.class, () -> new Balances(Money.ZERO, one.negate(), List.of()));
        assertThrows(IllegalStateException.class, () -> new Balances(Money.ZERO, one,
                List.of(position(FIRST, one), position(FIRST, one.negate()))));
        assertThrows(IllegalStateException.class, () -> new Balances(Money.ZERO, Money.ZERO,
                List.of(position(FIRST, one.negate()))));
        assertThrows(IllegalStateException.class, () -> new Balances(Money.ZERO, Money.ZERO,
                List.of(position(FIRST, one), position(SECOND, one.negate()))));
    }

    private static BalancePosition position(UUID id, Money amount) {
        return new BalancePosition(new ActorReference(id, MembershipState.REMOVED), amount);
    }
}
