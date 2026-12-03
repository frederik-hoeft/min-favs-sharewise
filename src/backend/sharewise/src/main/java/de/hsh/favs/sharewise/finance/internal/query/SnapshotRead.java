package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupLookup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import java.util.Objects;
import java.util.Optional;

/**
 * What one read statement observed: the group's root, and the snapshot and projection at the
 * resolved revision if the root is ready and the bound lies within its head. The read decides
 * nothing; readiness, an exceeded bound and the absence of a requested entity are decided by the
 * operation from these facts, using the root's shared readiness check.
 *
 * <p>The constructor rejects a resolution that contradicts the root (another group, a provisioning
 * or missing root, or a revision above the head), so an operation never sees a snapshot that the
 * statement could not have produced.
 */
public record SnapshotRead<T>(FinancialGroupLookup root, Optional<Resolved<T>> resolved) {

    public SnapshotRead {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(resolved, "resolved");
        if (resolved.isPresent()) {
            FinancialSnapshot snapshot = resolved.get().snapshot();
            FinancialGroup group = root.group().orElseThrow(() ->
                    new IllegalArgumentException("A resolved read needs a root: " + snapshot.groupId()));
            if (group.state() == FinancialGroupState.PROVISIONING || !group.id().equals(snapshot.groupId())
                    || snapshot.revision().compareTo(group.currentRevision()) > 0) {
                throw new IllegalArgumentException("Snapshot " + snapshot + " contradicts root " + group);
            }
        }
    }

    /** The snapshot of a ready root at a bound within its head, and the projection at that snapshot. */
    public record Resolved<T>(FinancialSnapshot snapshot, T projection) {

        public Resolved {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(projection, "projection");
        }
    }
}
