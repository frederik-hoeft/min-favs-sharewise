package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import java.util.Objects;
import java.util.UUID;

/** The compact immutable terms of an exact Settlement version, without its provenance. */
public record SettlementPayload(UUID key, UUID senderId, UUID recipientId, ExpenseAmount amount) {
    public SettlementPayload {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(senderId, "senderId");
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(amount, "amount");
        if (senderId.equals(recipientId) || amount.value() == 0) {
            throw new IllegalArgumentException("Invalid Settlement terms: " + key);
        }
    }
}
