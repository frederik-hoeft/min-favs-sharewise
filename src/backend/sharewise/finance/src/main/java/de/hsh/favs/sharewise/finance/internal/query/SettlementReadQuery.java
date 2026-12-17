package de.hsh.favs.sharewise.finance.internal.query;

import java.util.Objects;
import java.util.UUID;

/** A read of one Settlement of the group, its detail or its history, at a revision bound. */
public record SettlementReadQuery(UUID groupId, UUID settlementKey, RevisionBound bound) {

    public SettlementReadQuery {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(settlementKey, "settlementKey");
        Objects.requireNonNull(bound, "bound");
    }
}
