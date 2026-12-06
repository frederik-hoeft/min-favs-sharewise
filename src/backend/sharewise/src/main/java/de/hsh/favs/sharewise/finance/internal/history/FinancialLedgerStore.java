package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared in-segment persistence of the immutable financial history: the only writer of expense
 * versions, allocations, Settlement versions and journal entries. Every method requires an active caller-owned
 * transaction segment and participates in it. The store never starts, commits, nests or retries a
 * segment and never advances a financial revision; the caller locks the root, decides business
 * admission, allocates exactly one revision with
 * {@link de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore#advanceRevision} and
 * owns the transaction outcome. Confirmed rollback leaves no version, allocation, journal
 * entry or revision increment from the attempt. A failed commit may have an uncertain outcome;
 * an exception alone does not establish rollback or permit revision reuse.
 *
 * <p>Failures propagate through Spring's repository exception translation: the adapter's
 * {@code IllegalArgumentException} or {@code IllegalStateException} reaches callers as
 * {@code org.springframework.dao.InvalidDataAccessApiUsageException} with the original as its
 * cause, and SQL errors, such as a payer, participant or actor that is not an actor of the group,
 * as other {@code DataAccessException} subtypes. Null arguments fail with an untranslated
 * {@code NullPointerException}. All of these are programming or consistency errors for the
 * transaction owner, never expected business outcomes: a mutation checks its business rules
 * before it appends.
 */
public interface FinancialLedgerStore {

    /**
     * The version with the greatest revision for this group and key, with all its shares and its
     * deletion flag, or empty if the key has no version in this group. A deleted version is returned
     * as such, never replaced by an earlier live one. Call it after locking the root, so no other
     * mutation of the group can append in between. One statement projects the version and its shares;
     * the ledger store takes no row locks.
     */
    Optional<ExpenseVersion> latestExpenseVersion(UUID groupId, UUID key);

    /** Latest complete Settlement version, including a tombstone; same lock and statement contract. */
    Optional<SettlementVersion> latestSettlementVersion(UUID groupId, UUID key);

    /**
     * Append one change at the revision just allocated for it, together with its single journal entry
     * recorded for {@code actorId}. {@code advanced} must be the snapshot returned by
     * {@code advanceRevision} in this segment; the change's group and revision must match it, and the
     * stored root must still be at that revision. This checks coordinate consistency, not snapshot
     * provenance: the caller owns the root lock and exactly-once allocation in this segment.
     * The journal primary key rejects an occupied group revision across all subjects.
     *
     * <p>For an {@link ExpenseChange}, one call persists the complete version, all its shares and
     * the journal entry, or fails. For a {@link SettlementChange}, it persists the complete Settlement
     * version and journal entry. For a {@link LifecycleChange}, it persists only the {@code group}
     * journal entry; {@code advanced} must be the snapshot returned by
     * {@link de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore#transition}, and the stored
     * root must already be in the recorded state at that revision.
     * For monetary changes the store also enforces the key lifecycle under the caller's root
     * lock: {@code CREATE} requires that the key has no version yet, while {@code UPDATE} and
     * {@code DELETE} require that its latest version is live and older. A violated precondition throws
     * {@code IllegalArgumentException} (mismatched snapshot or root revision) or {@code IllegalStateException} (key
     * lifecycle) before anything is written; a database failure after a partial write leaves the
     * segment for the caller to roll back.
     */
    void append(FinancialGroup advanced, UUID actorId, FinancialChange change);
}
