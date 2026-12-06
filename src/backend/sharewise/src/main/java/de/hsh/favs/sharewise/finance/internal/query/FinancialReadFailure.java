package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import java.util.Objects;

/**
 * Expected outcomes that answer a Finance read without a projection, in the order in which they are
 * evaluated. Every outcome after {@link NotAdmitted} is decided from the single read statement and is
 * reported to admitted callers only, so a caller without evidence learns nothing about the group.
 */
public sealed interface FinancialReadFailure {

    /** The admitted evidence does not establish membership in the group. */
    record NotAdmitted(GroupAuthorizationFailure cause) implements FinancialReadFailure {
        public NotAdmitted {
            Objects.requireNonNull(cause, "cause");
        }
    }

    /** Finance has no activated root for the group yet. */
    record GroupNotReady() implements FinancialReadFailure { }

    /** The requested maximum revision lies above the group's current revision. */
    record RevisionAboveHead() implements FinancialReadFailure { }

    /**
     * The expense has no effective version at the resolved revision (detail), or no journal entry at
     * or before it (history): unknown in the group, created later, or, for the detail, removed.
     */
    record ExpenseNotFound() implements FinancialReadFailure { }
    /** No effective Settlement at the bound, or no entry in its restricted history. */
    record SettlementNotFound() implements FinancialReadFailure { }
}
