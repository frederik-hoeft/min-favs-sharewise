package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import java.util.Objects;
import java.util.UUID;

/** One participant's share of an expense version; zero marks a participant without a cost share. */
public record ExpenseShare(UUID participantId, ExpenseAmount amount) {

    public ExpenseShare {
        Objects.requireNonNull(participantId, "participantId");
        Objects.requireNonNull(amount, "amount");
    }
}
