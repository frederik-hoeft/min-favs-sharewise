package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialRequirement;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.AttestationAffinityPolicy;
import de.hsh.favs.sharewise.shared.infra.web.AttestationChallenge;
import de.hsh.favs.sharewise.shared.infra.web.AttestationProblems;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * The problem responses that the mutation and read routes share: the membership challenge and the
 * failures both report. Defining them once keeps the challenge's requirement ID and caching policy,
 * and each code with its text, identical across all Finance routes. Every text is fixed: no response
 * repeats request values or describes the group, its members or the expense.
 */
final class FinanceProblems {

    /** Identifies the membership requirement within each route; the frontend caches evidence by it. */
    static final String MEMBERSHIP_REQUIREMENT = "group-membership";

    private FinanceProblems() {
    }

    /** The answer to a caller whom the group's membership evidence does not admit. */
    static ResponseEntity<ProblemDetail> notAdmitted(GroupAuthorizationFailure cause) {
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
            // Every role may read and change expenses, so membership evidence can never be insufficient.
            case GroupAuthorizationFailure.InsufficientPermissions(UUID ignored) ->
                throw new IllegalStateException("Finance operations require no specific group role");
        };
    }

    /** The group has no activated Finance root yet. */
    static ResponseEntity<ProblemDetail> groupNotReady() {
        return ApiProblems.response(HttpStatus.CONFLICT, "finance_group_not_ready", "Group Not Ready",
            "The finances of this group are not ready yet.");
    }

    /** The expense is not available in the group, at the requested revision for a read. */
    static ResponseEntity<ProblemDetail> expenseNotFound() {
        return ApiProblems.response(HttpStatus.NOT_FOUND, "finance_expense_not_found", "Expense Not Found",
            "This expense is not available in the group.");
    }
    /** The Settlement is not available in the group at the relevant coordinate. */
    static ResponseEntity<ProblemDetail> settlementNotFound() {
        return ApiProblems.response(HttpStatus.NOT_FOUND, "finance_settlement_not_found", "Settlement Not Found",
            "This settlement is not available in the group.");
    }
}
