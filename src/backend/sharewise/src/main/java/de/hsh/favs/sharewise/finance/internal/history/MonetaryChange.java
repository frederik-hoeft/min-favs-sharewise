package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.UUID;

/** A versioned monetary subject with a logical key and subject-specific author invariant. */
public sealed interface MonetaryChange extends FinancialChange permits ExpenseChange, SettlementChange {
    ChangeKind kind();
    UUID groupId();
    UUID key();
    FinancialRevision revision();
    void requireAuthor(UUID actorId);
}
