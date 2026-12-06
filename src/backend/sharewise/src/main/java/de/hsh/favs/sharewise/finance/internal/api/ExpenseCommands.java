package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.CorrectExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.expense.CreateExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.expense.RemoveExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Converts decoded requests into commands. Only identifiers in the path are rejected here, because the
 * membership check needs them. All other values travel in the command, and the operation reports their
 * errors after that check.
 */
final class ExpenseCommands {

    private ExpenseCommands() {
    }

    static Result<CreateExpenseCommand, ValidationErrors> create(String groupId, ExpenseRequest request) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        return errors.isEmpty()
            ? Result.ok(new CreateExpenseCommand(group.orElseThrow(), request.toInput()))
            : Result.err(new ValidationErrors(errors));
    }

    static Result<CorrectExpenseCommand, ValidationErrors> correct(String groupId, String expenseKey,
            CorrectExpenseRequest request) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        Optional<UUID> key = PathIdentifiers.parse(PathIdentifiers.EXPENSE_KEY, expenseKey, errors);
        return errors.isEmpty()
            ? Result.ok(new CorrectExpenseCommand(group.orElseThrow(), key.orElseThrow(),
                ExpectedRevision.decode(request.expectedRevision(), "expense"), request.toInput()))
            : Result.err(new ValidationErrors(errors));
    }

    /** @param expectedRevision all values of the query parameter; a repeated one is not interpreted */
    static Result<RemoveExpenseCommand, ValidationErrors> remove(String groupId, String expenseKey,
            List<String> expectedRevision) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        Optional<UUID> key = PathIdentifiers.parse(PathIdentifiers.EXPENSE_KEY, expenseKey, errors);
        if (!errors.isEmpty()) {
            return Result.err(new ValidationErrors(errors));
        }
        Result<FinancialRevision, ValidationError> revision = ExpectedRevision.decode(expectedRevision, "expense");
        return Result.ok(new RemoveExpenseCommand(group.orElseThrow(), key.orElseThrow(), revision));
    }

}
