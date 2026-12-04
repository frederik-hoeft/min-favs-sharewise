package de.hsh.favs.sharewise.finance.internal.query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Revision-aware reads of a Finance group's committed state. Every method requires an active
 * caller-owned transaction segment and participates in it; it never starts, commits or nests one.
 *
 * <p>Each call executes exactly one SQL statement, which reads the root, resolves the revision and
 * the lifecycle at it, and projects the requested facts. The response therefore describes one
 * committed snapshot even under {@code READ COMMITTED}, where separate statements could observe
 * different commits. Reads take no row lock and do not wait for writers holding the root lock. The
 * projection is resolved only for a ready root and a bound within its head; the caller decides the
 * outcome from the returned {@link SnapshotRead}, after it has admitted the caller.
 *
 * <p>Failures propagate through Spring's repository exception translation as
 * {@code DataAccessException} subtypes; a stored value that violates the Finance data contract
 * reaches callers as {@code InvalidDataAccessApiUsageException} with the original as its cause.
 * Null arguments fail with an untranslated {@code NullPointerException}. None of them is an expected
 * business outcome.
 */
public interface FinancialReadStore {

    /**
     * Every retained actor of the group, active or removed, with its current state, in canonical
     * lowercase UUID order, at the group's current revision. Actor state is never versioned by a
     * financial revision, so this read takes no bound.
     */
    SnapshotRead<List<ActorReference>> currentActors(UUID groupId);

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

    /** Effective Settlements at the bound, selected by the same rule as Expenses, with exact provenance. */
    SnapshotRead<SettlementList> settlements(UUID groupId, RevisionBound bound, UUID callerId);

    /** The effective report for the key at the bound, or empty; includes parties, author and caller actors. */
    SnapshotRead<Optional<SettlementDetail>> settlement(UUID groupId, UUID key, RevisionBound bound, UUID callerId);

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
