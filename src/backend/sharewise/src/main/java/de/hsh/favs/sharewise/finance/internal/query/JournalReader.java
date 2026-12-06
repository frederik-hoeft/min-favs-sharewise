package de.hsh.favs.sharewise.finance.internal.query;

import java.util.UUID;

/**
 * Complete and subject-restricted financial journal projections.
 * Each invocation follows the single-statement, caller-owned read contract of {@link SnapshotRead}.
 */
public interface JournalReader {

    /**
     * The group's complete journal at the bound: one entry for every revision from the resolved one
     * down to one, newest first, each with the payload of exactly the version or transition it records.
     * A journal that is not complete fails the read as a data-contract error instead of being returned
     * with a gap, as does an entry of a subject this read does not know.
     */
    SnapshotRead<Journal> journal(UUID groupId, RevisionBound bound);

    /**
     * The entries of the journal at the bound that record versions of the expense key, newest first,
     * restricted in the database. Revisions need not be consecutive, and the removal's entry is
     * included once recorded. Empty if the key has no entry at or before the bound: unknown in this
     * group or created after the bound.
     */
    SnapshotRead<Journal> expenseHistory(UUID groupId, UUID key, RevisionBound bound);

    /** The same restricted journal projection for a Settlement key, including its removal. */
    SnapshotRead<Journal> settlementHistory(UUID groupId, UUID key, RevisionBound bound);
}
