package de.hsh.favs.sharewise.groups.api.v1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

class GroupProblemsTests {
    @Test
    void authoritativeDenialAndOutageRemainDistinctTerminalHttpFailures() {
        assertProblem(new GroupFailure.IdentityIneligible(), HttpStatus.FORBIDDEN, "group_identity_ineligible");
        assertProblem(new GroupFailure.IdentityUnavailable(), HttpStatus.SERVICE_UNAVAILABLE, "group_identity_unavailable");
    }

    private static void assertProblem(GroupFailure failure, HttpStatus status, String code) {
        ResponseEntity<ProblemDetail> response = GroupProblems.response(failure);
        assertEquals(status, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        ProblemDetail problem = response.getBody();
        assertNotNull(problem);
        assertEquals(status.value(), problem.getStatus());
        assertNotNull(problem.getProperties());
        assertEquals(code, problem.getProperties().get("code"));
    }
}
