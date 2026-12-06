package de.hsh.favs.sharewise.finance.internal.group;

import java.util.UUID;

/**
 * Shared group-local serialization boundary for Finance mutations. Every method requires
 * an active caller-owned transaction segment. Locks survive the method call and are
 * released by physical transaction completion; the returned snapshot carries no lock handle.
 *
 * <p>Failures propagate through Spring's repository exception translation: the adapter's
 * {@code IllegalArgumentException} or {@code IllegalStateException}, such as a rejected or failed
 * activation, reaches callers as {@code org.springframework.dao.InvalidDataAccessApiUsageException}
 * with the original as its cause, and SQL errors, including lock failures, as other
 * {@code DataAccessException} subtypes. Null arguments fail with an untranslated
 * {@code NullPointerException}.
 */
public interface FinancialGroupStore {

    /**
     * Ensure a root exists (creating it as provisioning if absent) and lock it without changing an existing root.
     * Reserved for operations processing trusted Group-originated facts; the caller establishes trust.
     * Neither activation nor actor creation nor revision advancement is implied.
     * Unexpected persistence failures propagate to the transaction owner.
     */
    FinancialGroup ensureAndLock(UUID groupId);

    /**
     * Lock an existing root without creating one. Absence means no Finance row was found
     * or locked, not that the upstream Group does not exist. The result provides the shared
     * readiness check; the caller owns authorization and operation-specific lifecycle policy.
     */
    FinancialGroupLookup lockExisting(UUID groupId);

    /**
     * Transition a locked provisioning root to open, leaving its revision and creation timestamp
     * unchanged, and return the resulting snapshot. The caller must hold the root's lock from this
     * store in the active segment, which the store does not verify; a non-provisioning snapshot is
     * rejected, and a stored root that is no longer provisioning fails rather than being reported
     * as an outcome.
     */
    FinancialGroup activate(FinancialGroup locked);

    /**
     * Advance a locked, initialized root by one financial revision and return its pending snapshot.
     * The caller must hold the root lock and supply the current snapshot from this segment. The
     * store rejects provisioning and mismatched snapshots; it does not verify lock ownership or
     * decide operation-specific lifecycle eligibility. Exhaustion throws rather than wrapping.
     * The caller must allocate once and commit the business change and journal entry together
     * with this increment, or roll back the entire segment. This method never commits or provisions.
     */
    FinancialGroup advanceRevision(FinancialGroup locked);

    /**
     * Change the materialized lifecycle state of a locked root that was just advanced for this
     * transition, leaving its revision unchanged, and return the resulting snapshot. The caller must
     * hold the root lock and append the matching lifecycle journal entry at the same revision in the
     * same segment; the store does not verify lock ownership and decides no business transition.
     * Provisioning as source or target and an unchanged state are rejected; a stored root that no
     * longer matches the snapshot fails rather than being reported as an outcome. Never commits.
     */
    FinancialGroup transition(FinancialGroup advanced, FinancialGroupState newState);
}
