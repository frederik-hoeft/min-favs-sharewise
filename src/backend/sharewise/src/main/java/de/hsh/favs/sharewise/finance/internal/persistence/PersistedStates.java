package de.hsh.favs.sharewise.finance.internal.persistence;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;

/**
 * The one mapping between Finance's stored lifecycle, membership, split and journal-kind representations and their
 * domain values, shared by every Finance adapter so that no two adapters can map a value differently.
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

    static SplitStrategy splitStrategy(
            de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy strategy) {
        return switch (strategy) {
            case equal -> SplitStrategy.EQUAL;
            case fixed -> SplitStrategy.FIXED;
        };
    }

    static de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy databaseSplitStrategy(
            SplitStrategy strategy) {
        return switch (strategy) {
            case EQUAL -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.equal;
            case FIXED -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy.fixed;
        };
    }

    static ChangeKind changeKind(de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind kind) {
        return switch (kind) {
            case create -> ChangeKind.CREATE;
            case update -> ChangeKind.UPDATE;
            case delete -> ChangeKind.DELETE;
        };
    }

    static de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind databaseKind(ChangeKind kind) {
        return switch (kind) {
            case CREATE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.create;
            case UPDATE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.update;
            case DELETE -> de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.delete;
        };
    }
}
