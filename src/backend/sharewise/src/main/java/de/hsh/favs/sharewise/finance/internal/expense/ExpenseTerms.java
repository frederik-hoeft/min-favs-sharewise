package de.hsh.favs.sharewise.finance.internal.expense;

import java.util.Objects;
import java.util.Optional;

/** Validated expense content that a creation or correction asks for. */
record ExpenseTerms(ExpenseName name, Optional<ExpenseDescription> description, ExpenseSplit split) {

    ExpenseTerms {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(split, "split");
    }
}
