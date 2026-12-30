package de.hsh.favs.sharewise.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.ApiCustomAccessPolicy;
import de.hsh.favs.sharewise.identity.internal.web.IamBearerIngressFilter;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.health.ReadinessIndicator;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Verifies the primary credential path through normal Boot component scanning, MVC and filter registration.
 * Database auto-configuration is excluded so this remains an offline Unit-suite component test.
 */
@ComponentTest
@SpringBootTest(classes = {ShareWiseApplication.class, FullApplicationIamIngressTests.Fixture.class}, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
class FullApplicationIamIngressTests {

    private static final Instant NOW = TestAccessTokens.NOW;
    private static final Clock CLOCK = TestAccessTokens.CLOCK;
    private static final UUID ALICE = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID SESSION = UUID.fromString("12345678-1234-4123-8123-1234567890ac");
    private static final JwtCredentialProfile PROFILE = TestAccessTokens.PROFILE;

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext context;
    @Autowired FilterChainProxy securityFilterChain;
    @Autowired RequestMappingHandlerMapping handlerMappings;
    // This Unit-suite context excludes DataSource auto-configuration. Isolate the
    // real readiness probe so this test verifies HTTP security, not database wiring.
    @MockitoBean(name = "dataSourceReadinessIndicator", enforceOverride = true)
    ReadinessIndicator dataSourceReadinessIndicator;

    @Test
    void bootRegistersOneOrderedSecurityProxyWithoutDuplicatingBearerVerification() {
        assertEquals(1, context.getBeansOfType(FilterChainProxy.class).size());
        assertSame(securityFilterChain, context.getBean("springSecurityFilterChain", FilterChainProxy.class));
        assertEquals(1, context.getBeansOfType(DelegatingFilterProxyRegistrationBean.class).size());
        // The ingress filter is owned by the API chain, never registered as a servlet Filter bean.
        assertTrue(context.getBeansOfType(IamBearerIngressFilter.class).isEmpty());

        List<SecurityFilterChain> chains = securityFilterChain.getFilterChains();
        assertEquals(2, chains.size());
        MockHttpServletRequest apiRoot = new MockHttpServletRequest("GET", "/api");
        MockHttpServletRequest apiChild = new MockHttpServletRequest("GET", "/api/__test/identity/optional");
        MockHttpServletRequest outside = new MockHttpServletRequest("GET", "/public");
        assertTrue(chains.get(0).matches(apiRoot));
        assertTrue(chains.get(0).matches(apiChild));
        assertFalse(chains.get(0).matches(outside));
        assertTrue(chains.get(1).matches(outside));

        List<Filter> apiFilters = chains.get(0).getFilters();
        assertEquals(1, apiFilters.stream().filter(IamBearerIngressFilter.class::isInstance).count());
        assertTrue(apiFilters.stream().anyMatch(AuthorizationFilter.class::isInstance));
        int ingressPosition = indexOf(apiFilters, IamBearerIngressFilter.class);
        int authorizationPosition = indexOf(apiFilters, AuthorizationFilter.class);
        assertTrue(ingressPosition < authorizationPosition);
        assertEquals(0, chains.get(1).getFilters().stream()
            .filter(IamBearerIngressFilter.class::isInstance).count());
    }

    @Test
    void distributedAuthorizationFixtureIsNotRegisteredInOrdinaryBootContext() throws Exception {
        assertFalse(handlerMappings.getHandlerMethods().keySet().stream()
            .flatMap(mapping -> mapping.getPatternValues().stream())
            .anyMatch(path -> path.startsWith("/api/__test/distributed-authorization")));
        mvc.perform(post("/api/__test/distributed-authorization/transfer/{source}", ALICE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token()))
            .andExpect(status().isNotFound());
    }

    @Test
    void everyProductionApiControllerDeclaresItsAdmissionContract() {
        for (Map.Entry<RequestMappingInfo, HandlerMethod> mapping : handlerMappings.getHandlerMethods().entrySet()) {
            HandlerMethod handler = mapping.getValue();
            // Synthetic handlers are tested separately below; real application
            // controllers in any bounded context must never be unclassified.
            if (handler.getBeanType().getName().contains("Tests$")) {
                continue;
            }
            if (mapping.getKey().getPatternValues().stream().noneMatch(path -> path.startsWith("/api/"))) {
                continue;
            }
            ApiAccess declaration = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), ApiAccess.class);
            if (declaration == null) {
                declaration = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), ApiAccess.class);
            }
            assertNotNull(declaration, () -> "Missing @ApiAccess: " + handler);
            if (declaration.value() == ApiAccess.Mode.CUSTOM) {
                assertFalse(declaration.policy().isBlank());
            } else {
                assertTrue(declaration.policy().isBlank());
            }
            if (isIamIdentityVerification(mapping.getKey())) {
                assertEquals(ApiAccess.Mode.AUTHENTICATED_IAM, declaration.value(),
                    () -> "IAM identity verification must remain a direct-user capability: " + handler);
                assertEquals(List.of(ApiAccess.Mode.DELEGATED), List.of(declaration.also()),
                    () -> "IAM identity verification admits only Groups delegation: " + handler);
                assertEquals(List.of("groups"), List.of(declaration.principals()),
                    () -> "IAM identity verification admits only the Groups principal: " + handler);
                assertEquals(IamIdentityVerificationProtocol.AUDIENCE, declaration.audience(),
                    () -> "IAM identity verification requires the IAM audience: " + handler);
                continue;
            }
            if (isGroupMembershipVerification(mapping.getKey())) {
                assertEquals(ApiAccess.Mode.AUTHENTICATED_IAM, declaration.value(),
                    () -> "Group membership verification must remain a direct-user capability: " + handler);
                assertEquals(List.of(ApiAccess.Mode.DELEGATED), List.of(declaration.also()),
                    () -> "Group membership verification admits only Finance delegation: " + handler);
                assertEquals(List.of("finance"), List.of(declaration.principals()),
                    () -> "Group membership verification admits only the Finance principal: " + handler);
                assertEquals(GroupMembershipVerificationProtocol.AUDIENCE, declaration.audience(),
                    () -> "Group membership verification requires the Groups audience: " + handler);
                continue;
            }
            if (isFinanceProjection(mapping.getKey())) {
                assertEquals(ApiAccess.Mode.SERVICE, declaration.value(),
                    () -> "Finance projection ingress is a service-only capability: " + handler);
                assertEquals(0, declaration.also().length,
                    () -> "Finance projection ingress admits no user, direct or delegated: " + handler);
                assertEquals(List.of("finance-messaging-gateway"), List.of(declaration.principals()),
                    () -> "Finance projection ingress admits only the Messaging Gateway: " + handler);
                assertEquals("urn:sharewise:api:finance", declaration.audience(),
                    () -> "Finance projection ingress requires the Finance audience: " + handler);
                continue;
            }
            assertEquals(0, declaration.also().length,
                () -> "Production handler must not enable extra caller modes: " + handler);
            assertEquals(0, declaration.principals().length,
                () -> "Production handler must not declare service principals: " + handler);
            assertTrue(declaration.audience().isBlank(),
                () -> "Production handler must not declare a service audience: " + handler);
            assertTrue(
                declaration.value() == ApiAccess.Mode.AUTHENTICATED_IAM
                    || declaration.value() == ApiAccess.Mode.ANONYMOUS
                    || declaration.value() == ApiAccess.Mode.CUSTOM,
                () -> "Production handler has a non-user admission mode: " + handler);
        }
    }

    @Test
    void explicitlyDeclaredRouteAdmissionDeniesUnclassifiedHandlersAndEnforcesCustomPolicy() throws Exception {
        String bearer = "Bearer " + token();
        // An explicitly anonymous wildcard must not override the exact
        // protected/unclassified MVC mappings, irrespective of map iteration order.
        mvc.perform(get("/api/__test/identity/arbitrary-other-route"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.wildcard").value("true"));
        // A new controller cannot make an endpoint public by omitting @ApiAccess.
        mvc.perform(get("/api/__test/identity/unclassified"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/__test/identity/unclassified")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
        mvc.perform(get("/api/__test/identity/custom"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/__test/identity/custom")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/identity/custom")
                .header(HttpHeaders.AUTHORIZATION, bearer).header("X-Allowed-Test", "yes"))
            .andExpect(status().isOk());
    }

    @Test
    void applicationApiChainProtectsOtherContextsWithoutSeparateMiddlewareOrCookieCsrf() throws Exception {
        String credential = "Bearer " + token();
        String endpoint = "/api/groups/v1/__test/identity";
        // Group-owned HTTP surfaces inherit IAM bearer verification from the one API chain.
        mvc.perform(get(endpoint).header(HttpHeaders.AUTHORIZATION, credential))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()));
        mvc.perform(get(endpoint))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(endpoint).cookie(new Cookie(
                    "__Host-sharewise-refresh", "opaque-refresh-credential")))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("authentication_required"));
        mvc.perform(get(endpoint).header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
        // Cookie CSRF/Origin requirements apply to IAM auth mutations, not bearer-only Group POSTs.
        mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, credential))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()));
        mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
    }

    private static int indexOf(List<Filter> filters, Class<? extends Filter> type) {
        for (int index = 0; index < filters.size(); index++) {
            if (type.isInstance(filters.get(index))) {
                return index;
            }
        }
        return -1;
    }

    @Test
    void healthAndNonApiEndpointsDoNotRequireTrustedBearerEvidence() throws Exception {
        // Health bypasses bearer validation even when a malformed bearer is supplied.
        when(dataSourceReadinessIndicator.isReady()).thenReturn(true);
        mvc.perform(get("/api/system/v1/health").header(HttpHeaders.AUTHORIZATION, "Bearer malformed"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"));
        // Non-API routes are not intercepted by IAM's verifier; they retain their MVC status.
        mvc.perform(get("/__test/non-api").header(HttpHeaders.AUTHORIZATION, "Bearer malformed"))
            .andExpect(status().isNotFound());
    }

    @Test
    void bootRegisteredHttpSecurityBindsAuthenticatedAndAnonymousOperations() throws Exception {
        mvc.perform(get("/api/__test/identity/protected")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()));

        mvc.perform(get("/api/__test/identity/optional"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value("anonymous"));

        mvc.perform(get("/api/__test/identity/protected"))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
    }

    @Test
    void apiRootIsCoveredAndHttpBearerRejectsOtherwiseValidOversizedTokens() throws Exception {
        // /api is matched by the enclosing /api/** security chain, not only /api/ descendants.
        mvc.perform(get("/api").header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));

        JwtCredentialProfile largeProfile = new JwtCredentialProfile(PROFILE.name(), PROFILE.issuer(),
            PROFILE.tokenType(), PROFILE.audiences(), PROFILE.kind(), PROFILE.trustedPrimaryProfiles(),
            PROFILE.maximumLifetime(), PROFILE.clockSkew(), 16_384);
        JwtCredentialCodec largeCodec = TestAccessTokens.codec(largeProfile, CLOCK);
        String largeToken = largeCodec.sign(new JwtIssueRequest(ALICE, SESSION.toString(), "large-token",
            NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.plusSeconds(180),
            Optional.empty(), Map.of("padding", "x".repeat(6300))));
        assertTrue(largeToken.length() > 8192);
        assertTrue(largeToken.length() < 16_384);
        mvc.perform(get("/api/__test/identity/optional")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + largeToken))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
    }

    @Test
    void bootRegisteredHttpSecurityRejectsMalformedAndWrongProfileBearersBeforeDispatch() throws Exception {
        mvc.perform(get("/api/__test/identity/optional")
                .header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));

        mvc.perform(get("/api/__test/identity/optional")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token() + "invalid"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));

        mvc.perform(get("/api/__test/identity/optional")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken()))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));

        mvc.perform(get("/api/__test/identity/optional")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongProfileToken()))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
    }

    private String token() {
        return TestAccessTokens.accessToken(ALICE, SESSION.toString());
    }

    private String expiredToken() {
        return TestAccessTokens.expiredAccessToken(ALICE);
    }

    private String wrongProfileToken() {
        return TestAccessTokens.wrongProfileAccessToken(ALICE);
    }

    @TestComponent
    @RestController
    static final class ProbeController {
        private final OperationIngressDispatcher ingress;

        ProbeController(OperationIngressDispatcher ingress) {
            this.ingress = ingress;
        }

        @ApiAccess(ApiAccess.Mode.ANONYMOUS)
        @GetMapping("/api/__test/identity/{*rest}")
        Map<String, String> permissiveWildcardMustNotShadowExactRoutes() {
            return Map.of("wildcard", "true");
        }

        @ApiAccess
        @GetMapping("/api/__test/identity/protected")
        Map<String, String> protectedIdentity() {
            return ingress.dispatch(IdentityContext.class,
                identity -> Map.of("userId", identity.requireUserId().toString()));
        }

        @GetMapping("/api/__test/identity/unclassified")
        Map<String, String> unclassified() {
            return Map.of("shouldNeverBeReachable", "true");
        }

        @ApiAccess(value = ApiAccess.Mode.CUSTOM, policy = "test-header")
        @GetMapping("/api/__test/identity/custom")
        Map<String, String> custom() {
            return Map.of("accepted", "true");
        }

        @ApiAccess(ApiAccess.Mode.ANONYMOUS)
        @GetMapping("/api/__test/identity/optional")
        Map<String, String> optionalIdentity() {
            return ingress.dispatch(IdentityContext.class,
                identity -> Map.of("userId", identity.userId().map(UUID::toString).orElse("anonymous")));
        }
    }

    private static boolean isIamIdentityVerification(RequestMappingInfo mapping) {
        return mapping.getPatternValues().equals(Set.of(IamIdentityVerificationProtocol.PATH))
            && mapping.getMethodsCondition().getMethods().equals(Set.of(RequestMethod.POST));
    }

    private static boolean isFinanceProjection(RequestMappingInfo mapping) {
        Set<String> routes = Set.of(FinanceProjectionProtocol.EVENTS + FinanceProjectionProtocol.GROUP_CREATED,
            FinanceProjectionProtocol.EVENTS + FinanceProjectionProtocol.MEMBER_ADDED,
            FinanceProjectionProtocol.EVENTS + FinanceProjectionProtocol.MEMBER_REMOVED);
        return mapping.getPatternValues().size() == 1 && routes.containsAll(mapping.getPatternValues())
            && mapping.getMethodsCondition().getMethods().equals(Set.of(RequestMethod.POST));
    }

    private static boolean isGroupMembershipVerification(RequestMappingInfo mapping) {
        return mapping.getPatternValues().equals(Set.of(GroupMembershipVerificationProtocol.PATH))
            && mapping.getMethodsCondition().getMethods().equals(Set.of(RequestMethod.POST));
    }

    @TestComponent
    @RestController
    static final class CrossContextProbeController {
        private final OperationIngressDispatcher ingress;

        CrossContextProbeController(OperationIngressDispatcher ingress) {
            this.ingress = ingress;
        }

        @ApiAccess
        @GetMapping("/api/groups/v1/__test/identity")
        Map<String, String> getIdentity() {
            return ingress.dispatch(IdentityContext.class,
                identity -> Map.of("userId", identity.requireUserId().toString()));
        }

        @ApiAccess
        @PostMapping("/api/groups/v1/__test/identity")
        Map<String, String> postIdentity() {
            return getIdentity();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(TestAccessTokenConfiguration.class)
    static class Fixture {
        @Bean
        ApiCustomAccessPolicy testHeaderPolicy() {
            return new ApiCustomAccessPolicy() {
                @Override public String name() { return "test-header"; }
                @Override public boolean allows(HttpServletRequest request) {
                    return "yes".equals(request.getHeader("X-Allowed-Test"));
                }
            };
        }
        @Bean
        CrossContextProbeController crossContextProbeController(OperationIngressDispatcher ingress) {
            return new CrossContextProbeController(ingress);
        }

        @Bean
        ProbeController probeController(OperationIngressDispatcher ingress) {
            return new ProbeController(ingress);
        }
    }
}
