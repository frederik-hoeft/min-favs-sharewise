package de.hsh.favs.sharewise.finance.internal.query;

import java.util.List;
import java.util.Objects;

/** Effective reports, newest version first, and the current states of their referenced actors. */
public record SettlementList(List<SettlementSummary> items, List<ActorReference> actors) {
    public SettlementList {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        actors = List.copyOf(Objects.requireNonNull(actors, "actors"));
        for (int index = 1; index < items.size(); index++) {
            if (items.get(index - 1).change().revision().compareTo(items.get(index).change().revision()) <= 0) {
                throw new IllegalArgumentException("Settlements must be in descending revision order");
            }
        }
    }
}
