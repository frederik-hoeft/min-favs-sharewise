package de.hsh.favs.sharewise.finance.internal.accounting;

import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Accepted, bounded share. */
public record Allocation(UUID participantId, ExpenseAmount amount) {

    private static final Comparator<Allocation> BY_PARTICIPANT =
            Comparator.comparing(Allocation::participantId, UuidComparators.CANONICAL);

    public Allocation {
        Objects.requireNonNull(participantId, "participantId");
        Objects.requireNonNull(amount, "amount");
    }

    /**
     * The complete shares of one expense version in canonical lowercase UUID lexical order by
     * participant ID, after checking the invariants every stored version satisfies: at least one
     * share, distinct participants and a sum equal to the total. The shares are not recalculated. A
     * violation is a programming or data-contract error and throws {@code IllegalArgumentException}.
     */
    public static List<Allocation> canonicalShares(List<Allocation> shares, ExpenseAmount total) {
        Objects.requireNonNull(shares, "shares");
        Objects.requireNonNull(total, "total");
        if (shares.isEmpty()) {
            throw new IllegalArgumentException("Expense version needs at least one share");
        }
        List<Allocation> sorted = new ArrayList<>(shares.size());
        for (Allocation share : shares) {
            sorted.add(Objects.requireNonNull(share, "share"));
        }
        sorted.sort(BY_PARTICIPANT);
        long sum = 0;
        for (int index = 0; index < sorted.size(); index++) {
            Allocation share = sorted.get(index);
            if (index > 0 && sorted.get(index - 1).participantId().equals(share.participantId())) {
                throw new IllegalArgumentException("Duplicate expense participant: " + share.participantId());
            }
            sum += share.amount().value();
        }
        if (sum != total.value()) {
            throw new IllegalArgumentException("Expense shares sum to " + sum + " instead of " + total.value());
        }
        return List.copyOf(sorted);
    }
}
