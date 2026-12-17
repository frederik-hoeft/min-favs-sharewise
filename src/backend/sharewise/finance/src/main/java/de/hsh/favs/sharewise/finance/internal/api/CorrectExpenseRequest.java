package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.ExpenseInput;
import java.math.BigInteger;
import java.util.List;

/** Wire form of {@code CorrectExpenseInput}: a complete {@link ExpenseRequest} and the edited version. */
record CorrectExpenseRequest(
        String expectedRevision,
        String name,
        String description,
        BigInteger totalAmountMinor,
        String splitStrategy,
        List<String> participantIds,
        List<ExpenseRequest.Share> allocations) {

    ExpenseInput toInput() {
        return new ExpenseRequest(name, description, totalAmountMinor, splitStrategy, participantIds, allocations)
            .toInput();
    }
}
