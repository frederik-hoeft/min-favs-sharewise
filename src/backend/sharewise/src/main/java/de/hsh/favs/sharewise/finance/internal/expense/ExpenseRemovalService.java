package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.List;
import java.util.Objects;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Removes an expense, following the {@link MonetaryMutationProtocol}. Under the root lock, the caller
 * must have paid the latest version and expected exactly that version. The removal appends a complete
 * copy of that version, including its shares, marked as deleted; its participants need not be active.
 * Removal is final: afterwards the expense is not found.
 */
@Component
@Scope("operation")
public class ExpenseRemovalService {

    private final MonetaryMutationProtocol protocol;
    private final ExpenseMutationRules rules;

    ExpenseRemovalService(MonetaryMutationProtocol protocol, ExpenseMutationRules rules) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.rules = Objects.requireNonNull(rules, "rules");
    }

    public Result<CommittedMutation, MonetaryFailure> remove(RemoveExpenseCommand command) {
        Objects.requireNonNull(command, "command");
        return protocol.<FinancialRevision>mutate(command.groupId(),
                () -> command.expectedRevision().mapError(error -> new ValidationErrors(List.of(error))),
                (group, expected) -> rules.editableVersion(group, command.expenseKey(), expected)
                        .map(latest -> revision -> new ExpenseChange(latest.tombstoneAt(revision),
                                ChangeKind.DELETE)));
    }
}
