package de.hsh.favs.sharewise.finance.internal.query;

import java.util.Objects;
import java.util.UUID;

/** A read of one expense of the group, its detail or its history, at a revision bound. */
public record ExpenseReadQuery(UUID groupId, UUID expenseKey, RevisionBound bound) {

    public ExpenseReadQuery {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(expenseKey, "expenseKey");
        Objects.requireNonNull(bound, "bound");
    }
}
