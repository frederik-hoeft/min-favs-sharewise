package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One complete, immutable expense version as stored: its group-local revision, payer, texts, total,
 * split strategy, deletion flag and all participant shares.
 *
 * <p>The constructor enforces the cross-row invariants the schema leaves to the shared write
 * capability: at least one share, distinct participants and shares summing to a positive total.
 * A violation is a programming or data-contract error and throws {@code IllegalArgumentException}.
 * Shares are kept in canonical lowercase UUID lexical order by participant ID, so a version
 * read back equals the one appended. Name and description are stored texts: they are not validated against the input
 * policy here, so a later policy change can never make an old version unreadable. The
 * description is {@code null} when absent.
 */
public record ExpenseVersion(UUID groupId, UUID key, FinancialRevision revision, UUID payerId, String name,
        String description, ExpenseAmount total, SplitStrategy splitStrategy, boolean deleted,
        List<Allocation> shares) {

    private static final Comparator<Allocation> BY_PARTICIPANT =
            Comparator.comparing(Allocation::participantId, UuidComparators.CANONICAL);

    public ExpenseVersion {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(revision, "revision").requirePositive();
        Objects.requireNonNull(payerId, "payerId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(splitStrategy, "splitStrategy");
        if (total.value() == 0) {
            throw new IllegalArgumentException("Expense total must be positive");
        }
        shares = canonicalShares(shares, total);
    }

    /**
     * The terminal deleted version at the given revision: a complete copy of this live version,
     * including payer, texts, total and shares, marked as deleted. The deletion revision must be
     * greater than this version's revision.
     */
    public ExpenseVersion tombstoneAt(FinancialRevision deletionRevision) {
        if (deleted) {
            throw new IllegalStateException("Expense version is already deleted: " + key);
        }
        if (Objects.requireNonNull(deletionRevision, "deletionRevision").compareTo(revision) <= 0) {
            throw new IllegalArgumentException("Deletion revision must follow revision " + revision.value());
        }
        return new ExpenseVersion(groupId, key, deletionRevision, payerId, name, description, total, splitStrategy,
                true, shares);
    }

    private static List<Allocation> canonicalShares(List<Allocation> shares, ExpenseAmount total) {
        Objects.requireNonNull(shares, "shares");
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
