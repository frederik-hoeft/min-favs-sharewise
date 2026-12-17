package de.hsh.favs.sharewise.finance.internal.expense;

import java.util.Objects;
import java.util.UUID;

/** Creates an expense in a group. The caller pays, and the input is validated after their admission. */
public record CreateExpenseCommand(UUID groupId, ExpenseInput input) {

    public CreateExpenseCommand {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(input, "input");
    }
}
