package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/**
 * A group lifecycle journal subject: the state the group entered at this revision. Its journal kind
 * is always {@code update}; the previous state is derived from the preceding lifecycle entry or the
 * initial {@code open}. Provisioning is technical and never a lifecycle result.
 */
public record LifecycleChange(UUID groupId, FinancialRevision revision, FinancialGroupState newState)
        implements FinancialChange {

    public LifecycleChange {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(revision, "revision").requirePositive();
        Objects.requireNonNull(newState, "newState");
        if (newState == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("Provisioning is not a lifecycle state");
        }
    }
}
