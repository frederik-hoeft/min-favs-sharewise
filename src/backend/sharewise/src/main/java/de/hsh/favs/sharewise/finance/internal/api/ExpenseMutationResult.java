package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.CommittedExpense;
import java.util.UUID;

/** Wire acknowledgment of a committed creation, correction or removal. */
record ExpenseMutationResult(UUID groupId, UUID key, String revision) {

    static ExpenseMutationResult of(CommittedExpense expense) {
        return new ExpenseMutationResult(expense.groupId(), expense.key(),
            FinancialRevisionCodec.encode(expense.revision()));
    }
}
