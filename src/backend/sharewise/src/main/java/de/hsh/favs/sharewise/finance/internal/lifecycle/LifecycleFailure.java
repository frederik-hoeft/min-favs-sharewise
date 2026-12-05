package de.hsh.favs.sharewise.finance.internal.lifecycle;

import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.Objects;

/**
 * Expected outcomes that reject a lifecycle transition without any effect, in the order in which they
 * are evaluated. All outcomes after {@link InvalidInput} depend on state read under the root lock.
 */
public sealed interface LifecycleFailure {

    /** The admitted evidence does not establish administration of the group. */
    record NotAdmitted(GroupAuthorizationFailure cause) implements LifecycleFailure {
        public NotAdmitted {
            Objects.requireNonNull(cause, "cause");
        }
    }

    /** The target state or the expected group head is invalid. */
    record InvalidInput(ValidationErrors errors) implements LifecycleFailure {
        public InvalidInput {
            Objects.requireNonNull(errors, "errors");
        }
    }

    /** Finance has no activated root for the group yet. */
    record GroupNotReady() implements LifecycleFailure { }

    /** The caller is not yet known to Finance in this group. */
    record ActorNotReady() implements LifecycleFailure { }

    /** The caller was removed from the group. */
    record ActorInactive() implements LifecycleFailure { }

    /** The group is archived; no lifecycle transition is possible any more. */
    record GroupArchived() implements LifecycleFailure { }

    /** The requested transition is not available from the current state. */
    record InvalidTransition() implements LifecycleFailure { }

    /** The group head changed since the revision the caller reviewed. */
    record GroupRevisionConflict() implements LifecycleFailure { }
}
