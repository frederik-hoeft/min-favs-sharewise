package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialRequirement;
import de.hsh.favs.sharewise.shared.infra.web.AttestationAffinityPolicy;
import de.hsh.favs.sharewise.shared.infra.web.AttestationChallenge;
import de.hsh.favs.sharewise.shared.infra.web.FieldErrorDetail;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/** Statuses and codes of the REST contract (API-06) for every typed failure. */
class ExpenseProblemsTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-4000-8000-000000000001");

    @Test
    void stateDependentFailuresUseTheContractStatusAndCodeOnly() {
        assertProblem(new MonetaryFailure.GroupNotReady(), HttpStatus.CONFLICT, "finance_group_not_ready");
        assertProblem(new MonetaryFailure.GroupNotOpen(), HttpStatus.CONFLICT, "finance_group_not_open");
        assertProblem(new MonetaryFailure.ActorNotReady(), HttpStatus.CONFLICT, "finance_actor_not_ready");
        assertProblem(new MonetaryFailure.ActorInactive(), HttpStatus.CONFLICT, "finance_actor_inactive");
        assertProblem(new MonetaryFailure.ExpenseNotFound(), HttpStatus.NOT_FOUND, "finance_expense_not_found");
        assertProblem(new MonetaryFailure.PayerRequired(), HttpStatus.FORBIDDEN, "finance_payer_required");
        assertProblem(new MonetaryFailure.ExpenseVersionConflict(), HttpStatus.CONFLICT, "finance_expense_version_conflict");
    }

    @Test
    void invalidInputKeepsEveryFieldErrorInOrder() {
        RequestValidationException rejected = assertThrows(RequestValidationException.class,
            () -> MonetaryProblems.response(new MonetaryFailure.InvalidInput(new ValidationErrors(List.of(
                new ValidationError("name", "required", "Enter an expense name."),
                new ValidationError("allocations[1].amountMinor", "out_of_range", "Enter a smaller amount."))))));
        assertEquals(List.of(new FieldErrorDetail("name", "required", "Enter an expense name."),
            new FieldErrorDetail("allocations[1].amountMinor", "out_of_range", "Enter a smaller amount.")),
            rejected.fieldErrors());
    }

    @Test
    void missingEvidenceIsTheStandardChallengeWithAStableRequirementAndPathAffinity() {
        CredentialRequirement requirement = new CredentialRequirement("groups", "membership", GROUP.toString());
        ResponseEntity<ProblemDetail> response = MonetaryProblems.response(new MonetaryFailure.NotAdmitted(
            new GroupAuthorizationFailure.AttestationRequired(requirement)));
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("Bearer", response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals(Map.of("code", "attestation_required", "authorization", new AttestationChallenge(
            "group-membership", requirement, AttestationAffinityPolicy.pathAffine())), properties(response));
    }

    @Test
    void unauthenticatedCallersAreAskedToAuthenticateAndAnUnexpectedRoleDenialIsADefect() {
        ResponseEntity<ProblemDetail> response = MonetaryProblems.response(new MonetaryFailure.NotAdmitted(
            new GroupAuthorizationFailure.Unauthenticated()));
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("Bearer", response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
        assertEquals(Map.of("code", "authentication_required"), properties(response));
        assertThrows(IllegalStateException.class, () -> MonetaryProblems.response(new MonetaryFailure.NotAdmitted(
            new GroupAuthorizationFailure.InsufficientPermissions(GROUP))));
    }

    private static void assertProblem(MonetaryFailure failure, HttpStatus status, String code) {
        ResponseEntity<ProblemDetail> response = MonetaryProblems.response(failure);
        assertEquals(status, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals(Set.of("code"), properties(response).keySet());
        assertEquals(code, properties(response).get("code"));
        assertEquals(status.value(), response.getBody().getStatus());
    }

    private static Map<String, Object> properties(ResponseEntity<ProblemDetail> response) {
        ProblemDetail problem = response.getBody();
        assertNotNull(problem);
        assertNotNull(problem.getProperties());
        return problem.getProperties();
    }
}
