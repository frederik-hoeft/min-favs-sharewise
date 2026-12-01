package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/** The expense version that a successful operation committed. */
public record CommittedExpense(UUID groupId, UUID key, FinancialRevision revision) {

    public CommittedExpense {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        revision.requirePositive();
    }
}
