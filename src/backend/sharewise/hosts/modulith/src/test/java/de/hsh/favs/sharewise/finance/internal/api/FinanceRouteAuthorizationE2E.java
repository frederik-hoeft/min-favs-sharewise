package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol;
import de.hsh.favs.sharewise.finance.internal.events.GroupFactBodies;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.AttestationTransport;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokens;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Policy inventory of the Finance API (P4.5 FA-01, D4; P93C-T12 to T14). Every Finance route of the
 * running application, found through Spring's handler mappings, has exactly one reviewed admission
 * policy, and its effective {@code @ApiAccess} is that policy's declaration. A new Finance route
 * fails this test until its policy is decided here.
 *
 * <p>Each policy's routes are then called with real credentials the policy must refuse, using
 * requests that are otherwise valid, so that only admission can reject them. No refused request may
 * execute a statement on the Finance schema (it neither reads protected data nor takes a lock) or
 * change committed Finance state. An admitted request per policy proves that the statement log
 * observes request threads.
 */
@Tag("e2e")
class FinanceRouteAuthorizationE2E {

    private static final String FINANCE_PREFIX = "/api/finance/";

    /** An {@code @ApiAccess} declaration as a comparable value. */
    private record Declaration(ApiAccess.Mode value, String policy, List<ApiAccess.Mode> also, List<String> principals,
            String audience) {

        static Declaration of(ApiAccess access) {
            return new Declaration(access.value(), access.policy(), List.of(access.also()),
                List.of(access.principals()), access.audience());
        }
    }

    private enum Policy {
        /** Direct IAM users; the operation then demands Group membership evidence. */
        GROUP_MEMBER(new Declaration(ApiAccess.Mode.AUTHENTICATED_IAM, "", List.of(), List.of(), "")),
        /** The Messaging Gateway's Service Principal alone. */
        PROJECTION(new Declaration(ApiAccess.Mode.SERVICE, "", List.of(), List.of("finance-messaging-gateway"),
            "urn:sharewise:api:finance"));

        private final Declaration declaration;

        Policy(Declaration declaration) {
            this.declaration = declaration;
        }
    }

    private static final String EXPENSE = """
        {"name":"Dinner","description":null,"totalAmountMinor":1000,"participantIds":["%s"],\
        "splitStrategy":"equal"%s}""";
    private static final String REVISION = ",\"expectedRevision\":\"0000000000000001\"";

