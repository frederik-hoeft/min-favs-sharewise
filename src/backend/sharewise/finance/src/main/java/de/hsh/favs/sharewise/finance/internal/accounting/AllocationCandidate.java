package de.hsh.favs.sharewise.finance.internal.accounting;

import java.util.Objects;
import java.util.UUID;

/** Fixed split input; its amount may be outside the accepted constituent range. */
public record AllocationCandidate(UUID participantId, Money amount) {
    public AllocationCandidate {
        Objects.requireNonNull(participantId, "participantId");
        Objects.requireNonNull(amount, "amount");
    }
}
