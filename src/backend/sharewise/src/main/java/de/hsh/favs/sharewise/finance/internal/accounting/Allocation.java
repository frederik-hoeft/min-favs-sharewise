package de.hsh.favs.sharewise.finance.internal.accounting;

import java.util.Objects;
import java.util.UUID;

/** Accepted, bounded share. */
public record Allocation(UUID participantId, ExpenseAmount amount) {
    public Allocation {
        Objects.requireNonNull(participantId, "participantId");
        Objects.requireNonNull(amount, "amount");
    }
}
