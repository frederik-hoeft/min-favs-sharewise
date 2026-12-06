package de.hsh.favs.sharewise.finance.internal.query;

import java.util.List;
import java.util.Objects;

/**
 * Every effective expense of a snapshot in descending order of its change revision, and the actors
 * of the response as selected by {@link ActorSets}: payers and change authors of the listed versions
 * and the caller if Finance retains an actor for them.
 */
public record ExpenseList(List<ExpenseSummary> items, List<ActorReference> actors) {

    public ExpenseList {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        actors = List.copyOf(Objects.requireNonNull(actors, "actors"));
        for (int index = 1; index < items.size(); index++) {
            if (items.get(index - 1).change().revision().compareTo(items.get(index).change().revision()) <= 0) {
                throw new IllegalArgumentException("Expenses must be in descending revision order");
            }
        }
    }
}
