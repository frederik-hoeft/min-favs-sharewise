package de.hsh.favs.sharewise.finance.internal.query;

import java.util.List;
import java.util.Objects;

/** One effective report and the current states of its referenced actors and optional caller. */
public record SettlementDetail(SettlementSummary settlement, List<ActorReference> actors) {
    public SettlementDetail {
        Objects.requireNonNull(settlement, "settlement");
        actors = List.copyOf(Objects.requireNonNull(actors, "actors"));
    }
}
