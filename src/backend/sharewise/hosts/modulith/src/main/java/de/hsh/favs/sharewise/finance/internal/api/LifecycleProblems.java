package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * Maps typed lifecycle failures to problem responses; authorization and readiness come from
 * {@link FinanceProblems}. Every text is fixed and describes no group state beyond the outcome.
 */
final class LifecycleProblems {

    private LifecycleProblems() {
    }

    static ResponseEntity<ProblemDetail> response(LifecycleFailure failure) {
        return switch (failure) {
            case LifecycleFailure.NotAdmitted(GroupAuthorizationFailure cause) -> FinanceProblems.notAdmitted(cause);
            case LifecycleFailure.InvalidInput(ValidationErrors errors) -> throw RequestValidationException.from(errors);
            case LifecycleFailure.AdministratorRevoked() -> FinanceProblems.administratorRequired();
            case LifecycleFailure.AuthorityUnavailable() -> FinanceProblems.authorityUnavailable();
            case LifecycleFailure.GroupNotReady() -> FinanceProblems.groupNotReady();
            case LifecycleFailure.ActorNotReady() -> FinanceProblems.actorNotReady();
            case LifecycleFailure.ActorInactive() -> FinanceProblems.actorInactive();
            case LifecycleFailure.GroupArchived() -> FinanceProblems.groupArchived();
            case LifecycleFailure.InvalidTransition() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_invalid_transition", "Invalid Transition",
                "This transition is not available in the current financial state.");
            case LifecycleFailure.GroupRevisionConflict() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_group_revision_conflict", "Group Revision Conflict",
                "The finances of this group have changed since you last reviewed them.");
            case LifecycleFailure.GroupUnsettled() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_group_unsettled", "Group Unsettled",
                "The finances of this group cannot be archived while balances remain unsettled.");
        };
    }
}
