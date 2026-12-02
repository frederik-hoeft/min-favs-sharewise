package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.List;
import java.util.Objects;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Removes an expense, following the {@link ExpenseMutationProtocol}. Under the root lock, the caller
 * must have paid the latest version and expected exactly that version. The removal appends a complete
 * copy of that version, including its shares, marked as deleted; its participants need not be active.
 * Removal is final: afterwards the expense is not found.
 */
@Component
@Scope("operation")
public class ExpenseRemovalService {

    private final ExpenseMutationProtocol protocol;

    ExpenseRemovalService(ExpenseMutationProtocol protocol) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
    }

    public Result<CommittedExpense, ExpenseFailure> remove(RemoveExpenseCommand command) {
        Objects.requireNonNull(command, "command");
        return protocol.<FinancialRevision>mutate(command.groupId(),
                () -> command.expectedRevision().mapError(error -> new ValidationErrors(List.of(error))),
                (group, expected) -> protocol.editableVersion(group, command.expenseKey(), expected)
                        .map(latest -> revision -> new ExpenseChange(latest.tombstoneAt(revision),
                                ChangeKind.DELETE)));
    }
}
