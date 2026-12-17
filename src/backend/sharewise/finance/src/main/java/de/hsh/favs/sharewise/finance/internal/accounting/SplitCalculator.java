package de.hsh.favs.sharewise.finance.internal.accounting;

import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import de.hsh.favs.sharewise.shared.result.Result;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Pure deterministic split policy; does not decide actor eligibility or persist allocations. */
public final class SplitCalculator {
    private SplitCalculator() {}

    public static Result<List<Allocation>, SplitIssue> calculateSplit(
            Money total, List<UUID> participants, SplitConfiguration configuration) {
        Objects.requireNonNull(configuration, "configuration");
        if (total.value().signum() <= 0 || ExpenseAmount.tryFromMoney(total).isFailure()) {
            return Result.err(SplitIssue.INVALID_TOTAL);
        }
        Set<UUID> unique = new HashSet<>(participants);
        if (unique.isEmpty() || unique.size() != participants.size() || unique.contains(null)) {
            return Result.err(SplitIssue.INVALID_PARTICIPANTS);
        }
        List<UUID> sorted = unique.stream().sorted(UuidComparators.CANONICAL).toList();
        return switch (configuration) {
            case SplitConfiguration.Equal ignored -> Result.ok(equal(total, sorted));
            case SplitConfiguration.Fixed fixed -> fixed(total, sorted, unique, fixed.allocations());
        };
    }

    private static List<Allocation> equal(Money total, List<UUID> sorted) {
        BigInteger[] divided = total.value().divideAndRemainder(BigInteger.valueOf(sorted.size()));
        List<Allocation> result = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            BigInteger share = i < divided[1].intValueExact() ? divided[0].add(BigInteger.ONE) : divided[0];
            result.add(new Allocation(sorted.get(i), new ExpenseAmount(share.intValueExact())));
        }
        return List.copyOf(result);
    }

    private static Result<List<Allocation>, SplitIssue> fixed(Money total, List<UUID> sorted,
            Set<UUID> unique, List<AllocationCandidate> candidates) {
        Map<UUID, ExpenseAmount> shares = new HashMap<>();
        Money sum = Money.ZERO;
        for (AllocationCandidate candidate : candidates) {
            UUID id = candidate.participantId();
            if (!unique.contains(id) || shares.containsKey(id)) {
                return Result.err(SplitIssue.INVALID_ALLOCATIONS);
            }
            Result<ExpenseAmount, ExpenseAmount.Issue> narrowed = ExpenseAmount.tryFromMoney(candidate.amount());
            if (narrowed instanceof Result.Ok<ExpenseAmount, ExpenseAmount.Issue>(ExpenseAmount amount)) {
                shares.put(id, amount);
                sum = sum.add(amount.toMoney());
            } else {
                return Result.err(SplitIssue.INVALID_SHARE);
            }
        }
        if (shares.size() != sorted.size()) {
            return Result.err(SplitIssue.INVALID_ALLOCATIONS);
        }
        if (!sum.equals(total)) {
            return Result.err(SplitIssue.NONCONSERVATION);
        }
        return Result.ok(sorted.stream().map(id -> new Allocation(id, shares.get(id))).toList());
    }
}
