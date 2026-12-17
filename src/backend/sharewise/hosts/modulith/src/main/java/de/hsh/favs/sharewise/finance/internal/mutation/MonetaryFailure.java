package de.hsh.favs.sharewise.finance.internal.mutation;

import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.Objects;

/**
 * Expected outcomes that reject a monetary operation without any effect, in the order in which they
 * are evaluated. All outcomes after {@link InvalidInput} depend on state read under the group's root
 * lock and are reported to admitted callers only.
 */
public sealed interface MonetaryFailure {

    /** The admitted evidence does not establish membership in the group. */
    record NotAdmitted(GroupAuthorizationFailure cause) implements MonetaryFailure {
        public NotAdmitted {
            Objects.requireNonNull(cause, "cause");
        }
    }

    /** Field values or the expected revision are invalid. */
    record InvalidInput(ValidationErrors errors) implements MonetaryFailure {
        public InvalidInput {
            Objects.requireNonNull(errors, "errors");
        }
    }

    /** Finance has no activated root for the group yet. */
    record GroupNotReady() implements MonetaryFailure { }

    /** The group is closed or archived. */
    record GroupNotOpen() implements MonetaryFailure { }

    /** The caller, or a participant that must be active, is not yet known to Finance in this group. */
    record ActorNotReady() implements MonetaryFailure { }

    /** The caller, or a participant that must be active, was removed from the group. */
    record ActorInactive() implements MonetaryFailure { }

    /** The group has no such expense, or it was removed. */
    record ExpenseNotFound() implements MonetaryFailure { }

    /** The caller is not the payer of the expense. */
    record PayerRequired() implements MonetaryFailure { }

    /** The expense changed since the version the caller expected. */
    record ExpenseVersionConflict() implements MonetaryFailure { }
    /** A Settlement cannot change in the terminal group lifecycle state. */
    record GroupArchived() implements MonetaryFailure { }

    /** The group has no such Settlement, or it was removed. */
    record SettlementNotFound() implements MonetaryFailure { }

    /** The caller is neither the sender nor the recipient. */
    record SettlementPartyRequired() implements MonetaryFailure { }

    /** The Settlement changed since the version the caller expected. */
    record SettlementVersionConflict() implements MonetaryFailure { }
}
