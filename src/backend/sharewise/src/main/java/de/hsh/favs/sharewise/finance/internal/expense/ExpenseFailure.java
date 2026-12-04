package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.Objects;

/**
 * Expected outcomes that reject an expense operation without any effect, in the order in which they
 * are evaluated. All outcomes after {@link InvalidInput} depend on state read under the group's root
 * lock and are reported to admitted callers only.
 */
public sealed interface ExpenseFailure {

    /** The admitted evidence does not establish membership in the group. */
    record NotAdmitted(GroupAuthorizationFailure cause) implements ExpenseFailure {
        public NotAdmitted {
            Objects.requireNonNull(cause, "cause");
        }
    }

    /** Field values or the expected revision are invalid. */
    record InvalidInput(ValidationErrors errors) implements ExpenseFailure {
        public InvalidInput {
            Objects.requireNonNull(errors, "errors");
        }
    }

    /** Finance has no activated root for the group yet. */
    record GroupNotReady() implements ExpenseFailure { }

    /** The group is closed or archived. */
    record GroupNotOpen() implements ExpenseFailure { }

    /** The caller, or a participant that must be active, is not yet known to Finance in this group. */
    record ActorNotReady() implements ExpenseFailure { }

    /** The caller, or a participant that must be active, was removed from the group. */
    record ActorInactive() implements ExpenseFailure { }

    /** The group has no such expense, or it was removed. */
    record ExpenseNotFound() implements ExpenseFailure { }

    /** The caller is not the payer of the expense. */
    record PayerRequired() implements ExpenseFailure { }

    /** The expense changed since the version the caller expected. */
    record VersionConflict() implements ExpenseFailure { }
}
