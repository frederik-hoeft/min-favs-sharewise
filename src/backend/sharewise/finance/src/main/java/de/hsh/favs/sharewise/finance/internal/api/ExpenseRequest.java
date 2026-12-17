package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.ExpenseInput;
import java.math.BigInteger;
import java.util.List;

/**
 * Wire form of {@code ExpenseInput}. Amounts accept integers beyond the valid range, and both lists are
 * optional, so that validation can report them by name instead of a decoding failure.
 */
record ExpenseRequest(
        String name,
        String description,
        BigInteger totalAmountMinor,
        String splitStrategy,
        List<String> participantIds,
        List<Share> allocations) {

    record Share(String participantId, BigInteger amountMinor) {
    }

    ExpenseInput toInput() {
        // Stream.toList keeps null elements, which validation reports with their index.
        List<ExpenseInput.Share> shares = allocations == null ? null : allocations.stream()
            .map(share -> share == null ? null : new ExpenseInput.Share(share.participantId(), share.amountMinor()))
            .toList();
        return new ExpenseInput(name, description, totalAmountMinor, splitStrategy, participantIds, shares);
    }
}
