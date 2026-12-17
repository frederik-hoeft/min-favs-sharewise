package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Validated expense content that a creation or correction asks for. */
record ExpenseTerms(ExpenseName name, Optional<ExpenseDescription> description, ExpenseSplit split) {

    ExpenseTerms {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(split, "split");
    }

    /** The same name and description with another split. */
    ExpenseTerms withSplit(ExpenseSplit replacement) {
        return new ExpenseTerms(name, description, replacement);
    }

    /** The live version that stores these terms at the given coordinates. */
    ExpenseVersion versionAt(UUID groupId, UUID key, FinancialRevision revision, UUID payerId) {
        return new ExpenseVersion(groupId, key, revision, payerId, name.value(),
                description.map(ExpenseDescription::value).orElse(null), split.total(), split.strategy(), false,
                split.shares());
    }
}
