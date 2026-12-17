package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import java.util.Objects;
import java.util.UUID;

/**
 * The effective version of one expense at a snapshot, with the provenance of that version. Name and
 * description are returned as stored, without the current input policy, so a later policy change
 * cannot make an old version unreadable; the description is {@code null} when absent. The
 * participant count is the number of stored shares of the version, which is always positive.
 */
public record ExpenseSummary(UUID key, ChangeMetadata change, UUID payerId, String name, String description,
        ExpenseAmount total, SplitStrategy splitStrategy, int participantCount) {

    public ExpenseSummary {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(payerId, "payerId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(splitStrategy, "splitStrategy");
        if (total.value() == 0) {
            throw new IllegalArgumentException("Expense total must be positive: " + key);
        }
        if (participantCount < 1) {
            throw new IllegalArgumentException("Expense " + key + " has no participant");
        }
    }
}
