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
 * <p>Reader ports returning this type require an active caller-owned transaction segment. They
 * never start, commit or nest a segment. Each invocation executes exactly one SQL statement,
 * resolving root, revision, lifecycle and projection from the same statement snapshot even under
 * {@code READ COMMITTED}. Reads take no row lock and do not wait for writers holding the root lock.
 * Projection evaluation is restricted to a ready root and a bound within its head. Ordinary read
 * segments observe committed data; in a write segment the statement also sees its own prior writes.
 *
 * <p>Reader failures propagate through Spring repository exception translation as
 * {@code DataAccessException} subtypes; a violated stored-data contract reaches callers as
 * {@code InvalidDataAccessApiUsageException} with the original exception as its cause. Null
 * arguments fail with an untranslated {@code NullPointerException}. These are not expected
 * business outcomes.
 *
 * <p>The constructor rejects a resolution that contradicts the root (another group, a provisioning
 * or missing root, or a revision above the head), so an operation never sees a snapshot that the
 * statement could not have produced.
 */
public record SnapshotRead<T>(FinancialGroupLookup root, Optional<FinancialView<T>> resolved) {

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
}
