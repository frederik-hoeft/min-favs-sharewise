package de.hsh.favs.sharewise.finance.internal.query;

import java.util.UUID;

/**
 * Exact Expense and Settlement positions at one snapshot, following the single-statement,
 * caller-owned segment contract of {@link SnapshotRead}. Includes current active actors, effective
 * financial contributors (even zero positions or shares), and the caller if retained.
 *
 * <p>An archival operation uses this same capability in its locked write segment at the exact
 * locked head. It must require a resolution matching the locked group, revision and state before
 * evaluating {@link Balances#isSettled()}. This read sees the segment's own writes, does not acquire
 * the lock or authorize the caller, and never starts or completes a transaction. An absent or
 * inconsistent resolution must not be interpreted as settled.
 */
public interface BalanceReader {

    SnapshotRead<Balances> balances(UUID groupId, RevisionBound bound, UUID callerId);
}
