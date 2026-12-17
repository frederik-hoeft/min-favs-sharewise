package de.hsh.favs.sharewise.finance.internal.expense;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.AllocationCandidate;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitConfiguration;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitIssue;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** EXM-O06: an equivalent split keeps the stored shares; every other split is calculated. */
class ExpenseSplitTests {

    private static final UUID A = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID C = UUID.fromString("20000000-0000-4000-8000-000000000003");

    /** Conserving, but the remainder is not where today's algorithm puts it: it would give A the extra cent. */
    private static final ExpenseSplit STORED_EQUAL = split(SplitStrategy.EQUAL, 1000, share(C, 334), share(A, 333),
        share(B, 333));
    private static final ExpenseSplit STORED_FIXED = split(SplitStrategy.FIXED, 1000, share(B, 400), share(A, 600));

    @Test
    void calculationUsesTheRequestedConfiguration() {
        assertEquals(split(SplitStrategy.EQUAL, 1000, share(A, 334), share(B, 333), share(C, 333)),
            equal(1000, C, A, B));
        assertEquals(split(SplitStrategy.FIXED, 1000, share(A, 600), share(B, 400)), fixed(share(B, 400), share(A, 600)));
        assertEquals(Result.err(SplitIssue.NONCONSERVATION), ExpenseSplit.calculate(new ExpenseAmount(999), List.of(A),
            new SplitConfiguration.Fixed(List.of(candidate(share(A, 1000))))));
    }

    @Test
    void equalSplitOfTheSameParticipantsKeepsADifferentStoredRemainder() {
        assertSame(STORED_EQUAL, equal(1000, A, B, C).retaining(STORED_EQUAL));
        assertSame(STORED_EQUAL, equal(1000, C, B, A).retaining(STORED_EQUAL));
    }

    @Test
    void equalSplitIsRecalculatedWhenTotalOrParticipantsChange() {
        ExpenseSplit changedTotal = equal(1001, A, B, C);
        assertSame(changedTotal, changedTotal.retaining(STORED_EQUAL));
        ExpenseSplit fewer = equal(1000, A, B);
        assertSame(fewer, fewer.retaining(STORED_EQUAL));
        ExpenseSplit more = equal(1000, A, B, C, UUID.fromString("20000000-0000-4000-8000-000000000004"));
        assertSame(more, more.retaining(STORED_EQUAL));
        ExpenseSplit exchanged = equal(1000, A, B, UUID.fromString("20000000-0000-4000-8000-000000000004"));
        assertSame(exchanged, exchanged.retaining(STORED_EQUAL));
    }

    @Test
    void fixedSplitWithTheSameSharesKeepsTheStoredOnesInAnyOrder() {
        assertSame(STORED_FIXED, fixed(share(A, 600), share(B, 400)).retaining(STORED_FIXED));
        assertSame(STORED_FIXED, fixed(share(B, 400), share(A, 600)).retaining(STORED_FIXED));
    }

    @Test
    void fixedSplitIsReplacedWhenAShareMovesEvenIfTheTotalIsUnchanged() {
        ExpenseSplit moved = fixed(share(A, 400), share(B, 600));
        assertSame(moved, moved.retaining(STORED_FIXED));
        ExpenseSplit withZeroShare = fixed(share(A, 600), share(B, 400), share(C, 0));
        assertSame(withZeroShare, withZeroShare.retaining(STORED_FIXED));
    }

    @Test
    void aChangedStrategyIsNeverEquivalentEvenWithIdenticalShares() {
        ExpenseSplit fixed = fixed(share(A, 333), share(B, 333), share(C, 334));
        assertSame(fixed, fixed.retaining(STORED_EQUAL));
        ExpenseSplit storedFixed = split(SplitStrategy.FIXED, 1000, share(A, 334), share(B, 333), share(C, 333));
        ExpenseSplit equal = equal(1000, A, B, C);
        assertSame(equal, equal.retaining(storedFixed));
    }

    @Test
    void aSplitNeedsAPositiveTotalAndDistinctConservingShares() {
        assertThrows(IllegalArgumentException.class, () -> split(SplitStrategy.FIXED, 0, share(A, 0)));
        assertThrows(IllegalArgumentException.class, () -> split(SplitStrategy.EQUAL, 1));
        assertThrows(IllegalArgumentException.class, () -> split(SplitStrategy.FIXED, 2, share(A, 1), share(A, 1)));
        assertThrows(IllegalArgumentException.class, () -> split(SplitStrategy.FIXED, 2, share(A, 1)));
        assertThrows(IllegalArgumentException.class, () -> split(SplitStrategy.FIXED, Integer.MAX_VALUE,
            share(A, Integer.MAX_VALUE), share(B, Integer.MAX_VALUE)));
        assertThrows(UnsupportedOperationException.class, () -> STORED_EQUAL.shares().add(share(A, 0)));
    }

    private static ExpenseSplit equal(int total, UUID... participants) {
        return calculated(total, List.of(participants), new SplitConfiguration.Equal());
    }

    private static ExpenseSplit fixed(Allocation... shares) {
        List<Allocation> requested = List.of(shares);
        return calculated(1000, requested.stream().map(Allocation::participantId).toList(),
            new SplitConfiguration.Fixed(requested.stream().map(ExpenseSplitTests::candidate).toList()));
    }

    private static ExpenseSplit calculated(int total, List<UUID> participants, SplitConfiguration configuration) {
        return ExpenseSplit.calculate(new ExpenseAmount(total), participants, configuration)
            .fold(split -> split, issue -> { throw new AssertionError(issue); });
    }

    private static ExpenseSplit split(SplitStrategy strategy, int total, Allocation... shares) {
        return new ExpenseSplit(strategy, new ExpenseAmount(total), List.of(shares));
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    private static AllocationCandidate candidate(Allocation share) {
        return new AllocationCandidate(share.participantId(), share.amount().toMoney());
    }
}
