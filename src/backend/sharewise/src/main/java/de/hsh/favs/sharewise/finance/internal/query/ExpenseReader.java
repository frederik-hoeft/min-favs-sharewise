package de.hsh.favs.sharewise.finance.internal.query;

import java.util.Optional;
import java.util.UUID;

/**
 * Effective Expense projections at a financial revision.
 * Each invocation follows the single-statement, caller-owned read contract of {@link SnapshotRead}.
 */
public interface ExpenseReader {

    /**
     * Every effective expense of the group at the bound: per key the version with the greatest
     * revision at or before it, unless that version is a removal. Each carries the provenance of its
     * own version. The actors are those of {@link ExpenseList}, with {@code callerId} as the caller.
     */
    SnapshotRead<ExpenseList> expenses(UUID groupId, RevisionBound bound, UUID callerId);

    /**
     * The effective version of the key at the bound, selected as by {@link #expenses}, with its stored
     * shares, or empty if the key has none there: unknown in this group, created after the bound or
     * removed at or before it. An earlier live version is never substituted for a removal.
     */
    SnapshotRead<Optional<ExpenseDetail>> expense(UUID groupId, UUID key, RevisionBound bound, UUID callerId);
}
