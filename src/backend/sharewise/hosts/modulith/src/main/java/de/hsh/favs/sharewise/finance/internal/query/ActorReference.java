package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import java.util.Objects;
import java.util.UUID;

/**
 * A retained Finance actor with its current membership state as observed by the read. The state is
 * never historical, even in a response at an earlier financial revision: membership is not versioned
 * by the financial journal.
 */
public record ActorReference(UUID userId, MembershipState status) {

    public ActorReference {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(status, "status");
    }
}
