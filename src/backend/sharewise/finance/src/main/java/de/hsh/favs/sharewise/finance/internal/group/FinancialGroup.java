package de.hsh.favs.sharewise.finance.internal.group;

import java.util.Objects;
import java.util.UUID;

/** Immutable snapshot of a Finance root; the value itself carries no lock handle. */
public record FinancialGroup(UUID id, FinancialGroupState state, FinancialRevision currentRevision) {

    public FinancialGroup {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(currentRevision, "currentRevision");
    }
}
