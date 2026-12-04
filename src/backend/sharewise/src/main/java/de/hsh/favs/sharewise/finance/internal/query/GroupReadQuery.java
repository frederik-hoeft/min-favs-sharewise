package de.hsh.favs.sharewise.finance.internal.query;

import java.util.Objects;
import java.util.UUID;

/** A read of group-wide financial state, the expense list or the journal, at a revision bound. */
public record GroupReadQuery(UUID groupId, RevisionBound bound) {

    public GroupReadQuery {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(bound, "bound");
    }
}
