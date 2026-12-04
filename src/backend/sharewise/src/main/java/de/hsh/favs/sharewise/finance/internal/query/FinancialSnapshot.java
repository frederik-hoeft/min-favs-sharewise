package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/**
 * The committed financial coordinate a read describes: the group, the resolved revision and the
 * group's business lifecycle at that revision. Technical provisioning is not part of the financial
 * timeline, so a snapshot is never provisioning.
 */
public record FinancialSnapshot(UUID groupId, FinancialRevision revision, FinancialGroupState state) {

    public FinancialSnapshot {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(state, "state");
        if (state == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("A financial snapshot cannot be provisioning: " + groupId);
        }
    }
}
