package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.CanonicalUuid;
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

    private static final String GROUP_ID = "groupId";
    private static final String EXPENSE_KEY = "expenseKey";
    private static final String EXPECTED_REVISION = "expectedRevision";

    private ExpenseCommands() {
    }

    static Result<CreateExpenseCommand, ValidationErrors> create(String groupId, ExpenseRequest request) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = pathId(GROUP_ID, groupId, errors);
        return errors.isEmpty()
            ? Result.ok(new CreateExpenseCommand(group.orElseThrow(), request.toInput()))
            : Result.err(new ValidationErrors(errors));
    }

    static Result<CorrectExpenseCommand, ValidationErrors> correct(String groupId, String expenseKey,
            CorrectExpenseRequest request) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = pathId(GROUP_ID, groupId, errors);
        Optional<UUID> key = pathId(EXPENSE_KEY, expenseKey, errors);
        return errors.isEmpty()
            ? Result.ok(new CorrectExpenseCommand(group.orElseThrow(), key.orElseThrow(),
                decodeRevision(request.expectedRevision()), request.toInput()))
            : Result.err(new ValidationErrors(errors));
    }

    /** @param expectedRevision all values of the query parameter; a repeated one is not interpreted */
    static Result<RemoveExpenseCommand, ValidationErrors> remove(String groupId, String expenseKey,
            List<String> expectedRevision) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = pathId(GROUP_ID, groupId, errors);
        Optional<UUID> key = pathId(EXPENSE_KEY, expenseKey, errors);
        if (!errors.isEmpty()) {
            return Result.err(new ValidationErrors(errors));
        }
        Result<FinancialRevision, ValidationError> revision = switch (expectedRevision.size()) {
            case 0 -> decodeRevision(null);
            case 1 -> decodeRevision(expectedRevision.getFirst());
            default -> Result.err(invalidRevision());
        };
        return Result.ok(new RemoveExpenseCommand(group.orElseThrow(), key.orElseThrow(), revision));
    }

    private static Optional<UUID> pathId(String field, String raw, List<ValidationError> errors) {
        Optional<UUID> id = CanonicalUuid.parse(raw);
        if (id.isEmpty()) {
            errors.add(new ValidationError(field, "invalid", "Expected a canonical UUID."));
        }
        return id;
    }

    private static Result<FinancialRevision, ValidationError> decodeRevision(String token) {
        if (token == null) {
            return Result.err(new ValidationError(EXPECTED_REVISION, "required",
                "The version of the expense you last read is required."));
        }
        try {
            return Result.ok(FinancialRevisionCodec.decode(token).requirePositive());
        } catch (IllegalArgumentException noncanonicalOrZero) {
            return Result.err(invalidRevision());
        }
    }

    private static ValidationError invalidRevision() {
        return new ValidationError(EXPECTED_REVISION, "invalid", "Expected a single positive revision token.");
    }
}
