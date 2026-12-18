package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Route inventory guard (P4.5 FA-01, D4): every Finance route of the running application, found
 * through Spring's handler mappings rather than a hand-written list, answers a caller with a valid
 * bearer but without Group membership evidence with the standard {@code 401 attestation_required}
 * challenge for the group in its path, executes no statement on the Finance schema (so it neither
 * reads protected data nor takes a lock) and leaves the committed Finance state unchanged. A new
 * Finance route that reads or writes before admission therefore fails this test, whoever adds it.
 * An admitted read afterwards proves that the statement log observes request threads.
 *
 * <p>The caller is a real member with an active Finance actor, so the challenge is caused only by the
 * missing evidence. Admission must precede every Finance lookup and every effect; purely syntactic
 * request checks may come first, so requests carry valid identifiers, no optional parameters and an
 * empty JSON object as body where the route accepts one. Routes therefore validate required inputs
 * after admission instead of through framework-level required headers, parameters or {@code @Valid}.
 */
@Tag("e2e")
class FinanceRouteAuthorizationE2E {

    private static final String FINANCE_PREFIX = "/api/finance/";
    /**
     * Every Finance route, each reviewed against the authorization matrix (specification D1). The
     * inventory must match exactly: a new route fails this test until it is added here, so its row
     * in the matrix is decided in review, while the loop below already proves its challenge.
     */
    private static final Set<String> KNOWN_ROUTES = Set.of(
        "GET /api/finance/v1/groups/{groupId}/actors",
        "GET /api/finance/v1/groups/{groupId}/balances",
        "GET /api/finance/v1/groups/{groupId}/history",
        "GET /api/finance/v1/groups/{groupId}/expenses",
        "POST /api/finance/v1/groups/{groupId}/expenses",
        "GET /api/finance/v1/groups/{groupId}/expenses/{expenseKey}",
        "PUT /api/finance/v1/groups/{groupId}/expenses/{expenseKey}",
        "DELETE /api/finance/v1/groups/{groupId}/expenses/{expenseKey}",
        "GET /api/finance/v1/groups/{groupId}/expenses/{expenseKey}/history",
        "GET /api/finance/v1/groups/{groupId}/settlements",
        "POST /api/finance/v1/groups/{groupId}/settlements",
        "GET /api/finance/v1/groups/{groupId}/settlements/{settlementKey}",
        "PUT /api/finance/v1/groups/{groupId}/settlements/{settlementKey}",
        "DELETE /api/finance/v1/groups/{groupId}/settlements/{settlementKey}",
        "GET /api/finance/v1/groups/{groupId}/settlements/{settlementKey}/history",
        "POST /api/finance/v1/groups/{groupId}/transitions");

    @Test
    void everyFinanceRouteChallengesForMembershipEvidenceBeforeAnyEffect() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            Set<String> routes = financeRoutes(server.fixture().context().getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class));
            assertEquals(new TreeSet<>(KNOWN_ROUTES), routes, "Finance routes changed: review them against matrix D1");

            FinanceTestFixture.CommittedState before = server.committed();
            for (String route : routes) {
                String method = route.substring(0, route.indexOf(' '));
                String path = concrete(route.substring(route.indexOf(' ') + 1), group);
                server.statements().clear();
                HttpResponse<String> response = server.send(method, path, BOB,
                    Set.of("POST", "PUT", "PATCH").contains(method) ? "{}" : null, null);
                List<String> statements = server.statements().statementsOn("finance");
                String body = response.body();
                assertEquals(401, response.statusCode(), () -> route + " -> " + body);
                assertEquals(List.of(), statements, () -> route + " touched Finance before admission");
                assertEquals("attestation_required", JsonPath.read(body, "$.code"), route);
                assertEquals("group-membership", JsonPath.read(body, "$.authorization.requirementId"), route);
                assertEquals(Map.of("authority", "groups", "kind", "membership", "scope", group.toString()),
                    JsonPath.read(body, "$.authorization.credential"), route);
                assertEquals("path_affine", JsonPath.read(body, "$.authorization.cache.policy"), route);
                assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElse(null), route);
                String cacheControl = response.headers().firstValue("Cache-Control").orElse("");
                assertTrue(cacheControl.contains("no-store"), () -> route + " Cache-Control: " + cacheControl);
            }
            assertEquals(before, server.committed(), "A challenged request had an effect");

            // Positive control: the same caller, admitted, does reach Finance, so the log is active.
            String evidence = server.acquire(BOB, group);
            server.statements().clear();
            HttpResponse<String> admitted = server.get("/api/finance/v1/groups/" + group + "/actors", BOB, evidence);
            assertEquals(200, admitted.statusCode(), admitted.body());
            assertFalse(server.statements().statementsOn("finance").isEmpty(), "The statement log observes admitted requests");
        });
    }

    /**
     * "METHOD pattern" for every handler method below the Finance prefix. A mapping without declared
     * methods accepts every method, so it fails the guard instead of being inventoried as one method.
     */
    private static Set<String> financeRoutes(RequestMappingHandlerMapping mappings) {
        Set<String> routes = new TreeSet<>();
        for (RequestMappingInfo mapping : mappings.getHandlerMethods().keySet()) {
            Set<RequestMethod> methods = mapping.getMethodsCondition().getMethods();
            for (String pattern : mapping.getPatternValues()) {
                if (!pattern.startsWith(FINANCE_PREFIX)) {
                    continue;
                }
                assertTrue(pattern.matches(".*\\{groupId(:[^}]*)?}.*"), () -> "Finance route outside a group path: "
                    + pattern + "; add it to an explicit, reviewed exemption here instead of weakening the guard");
                assertFalse(methods.isEmpty(), () -> "Finance route without declared HTTP methods: " + pattern
                    + "; declare them explicitly (@GetMapping, @PostMapping, ...)");
                methods.forEach(method -> routes.add(method.name() + " " + pattern));
            }
        }
        assertFalse(routes.isEmpty(), "No Finance routes found");
        return routes;
    }

    /** The group in the path; a fresh identifier for every other path variable. */
    private static String concrete(String pattern, UUID group) {
        return pattern.replaceAll("\\{groupId(:[^}]*)?}", group.toString())
            .replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
    }
}