    /** Every Finance route, each reviewed against the authorization matrix. The inventory must match exactly. */
    private static final Map<String, Policy> ROUTES = Map.ofEntries(
        Map.entry("GET /api/finance/v1/groups/{groupId}/actors", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/balances", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/history", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/expenses", Policy.GROUP_MEMBER),
        Map.entry("POST /api/finance/v1/groups/{groupId}/expenses", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/expenses/{expenseKey}", Policy.GROUP_MEMBER),
        Map.entry("PUT /api/finance/v1/groups/{groupId}/expenses/{expenseKey}", Policy.GROUP_MEMBER),
        Map.entry("DELETE /api/finance/v1/groups/{groupId}/expenses/{expenseKey}", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/expenses/{expenseKey}/history", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/settlements", Policy.GROUP_MEMBER),
        Map.entry("POST /api/finance/v1/groups/{groupId}/settlements", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/settlements/{settlementKey}", Policy.GROUP_MEMBER),
        Map.entry("PUT /api/finance/v1/groups/{groupId}/settlements/{settlementKey}", Policy.GROUP_MEMBER),
        Map.entry("DELETE /api/finance/v1/groups/{groupId}/settlements/{settlementKey}", Policy.GROUP_MEMBER),
        Map.entry("GET /api/finance/v1/groups/{groupId}/settlements/{settlementKey}/history", Policy.GROUP_MEMBER),
        Map.entry("POST /api/finance/v1/groups/{groupId}/transitions", Policy.GROUP_MEMBER),
        Map.entry("POST /api/finance/v1/groups/{groupId}/internal/events/group-created", Policy.PROJECTION),
        Map.entry("POST /api/finance/v1/groups/{groupId}/internal/events/member-added", Policy.PROJECTION),
        Map.entry("POST /api/finance/v1/groups/{groupId}/internal/events/member-removed", Policy.PROJECTION));

    /** Status and problem code of a refusal. */
    private record Refusal(int status, String code) {
    }

    private static final Refusal UNAUTHENTICATED = new Refusal(401, "authentication_required");
    private static final Refusal INVALID = new Refusal(401, "invalid_credential");
    private static final Refusal DENIED = new Refusal(403, "access_denied");

    private record Caller(Map<String, String> headers, Refusal refusal) {
    }

    @Test
    void everyFinanceRouteDeclaresItsReviewedPolicy() throws Exception {
        withServer(server -> {
            Map<String, Declaration> expected = new TreeMap<>();
            ROUTES.forEach((route, policy) -> expected.put(route, policy.declaration));

            assertEquals(expected, financeRoutes(server.fixture().context().getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class)), "Finance routes changed: review their admission policy");
        });
    }

    /**
     * The caller is a real member with an active Finance actor, so the challenge is caused only by the
     * missing evidence, and it precedes every Finance lookup.
     */
    @Test
    void groupMemberRoutesChallengeForMembershipEvidenceBeforeAnyEffect() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            FinanceTestFixture.CommittedState before = server.committed();
            for (String route : routes(Policy.GROUP_MEMBER)) {
                HttpResponse<String> response = refused(server, route, group,
                    new Caller(Map.of("Authorization", TestAccessTokens.bearer(BOB)),
                        new Refusal(401, "attestation_required")), "without evidence");
                String body = response.body();
                assertEquals("group-membership", JsonPath.read(body, "$.authorization.requirementId"), route);
                assertEquals(Map.of("authority", "groups", "kind", "membership", "scope", group.toString()),
                    JsonPath.read(body, "$.authorization.credential"), route);
                assertEquals("path_affine", JsonPath.read(body, "$.authorization.cache.policy"), route);
                assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElse(null), route);
            }
            assertEquals(before, server.committed(), "A challenged request had an effect");

            // Positive control: the same caller, admitted, does reach Finance.
            String evidence = server.acquire(BOB, group);
            server.statements().clear();
            HttpResponse<String> admitted = server.get("/api/finance/v1/groups/" + group + "/actors", BOB, evidence);
            assertEquals(200, admitted.statusCode(), admitted.body());
            assertFalse(server.statements().statementsOn("finance").isEmpty(), "The statement log observes admitted requests");
        });
    }

    /** P93C-T14: the gateway gains no access to user routes, alone or on behalf of a member. */
    @Test
    void groupMemberRoutesRefuseTheMessagingGatewayBeforeAnyEffect() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String gateway = service(TestServiceTokens.messagingGateway(), FinanceProjectionProtocol.AUDIENCE);
            assertEveryRouteRefuses(server, Policy.GROUP_MEMBER, group, Map.of(
                "gateway", new Caller(Map.of("Authorization", gateway), DENIED),
                "gateway delegated by a member", new Caller(Map.of("Authorization", gateway,
                    DelegatedAuthorizationTransport.HEADER, TestAccessTokens.bearer(BOB)), DENIED)));
        });
    }

    /** P93C-T13: only the gateway's own, valid credential for the Finance audience opens these routes. */
    @Test
    void projectionRoutesRefuseEveryOtherCallerBeforeAnyEffect() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            ServiceIdentity gateway = TestServiceTokens.messagingGateway();
            String finance = FinanceProjectionProtocol.AUDIENCE;
            Map<String, Caller> callers = new LinkedHashMap<>();
            callers.put("anonymous", new Caller(Map.of(), UNAUTHENTICATED));
            callers.put("malformed credential", new Caller(Map.of("Authorization", "Bearer broken"), INVALID));
            callers.put("member with evidence", new Caller(Map.of("Authorization", TestAccessTokens.bearer(BOB),
                AttestationTransport.HEADER, server.acquire(BOB, group)), DENIED));
            callers.put("gateway delegated by a member", new Caller(Map.of("Authorization", service(gateway, finance),
                DelegatedAuthorizationTransport.HEADER, TestAccessTokens.bearer(BOB)), DENIED));
            callers.put("Finance deployment",
                new Caller(Map.of("Authorization", service(TestServiceTokens.finance(), finance)), DENIED));
            callers.put("Groups deployment",
                new Caller(Map.of("Authorization", service(TestServiceTokens.groups(), finance)), DENIED));
            callers.put("gateway for the Groups API", new Caller(Map.of("Authorization",
                service(gateway, GroupMembershipVerificationProtocol.AUDIENCE)), DENIED));
            callers.put("gateway for the IAM API", new Caller(Map.of("Authorization",
                service(gateway, IamIdentityVerificationProtocol.AUDIENCE)), DENIED));
            callers.put("expired gateway", new Caller(Map.of("Authorization",
                "Bearer " + TestServiceTokens.expiredToken(gateway, finance)), INVALID));
            callers.put("untrusted gateway", new Caller(Map.of("Authorization",
                "Bearer " + TestServiceTokens.untrustedToken(gateway, finance)), INVALID));
            assertEveryRouteRefuses(server, Policy.PROJECTION, group, callers);

            // Positive control: the same requests, admitted, do reach Finance.
            for (String route : routes(Policy.PROJECTION)) {
                server.statements().clear();
                HttpResponse<String> admitted =
                    send(server, route, group, Map.of("Authorization", service(gateway, finance)));
                assertEquals(200, admitted.statusCode(), () -> route + " -> " + admitted.body());
                assertFalse(server.statements().statementsOn("finance").isEmpty(), route);
            }
        });
    }

    private static void assertEveryRouteRefuses(FinanceHttpFixture.Server server, Policy policy, UUID group,
            Map<String, Caller> callers) throws Exception {
        FinanceTestFixture.CommittedState before = server.committed();
        for (String route : routes(policy)) {
            for (Map.Entry<String, Caller> caller : callers.entrySet()) {
                refused(server, route, group, caller.getValue(), caller.getKey());
            }
        }
        assertEquals(before, server.committed(), "A refused request had an effect");
    }

    private static HttpResponse<String> refused(FinanceHttpFixture.Server server, String route, UUID group,
            Caller caller, String description) throws Exception {
        String scenario = route + " by " + description;
        server.statements().clear();
        HttpResponse<String> response = send(server, route, group, caller.headers());
        List<String> statements = server.statements().statementsOn("finance");
        assertEquals(caller.refusal().status(), response.statusCode(), () -> scenario + " -> " + response.body());
        assertEquals(caller.refusal().code(), JsonPath.read(response.body(), "$.code"), scenario);
        assertEquals(List.of(), statements, () -> scenario + " touched Finance before admission");
        String cacheControl = response.headers().firstValue("Cache-Control").orElse("");
        assertTrue(cacheControl.contains("no-store"), () -> scenario + " Cache-Control: " + cacheControl);
        return response;
    }

    private static String service(ServiceIdentity identity, String audience) {
        return TestServiceTokens.bearer(identity, audience);
    }

    private static List<String> routes(Policy policy) {
        return ROUTES.entrySet().stream().filter(route -> route.getValue() == policy).map(Map.Entry::getKey)
            .sorted().toList();
    }

    /** A request to the route that is valid apart from its credentials. */
    private static HttpResponse<String> send(FinanceHttpFixture.Server server, String route, UUID group,
            Map<String, String> headers) throws Exception {
        String method = route.substring(0, route.indexOf(' '));
        String pattern = route.substring(route.indexOf(' ') + 1);
        String path = pattern.replace("{groupId}", group.toString())
            .replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
        String query = method.equals("DELETE") ? "?expectedRevision=0000000000000001" : "";
        return server.send(method, path + query, headers, body(method, pattern, group));
    }

    private static String body(String method, String pattern, UUID group) {
        if (method.equals("GET") || method.equals("DELETE")) {
            return null;
        }
        String resource = pattern.substring(pattern.indexOf("{groupId}/") + "{groupId}/".length());
        return switch (resource) {
            case "expenses" -> EXPENSE.formatted(BOB, "");
            case "expenses/{expenseKey}" -> EXPENSE.formatted(BOB, REVISION);
            case "settlements" ->
                "{\"senderId\":\"%s\",\"recipientId\":\"%s\",\"amountMinor\":50}".formatted(ALICE, BOB);
            case "settlements/{settlementKey}" -> "{\"amountMinor\":75" + REVISION + "}";
            case "transitions" -> "{\"newState\":\"closed\",\"expectedRevision\":\"0000000000000000\"}";
            case "internal/events/group-created" -> GroupFactBodies.created(UUID.randomUUID(), group);
            case "internal/events/member-added", "internal/events/member-removed" ->
                GroupFactBodies.membership(UUID.randomUUID(), group, BOB, 9);
            default -> throw new AssertionError("Add a valid request body for " + method + " " + pattern);
        };
    }

    /**
     * "METHOD pattern" and effective admission of every handler method below the Finance prefix. A
     * mapping without declared methods accepts every method, so it fails the guard instead of being
     * inventoried as one method.
     */
    private static Map<String, Declaration> financeRoutes(RequestMappingHandlerMapping mappings) {
        Map<String, Declaration> routes = new TreeMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> mapping : mappings.getHandlerMethods().entrySet()) {
            Set<RequestMethod> methods = mapping.getKey().getMethodsCondition().getMethods();
            for (String pattern : mapping.getKey().getPatternValues()) {
                if (!pattern.startsWith(FINANCE_PREFIX)) {
                    continue;
                }
                assertTrue(pattern.matches(".*\\{groupId(:[^}]*)?}.*"), () -> "Finance route outside a group path: "
                    + pattern + "; add it to an explicit, reviewed exemption here instead of weakening the guard");
                assertFalse(methods.isEmpty(), () -> "Finance route without declared HTTP methods: " + pattern
                    + "; declare them explicitly (@GetMapping, @PostMapping, ...)");
                Declaration declaration = declaration(mapping.getValue());
                methods.forEach(method -> routes.put(method.name() + " " + pattern, declaration));
            }
        }
        assertFalse(routes.isEmpty(), "No Finance routes found");
        return routes;
    }

    /** The method's declaration replaces the controller's, as in route admission. */
    private static Declaration declaration(HandlerMethod handler) {
        ApiAccess access = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), ApiAccess.class);
        if (access == null) {
            access = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), ApiAccess.class);
        }
        assertNotNull(access, () -> "Missing @ApiAccess: " + handler);
        return Declaration.of(access);
    }
}
