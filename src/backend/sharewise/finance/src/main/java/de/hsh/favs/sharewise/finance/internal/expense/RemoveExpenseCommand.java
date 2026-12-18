package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.Objects;
import java.util.UUID;

/**
 * Removes an expense.
 *
 * @param expectedRevision the positive version the caller saw, or why the given one is unusable; an
 *                         unusable one is reported after admission
 */
public record RemoveExpenseCommand(UUID groupId, UUID expenseKey,
        Result<FinancialRevision, ValidationError> expectedRevision) {

    public RemoveExpenseCommand {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(expenseKey, "expenseKey");
        Objects.requireNonNull(expectedRevision, "expectedRevision");
    }
}
