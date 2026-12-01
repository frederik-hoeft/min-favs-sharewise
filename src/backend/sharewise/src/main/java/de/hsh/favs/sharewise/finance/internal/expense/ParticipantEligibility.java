package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Whether the actors of a group permit the participants of a new expense version. */
enum ParticipantEligibility {
    /** Every participant that must be active is. */
    ELIGIBLE,
    /** At least one participant that must be active is unknown to the group. */
    NOT_READY,
    /** All participants that must be active are known, but at least one was removed from the group. */
    INACTIVE;

    /**
     * Participants of the immediately preceding version may stay whatever their state; every other
     * participant must be active, including one that only an earlier version had.
     *
     * @param requested the participants of the new version
     * @param preceding the participants of the immediately preceding version; empty for a creation
     * @param states    the states of at least the requested participants that the group knows
     */
    static ParticipantEligibility of(Set<UUID> requested, Set<UUID> preceding, Map<UUID, MembershipState> states) {
        Objects.requireNonNull(requested, "requested");
        Objects.requireNonNull(preceding, "preceding");
        Objects.requireNonNull(states, "states");
        ParticipantEligibility eligibility = ELIGIBLE;
        for (UUID participant : requested) {
            if (preceding.contains(participant)) {
                continue;
            }
            switch (states.get(participant)) {
                case ACTIVE -> { }
                case REMOVED -> eligibility = INACTIVE;
                // Takes precedence over an inactive participant, whichever comes first.
                case null -> {
                    return NOT_READY;
                }
            }
        }
        return eligibility;
    }
}
