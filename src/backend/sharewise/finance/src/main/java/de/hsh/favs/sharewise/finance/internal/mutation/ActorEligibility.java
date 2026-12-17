package de.hsh.favs.sharewise.finance.internal.mutation;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import java.util.Optional;

/** Eligibility for a monetary caller, based solely on the locked actor-state projection. */
public final class ActorEligibility {

    private ActorEligibility() {}

    public static Optional<MonetaryFailure> activeCallerFailure(MembershipState state) {
        return switch (state) {
            case null -> Optional.of(new MonetaryFailure.ActorNotReady());
            case REMOVED -> Optional.of(new MonetaryFailure.ActorInactive());
            case ACTIVE -> Optional.empty();
        };
    }
}
