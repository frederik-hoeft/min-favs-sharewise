package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.testsupport.groups.GroupAttestationTestKeys;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Route inventory guard (P4.5 FA-01, D4): every Finance route of the running application, found
 * through Spring's handler mappings rather than a hand-written list, answers a caller with a valid
 * bearer but without Group membership evidence with the standard {@code 401 attestation_required}
 * challenge for the group in its path, and leaves the committed Finance state unchanged. A new
 * Finance route that reads or writes before admission therefore fails this test, whoever adds it.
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
    private static final UUID ALICE = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be501");
    private static final UUID BOB = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be502");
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
        try (IntegrationTestContext fixture = IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
                GroupAttestationTestKeys.settings(), ShareWiseApplication.class,
                ProductionEntityScanConfiguration.class, TestAccessTokenConfiguration.class);
             HttpClient client = HttpClient.newHttpClient()) {
            int port = ((ServletWebServerApplicationContext) fixture.context()).getWebServer().getPort();
            URI base = URI.create("http://127.0.0.1:" + port);
            GroupTestFixture.provision(fixture, ALICE, BOB);
            UUID group = GroupTestFixture.seedGroup(fixture, "Trip", ALICE);
            GroupTestFixture.addMember(fixture, group, BOB, GroupRole.MEMBER);
            FinanceTestFixture.seedRoot(fixture, group, FinancialGroupState.OPEN, 0);
            FinanceTestFixture.seedActor(fixture, new FinancialActor(group, ALICE, MembershipState.ACTIVE, 1));
            FinanceTestFixture.seedActor(fixture, new FinancialActor(group, BOB, MembershipState.ACTIVE, 1));

            Set<String> routes = financeRoutes(fixture.context().getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class));
            assertEquals(new TreeSet<>(KNOWN_ROUTES), routes, "Finance routes changed: review them against matrix D1");

            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(fixture);
            for (String route : routes) {
                String method = route.substring(0, route.indexOf(' '));
                String path = concrete(route.substring(route.indexOf(' ') + 1), group);
                HttpResponse<String> response = send(client, base, method, path);
                String body = response.body();
                assertEquals(401, response.statusCode(), () -> route + " -> " + body);
                assertEquals("attestation_required", JsonPath.read(body, "$.code"), route);
                assertEquals("group-membership", JsonPath.read(body, "$.authorization.requirementId"), route);
                assertEquals(Map.of("authority", "groups", "kind", "membership", "scope", group.toString()),
                    JsonPath.read(body, "$.authorization.credential"), route);
                assertEquals("path_affine", JsonPath.read(body, "$.authorization.cache.policy"), route);
                assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElse(null), route);
                String cacheControl = response.headers().firstValue("Cache-Control").orElse("");
                assertTrue(cacheControl.contains("no-store"), () -> route + " Cache-Control: " + cacheControl);
            }
            assertEquals(before, FinanceTestFixture.committedState(fixture), "A challenged request had an effect");
        }
    }

    /** "METHOD pattern" for every handler method below the Finance prefix; GET where a mapping allows any method. */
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
                if (methods.isEmpty()) {
                    routes.add("GET " + pattern);
                }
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

    private static HttpResponse<String> send(HttpClient client, URI base, String method, String path)
            throws Exception {
        boolean withBody = Set.of("POST", "PUT", "PATCH").contains(method);
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(20))
            .header("Authorization", TestAccessTokens.bearer(BOB))
            .method(method, withBody ? HttpRequest.BodyPublishers.ofString("{}") : HttpRequest.BodyPublishers.noBody());
        if (withBody) {
            request.header("Content-Type", "application/json");
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
