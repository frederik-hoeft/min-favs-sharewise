package de.hsh.favs.sharewise.finance.internal.lifecycle;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/** The committed transition itself: the group, its new head and the state it entered there. */
public record LifecycleSnapshot(UUID groupId, FinancialRevision revision, FinancialGroupState state) {

    public LifecycleSnapshot {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(revision, "revision").requirePositive();
        Objects.requireNonNull(state, "state");
        if (state == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("Provisioning is not a lifecycle state");
        }
    }
}
