package de.hsh.favs.sharewise.finance.internal.accounting;

import static org.junit.jupiter.api.Assertions.*;

import de.hsh.favs.sharewise.shared.result.Result;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SplitCalculatorTests {
    private static final UUID A = UUID.fromString("7fffffff-0000-4000-8000-000000000000");
    private static final UUID B = UUID.fromString("80000000-0000-4000-8000-000000000000");
    private static final UUID C = UUID.fromString("ffffffff-0000-4000-8000-000000000000");
    private static final SplitConfiguration.Equal EQUAL = new SplitConfiguration.Equal();

    @Test
    void equalUsesCanonicalOrderAndPreservesZeroShares() {
        assertEquals(Result.ok(List.of(allocation(A, 334), allocation(B, 333), allocation(C, 333))),
                SplitCalculator.calculateSplit(Money.ofMinor(1000), List.of(C, A, B), EQUAL));
        assertEquals(Result.ok(List.of(allocation(A, 1), allocation(B, 0), allocation(C, 0))),
                SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(B, C, A), EQUAL));
        assertEquals(Result.ok(List.of(allocation(A, 1073741824), allocation(B, 1073741823))),
                SplitCalculator.calculateSplit(Money.ofMinor(Integer.MAX_VALUE), List.of(B, A), EQUAL));
        assertEquals(Result.ok(List.of(allocation(A, Integer.MAX_VALUE))),
                SplitCalculator.calculateSplit(Money.ofMinor(Integer.MAX_VALUE), List.of(A), EQUAL));
    }

    @Test
    void equalConservesAndIsPermutationIndependent() {
        for (int total : new int[]{1, 2, 3, 10, 1000, Integer.MAX_VALUE}) {
            for (int count = 1; count <= 12; count++) {
                List<UUID> ids = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    ids.add(new UUID(i % 2 == 0 ? i : Long.MIN_VALUE + i, i));
                }
                List<Allocation> first = SplitCalculator.calculateSplit(Money.ofMinor(total), ids, EQUAL)
                        .fold(value -> value, issue -> { throw new AssertionError(issue); });
                Collections.reverse(ids);
                assertEquals(Result.ok(first), SplitCalculator.calculateSplit(Money.ofMinor(total), ids, EQUAL));
                assertEquals(count, first.size());
                assertEquals(total, first.stream().mapToLong(a -> a.amount().value()).sum());
                assertEquals(ids.stream().map(UUID::toString).sorted().toList(),
                        first.stream().map(a -> a.participantId().toString()).toList());
                assertThrows(UnsupportedOperationException.class, () -> first.add(allocation(A, 0)));
            }
        }
    }

    @Test
    void fixedPreservesSharesAndRejectsNonconservingLargeSums() {
        assertEquals(Result.ok(List.of(allocation(A, 0), allocation(B, Integer.MAX_VALUE))),
                SplitCalculator.calculateSplit(Money.ofMinor(Integer.MAX_VALUE), List.of(B, A),
                        fixed(candidate(B, Integer.MAX_VALUE), candidate(A, 0))));
        assertEquals(Result.err(SplitIssue.NONCONSERVATION),
                SplitCalculator.calculateSplit(Money.ofMinor(Integer.MAX_VALUE), List.of(A, B),
                        fixed(candidate(A, Integer.MAX_VALUE), candidate(B, Integer.MAX_VALUE))));
        assertEquals(Result.err(SplitIssue.INVALID_SHARE),
                SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A), fixed(candidate(A, 2147483648L))));
        assertEquals(Result.err(SplitIssue.INVALID_SHARE),
                SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A), fixed(candidate(A, -1))));
    }

    @Test
    void typedValidationPrecedence() {
        assertEquals(Result.err(SplitIssue.INVALID_TOTAL), SplitCalculator.calculateSplit(Money.ZERO, List.of(), EQUAL));
        assertEquals(Result.err(SplitIssue.INVALID_TOTAL), SplitCalculator.calculateSplit(Money.ofMinor(-1), List.of(), EQUAL));
        assertEquals(Result.err(SplitIssue.INVALID_TOTAL), SplitCalculator.calculateSplit(Money.ofMinor(new BigInteger("2147483648")), List.of(A), EQUAL));
        assertEquals(Result.err(SplitIssue.INVALID_PARTICIPANTS), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A, A), fixed()));
        assertEquals(Result.err(SplitIssue.INVALID_PARTICIPANTS), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(), EQUAL));
        assertEquals(Result.err(SplitIssue.INVALID_ALLOCATIONS), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A), fixed(candidate(B, -1))));
        assertEquals(Result.err(SplitIssue.INVALID_ALLOCATIONS), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A, B), fixed(candidate(A, 1), candidate(A, -1))));
        assertEquals(Result.err(SplitIssue.INVALID_ALLOCATIONS), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A, B), fixed(candidate(A, 1))));
        assertEquals(Result.err(SplitIssue.INVALID_SHARE), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A, B), fixed(candidate(A, -1))));
        assertEquals(Result.err(SplitIssue.NONCONSERVATION), SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A), fixed(candidate(A, 0))));
        assertThrows(NullPointerException.class, () -> SplitCalculator.calculateSplit(Money.ofMinor(1), List.of(A), null));
    }

    private static Allocation allocation(UUID id, int value) { return new Allocation(id, new ExpenseAmount(value)); }
    private static AllocationCandidate candidate(UUID id, long value) { return new AllocationCandidate(id, Money.ofMinor(value)); }
    private static SplitConfiguration.Fixed fixed(AllocationCandidate... candidates) { return new SplitConfiguration.Fixed(List.of(candidates)); }
}
