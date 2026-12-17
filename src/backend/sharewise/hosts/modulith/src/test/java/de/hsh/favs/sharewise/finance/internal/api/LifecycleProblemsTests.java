package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/** Statuses and codes of the lifecycle REST contract (P5.3 D6, D7) for every state-dependent failure. */
class LifecycleProblemsTests {

    @Test
    void everyLockedOrAuthorityFailureUsesTheContractStatusAndCodeOnly() {
        assertProblem(new LifecycleFailure.NotAdmitted(new GroupAuthorizationFailure.InsufficientPermissions(
            UUID.randomUUID())), HttpStatus.FORBIDDEN, "finance_administrator_required");
        assertProblem(new LifecycleFailure.AdministratorRevoked(), HttpStatus.FORBIDDEN, "finance_administrator_required");
        assertProblem(new LifecycleFailure.AuthorityUnavailable(), HttpStatus.SERVICE_UNAVAILABLE,
            "finance_authority_unavailable");
        assertProblem(new LifecycleFailure.GroupNotReady(), HttpStatus.CONFLICT, "finance_group_not_ready");
        assertProblem(new LifecycleFailure.ActorNotReady(), HttpStatus.CONFLICT, "finance_actor_not_ready");
        assertProblem(new LifecycleFailure.ActorInactive(), HttpStatus.CONFLICT, "finance_actor_inactive");
        assertProblem(new LifecycleFailure.GroupArchived(), HttpStatus.CONFLICT, "finance_group_archived");
        assertProblem(new LifecycleFailure.GroupRevisionConflict(), HttpStatus.CONFLICT,
            "finance_group_revision_conflict");
        assertProblem(new LifecycleFailure.InvalidTransition(), HttpStatus.CONFLICT, "finance_invalid_transition");
        assertProblem(new LifecycleFailure.GroupUnsettled(), HttpStatus.CONFLICT, "finance_group_unsettled");
    }

    private static void assertProblem(LifecycleFailure failure, HttpStatus status, String code) {
        ResponseEntity<ProblemDetail> response = LifecycleProblems.response(failure);
        assertEquals(status, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        ProblemDetail problem = response.getBody();
        assertNotNull(problem);
        assertEquals(Map.of("code", code), problem.getProperties());
        assertEquals(status.value(), problem.getStatus());
    }
}
