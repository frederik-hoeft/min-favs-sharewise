package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import java.util.List;
import java.util.Objects;

/**
 * The effective version of one expense at a snapshot with all its stored shares, and the actors of
 * the response as selected by {@link ActorSets}: payer, every participant and the change author, and
 * the caller if Finance retains an actor for them.
 *
 * <p>Shares are exactly the stored ones, including zero shares and remainder distributions the
 * current split algorithm would not produce, in canonical participant order. They must number the
 * summary's participant count and sum to its total; anything else is a data-contract error.
 */
public record ExpenseDetail(ExpenseSummary expense, List<Allocation> shares, List<ActorReference> actors) {

    public ExpenseDetail {
        Objects.requireNonNull(expense, "expense");
        shares = Allocation.canonicalShares(shares, expense.total());
        actors = List.copyOf(Objects.requireNonNull(actors, "actors"));
        if (shares.size() != expense.participantCount()) {
            throw new IllegalArgumentException("Expense " + expense.key() + " has " + shares.size()
                    + " shares but " + expense.participantCount() + " participants");
        }
    }
}
