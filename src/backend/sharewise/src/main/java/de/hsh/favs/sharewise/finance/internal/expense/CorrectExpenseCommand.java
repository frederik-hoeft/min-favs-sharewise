package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.Objects;
import java.util.UUID;

/**
 * Replaces the complete content of an expense.
 *
 * @param expectedRevision the positive version the caller edited, or why the given one is unusable; an
 *                         unusable one is reported together with the input errors after admission
 */
public record CorrectExpenseCommand(UUID groupId, UUID expenseKey,
        Result<FinancialRevision, ValidationError> expectedRevision, ExpenseInput input) {

    public CorrectExpenseCommand {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(expenseKey, "expenseKey");
        Objects.requireNonNull(expectedRevision, "expectedRevision");
        Objects.requireNonNull(input, "input");
    }
}
