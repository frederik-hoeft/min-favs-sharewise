package de.hsh.favs.sharewise.finance.internal.query;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Effective Settlement terms and their exact immutable version provenance. */
public record SettlementSummary(SettlementPayload settlement, ChangeMetadata change) {
    public SettlementSummary {
        Objects.requireNonNull(settlement, "settlement");
        Objects.requireNonNull(change, "change");
    }

    /** Parties and author referenced by this version; ActorSets deduplicates them. */
    public List<UUID> referencedActors() {
        return List.of(settlement.senderId(), settlement.recipientId(), change.actorId());
    }
}
