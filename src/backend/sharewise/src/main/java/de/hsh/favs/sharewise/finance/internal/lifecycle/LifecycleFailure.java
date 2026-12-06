package de.hsh.favs.sharewise.finance.internal.lifecycle;

import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.Objects;

/**
 * Expected outcomes that reject a lifecycle transition without any effect, in the order in which they
 * are evaluated. Archival's {@link AdministratorRevoked} and {@link AuthorityUnavailable} come from
 * Group Management before the Finance segment; every later outcome depends on state read under the
 * root lock.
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

    /**
     * Archival only: Group Management's current state no longer makes the caller an administrator of
     * the group, although the admitted attestation still did.
     */
    record AdministratorRevoked() implements LifecycleFailure { }

    /** Archival only: Group Management could not confirm the caller's current authority. */
    record AuthorityUnavailable() implements LifecycleFailure { }

    /** Finance has no activated root for the group yet. */
    record GroupNotReady() implements LifecycleFailure { }

    /** The caller is not yet known to Finance in this group. */
    record ActorNotReady() implements LifecycleFailure { }

    /** The caller was removed from the group. */
    record ActorInactive() implements LifecycleFailure { }

    /** The group is archived; no lifecycle transition is possible any more. */
    record GroupArchived() implements LifecycleFailure { }

    /** The group head changed since the revision the caller reviewed. */
    record GroupRevisionConflict() implements LifecycleFailure { }

    /** The requested transition is not available from the current state. */
    record InvalidTransition() implements LifecycleFailure { }

    /** Archival only: at least one exact balance, possibly of a former member, is not zero. */
    record GroupUnsettled() implements LifecycleFailure { }
}
