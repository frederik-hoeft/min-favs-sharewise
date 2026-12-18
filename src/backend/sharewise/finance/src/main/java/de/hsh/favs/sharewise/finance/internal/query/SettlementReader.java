package de.hsh.favs.sharewise.finance.internal.query;

import java.util.Optional;
import java.util.UUID;

/**
 * Effective Settlement projections at a financial revision.
 * Each invocation follows the single-statement, caller-owned read contract of {@link SnapshotRead}.
 */
public interface SettlementReader {

    /** Effective Settlements at the bound, selected by the same rule as Expenses, with exact provenance. */
    SnapshotRead<SettlementList> settlements(UUID groupId, RevisionBound bound, UUID callerId);

    /** The effective report for the key at the bound, or empty; includes parties, author and caller actors. */
    SnapshotRead<Optional<SettlementDetail>> settlement(UUID groupId, UUID key, RevisionBound bound, UUID callerId);
}
