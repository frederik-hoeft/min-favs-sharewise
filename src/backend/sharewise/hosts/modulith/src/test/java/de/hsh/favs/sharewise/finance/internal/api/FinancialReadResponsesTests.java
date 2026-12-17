package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadFailure;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialRequirement;
import de.hsh.favs.sharewise.shared.infra.web.FieldErrorDetail;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/** Statuses and codes of the read failure table, and the challenge shared with the mutation routes (D8). */
class FinancialReadResponsesTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final FinancialView<String> VIEW = new FinancialView<>(new FinancialSnapshot(GROUP,
        new FinancialRevision(1), FinancialGroupState.OPEN), "projection");

    @Test
    void stateDependentFailuresUseTheContractStatusAndCodeOnly() {
        assertProblem(FinancialReadResponses.failure(new FinancialReadFailure.GroupNotReady()), HttpStatus.CONFLICT,
            "finance_group_not_ready");
        assertProblem(FinancialReadResponses.failure(new FinancialReadFailure.RevisionAboveHead()),
            HttpStatus.BAD_REQUEST, "finance_invalid_revision");
        assertProblem(FinancialReadResponses.failure(new FinancialReadFailure.ExpenseNotFound()), HttpStatus.NOT_FOUND,
            "finance_expense_not_found");
        // A bound above the head is answered exactly like a malformed one.
        assertEquals(FinancialReadResponses.rejected(new FinancialReadRequests.Rejection.InvalidRevision()),
            FinancialReadResponses.failure(new FinancialReadFailure.RevisionAboveHead()));
    }

    @Test
    void readsAndMutationsAnswerSharedFailuresIdentically() {
        CredentialRequirement requirement = new CredentialRequirement("groups", "membership", GROUP.toString());
        for (GroupAuthorizationFailure cause : List.of(new GroupAuthorizationFailure.AttestationRequired(requirement),
                new GroupAuthorizationFailure.Unauthenticated())) {
            assertEquals(MonetaryProblems.response(new MonetaryFailure.NotAdmitted(cause)),
                FinancialReadResponses.failure(new FinancialReadFailure.NotAdmitted(cause)));
        }
        assertEquals(MonetaryProblems.response(new MonetaryFailure.GroupNotReady()),
            FinancialReadResponses.failure(new FinancialReadFailure.GroupNotReady()));
        assertEquals(MonetaryProblems.response(new MonetaryFailure.ExpenseNotFound()),
            FinancialReadResponses.failure(new FinancialReadFailure.ExpenseNotFound()));
        assertEquals(HttpStatus.FORBIDDEN, FinancialReadResponses.failure(
            new FinancialReadFailure.NotAdmitted(new GroupAuthorizationFailure.InsufficientPermissions(GROUP)))
            .getStatusCode());
    }

    @Test
    void invalidIdentifiersBecomeTheSharedValidationFailureWithEveryField() {
        RequestValidationException rejected = assertThrows(RequestValidationException.class,
            () -> FinancialReadResponses.rejected(new FinancialReadRequests.Rejection.InvalidIdentifiers(
                new ValidationErrors(List.of(new ValidationError("groupId", "invalid", "Expected a canonical UUID."),
                    new ValidationError("expenseKey", "invalid", "Expected a canonical UUID."))))));
        assertEquals(List.of(new FieldErrorDetail("groupId", "invalid", "Expected a canonical UUID."),
            new FieldErrorDetail("expenseKey", "invalid", "Expected a canonical UUID.")), rejected.fieldErrors());
    }

    @Test
    void aSuccessIsItsNonCacheableBodyAndARejectedRequestNeverRunsTheOperation() {
        ResponseEntity<?> success = FinancialReadResponses.answer(Result.ok(GROUP), group -> Result.ok(VIEW),
            view -> view.projection().length());
        assertEquals(HttpStatus.OK, success.getStatusCode());
        assertEquals("no-store", success.getHeaders().getCacheControl());
        assertEquals(10, success.getBody());

        ResponseEntity<?> rejected = FinancialReadResponses.<UUID, String>answer(
            Result.err(new FinancialReadRequests.Rejection.InvalidRevision()), group -> {
                throw new AssertionError("The operation must not run");
            }, view -> view);
        assertEquals(HttpStatus.BAD_REQUEST, rejected.getStatusCode());
    }

    private static void assertProblem(ResponseEntity<ProblemDetail> response, HttpStatus status, String code) {
        assertEquals(status, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        ProblemDetail problem = response.getBody();
        assertNotNull(problem);
        assertNotNull(problem.getProperties());
        assertEquals(Set.of("code"), problem.getProperties().keySet());
        assertEquals(code, problem.getProperties().get("code"));
        assertEquals(status.value(), problem.getStatus());
    }
}
