package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.ExpenseFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialRequirement;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.AttestationAffinityPolicy;
import de.hsh.favs.sharewise.shared.infra.web.AttestationChallenge;
import de.hsh.favs.sharewise.shared.infra.web.AttestationProblems;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * Maps typed expense failures to problem responses. Every text is fixed: no response repeats request
 * values or describes the group, its members or the expense.
 */
final class ExpenseProblems {

    /** Identifies the membership requirement within each route; the frontend caches evidence by it. */
    static final String MEMBERSHIP_REQUIREMENT = "group-membership";

    private ExpenseProblems() {
    }

    /**
     * The problem response for a failure. Invalid input becomes the shared request validation failure
     * instead, which the global handler renders with field errors.
     */
    static ResponseEntity<ProblemDetail> response(ExpenseFailure failure) {
        return switch (failure) {
            case ExpenseFailure.NotAdmitted(GroupAuthorizationFailure cause) -> notAdmitted(cause);
            case ExpenseFailure.InvalidInput(ValidationErrors errors) -> throw RequestValidationException.from(errors);
            case ExpenseFailure.GroupNotReady() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_group_not_ready",
                "Group Not Ready", "The finances of this group are not ready yet.");
            case ExpenseFailure.GroupNotOpen() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_group_not_open",
                "Group Not Open", "The finances of this group are not open for changes.");
            case ExpenseFailure.ActorNotReady() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_actor_not_ready",
                "Actor Not Ready", "You or a participant are not known to the finances of this group yet.");
            case ExpenseFailure.ActorInactive() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_actor_inactive",
                "Actor Inactive", "You or a participant are no longer active in this group.");
            case ExpenseFailure.ExpenseNotFound() -> ApiProblems.response(HttpStatus.NOT_FOUND,
                "finance_expense_not_found", "Expense Not Found", "This expense is not available in the group.");
            case ExpenseFailure.PayerRequired() -> ApiProblems.response(HttpStatus.FORBIDDEN, "finance_payer_required",
                "Payer Required", "Only the payer can change this expense.");
            case ExpenseFailure.VersionConflict() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_expense_version_conflict", "Expense Version Conflict",
                "The expense has changed since you last read it.");
        };
    }

    private static ResponseEntity<ProblemDetail> notAdmitted(GroupAuthorizationFailure cause) {
        return switch (cause) {
            // The group ID is part of the path, so evidence for one path fits every request to it.
            case GroupAuthorizationFailure.AttestationRequired(CredentialRequirement requirement) ->
                AttestationProblems.required(new AttestationChallenge(MEMBERSHIP_REQUIREMENT, requirement,
                    AttestationAffinityPolicy.pathAffine()), "Group membership evidence is required.");
            case GroupAuthorizationFailure.Unauthenticated() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ApiProblems.of(HttpStatus.UNAUTHORIZED, "authentication_required",
                    "Authentication Required", "Authentication is required."));
            // Every role may change expenses, so membership evidence can never be insufficient.
            case GroupAuthorizationFailure.InsufficientPermissions(UUID ignored) ->
                throw new IllegalStateException("Expense operations require no specific group role");
        };
    }
}
