package de.hsh.favs.sharewise.finance.internal.persistence;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;

/**
 * The one mapping between Finance's stored lifecycle and membership representations and their
 * domain values, shared by every Finance adapter so that no two adapters can map a state differently.
 */
final class PersistedStates {

    private PersistedStates() {
    }

    static FinancialGroupState groupState(GroupState state) {
        return switch (state) {
            case provisioning -> FinancialGroupState.PROVISIONING;
            case open -> FinancialGroupState.OPEN;
            case closed -> FinancialGroupState.CLOSED;
            case archived -> FinancialGroupState.ARCHIVED;
        };
    }

    static GroupState databaseState(FinancialGroupState state) {
        return switch (state) {
            case PROVISIONING -> GroupState.provisioning;
            case OPEN -> GroupState.open;
            case CLOSED -> GroupState.closed;
            case ARCHIVED -> GroupState.archived;
        };
    }

    /** An actor row stores removal as its {@code deleted} flag; the identity is retained either way. */
    static MembershipState membershipState(boolean deleted) {
        return deleted ? MembershipState.REMOVED : MembershipState.ACTIVE;
    }

    static boolean deleted(MembershipState state) {
        return switch (state) {
            case ACTIVE -> false;
            case REMOVED -> true;
        };
    }
}
