package de.hsh.favs.sharewise.finance.internal.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.projection.ActivateFinancialGroup;
import de.hsh.favs.sharewise.finance.internal.projection.ActivationOutcome;
import de.hsh.favs.sharewise.finance.internal.projection.ApplyMembershipChange;
import de.hsh.favs.sharewise.finance.internal.projection.FinanceProjectionService;
import de.hsh.favs.sharewise.finance.internal.projection.MembershipOutcome;
import de.hsh.favs.sharewise.groups.events.GroupCreatedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.identity.events.wire.MalformedFactException;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokens;
import de.hsh.favs.sharewise.testsupport.messaging.GoldenFactVectors;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.core.exc.StreamReadException;

/**
 * The projection routes through the production MVC binding, JSON policy and problem handling with a
 * recorded projection operation: the exact command per route, the outcome mapping, and the inputs
 * that never reach an operation (P93C-T08). Admission and persistence are covered against
 * PostgreSQL by {@code GroupProjectionHttpE2E} and {@code FinanceRouteAuthorizationE2E}.
 */
@ComponentTest
@SpringBootTest(classes = {ShareWiseApplication.class, GroupProjectionControllerTests.Fixture.class}, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
class GroupProjectionControllerTests {

    private static final UUID EVENT = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID GROUP = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be410");
    private static final UUID USER = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    private static final UUID VECTOR_GROUP = UUID.fromString("0190a2b4-0000-7000-8000-00000000a001");

    @Autowired MockMvc mvc;
    @MockitoBean(name = "httpOperationIngressDispatcher", enforceOverride = true)
    OperationIngressDispatcher ingress;

    private final FinanceProjectionService projection = mock(FinanceProjectionService.class);

    @BeforeEach
    void dispatchToTheRecordedProjection() {
        when(ingress.dispatch(eq(FinanceProjectionService.class), any())).thenAnswer(invocation -> {
            Function<FinanceProjectionService, Object> action = invocation.getArgument(1);
            return action.apply(projection);
        });
    }

    @Test
    void creationActivatesTheGroupOnceAndReportsWhetherItWrote() throws Exception {
        ActivateFinancialGroup command = new ActivateFinancialGroup(GROUP);
        when(projection.activate(command)).thenReturn(ActivationOutcome.ACTIVATED, ActivationOutcome.UNCHANGED);

        assertSettled(deliver(FinanceProjectionProtocol.GROUP_CREATED, GroupFactBodies.created(EVENT, GROUP)), "COMMITTED");
        assertSettled(deliver(FinanceProjectionProtocol.GROUP_CREATED, GroupFactBodies.created(EVENT, GROUP)), "NO_OP");

        verify(projection, times(2)).activate(command);
        verify(ingress, times(2)).dispatch(eq(FinanceProjectionService.class), any());
        verifyNoMoreInteractions(projection);
    }

    @Test
    void eachMembershipRouteAppliesItsOwnStateAndMapsEveryOutcome() throws Exception {
        Map<String, MembershipState> states = Map.of(FinanceProjectionProtocol.MEMBER_ADDED, MembershipState.ACTIVE,
            FinanceProjectionProtocol.MEMBER_REMOVED, MembershipState.REMOVED);
        for (Map.Entry<String, MembershipState> route : states.entrySet()) {
            // The largest revision must survive decoding without loss.
            ApplyMembershipChange command =
                new ApplyMembershipChange(GROUP, USER, Long.MAX_VALUE, route.getValue());
            String body = GroupFactBodies.membership(EVENT, GROUP, USER, Long.MAX_VALUE);
            when(projection.applyMembershipChange(command)).thenReturn(
                MembershipOutcome.INSERTED, MembershipOutcome.SUPERSEDED, MembershipOutcome.UNCHANGED);

            assertSettled(deliver(route.getKey(), body), "COMMITTED");
            assertSettled(deliver(route.getKey(), body), "COMMITTED");
            assertSettled(deliver(route.getKey(), body), "NO_OP");
            verify(projection, times(3)).applyMembershipChange(command);
        }
        verifyNoMoreInteractions(projection);
    }

    @Test
    void everyInvalidMembershipFactIsAValidationFailureWithoutDispatch() throws Exception {
        for (Map.Entry<String, String> invalid : GroupFactBodies.invalidMemberships(GROUP, USER).entrySet()) {
            for (String route : List.of(FinanceProjectionProtocol.MEMBER_ADDED, FinanceProjectionProtocol.MEMBER_REMOVED)) {
                assertProblem(deliver(route, invalid.getValue()), 400, "validation_failed", invalid.getKey());
            }
        }
        verifyNoInteractions(ingress);
    }

    @Test
    void creationRequiresExactlyItsOwnFields() throws Exception {
        String valid = GroupFactBodies.created(EVENT, GROUP);
        Map<String, String> invalid = Map.of(
            "membership fields", GroupFactBodies.membership(EVENT, GROUP, USER, 1),
            "no fields", "{}",
            "missing occurredAt", valid.replaceFirst(",\"occurredAt\":\"[^\"]*\"", ""),
            "offset", valid.replace("Z\"", "+00:00\""),
            "another group", GroupFactBodies.created(EVENT, UUID.randomUUID()));
        for (Map.Entry<String, String> body : invalid.entrySet()) {
            assertProblem(deliver(FinanceProjectionProtocol.GROUP_CREATED, body.getValue()), 400,
                "validation_failed", body.getKey());
        }
        verifyNoInteractions(ingress);
    }

    /**
     * Runs the broker's Group vectors through these routes: each valid body dispatches the fact the
     * producer's codec decodes, and each body the codec rejects is a permanent error here too. Vectors
     * with an invalid envelope but a valid body do not apply, because HTTP carries no envelope. Both
     * membership routes take every rejected membership body, because the vectors reject only additions.
     * The other invalid forms of a body are covered by {@link GroupFactBodies#invalidMemberships}.
     */
    @Test
    void theRoutesAgreeWithTheBrokersGroupVectors() throws Exception {
        Map<String, String> routes = Map.of(
            GroupFactWire.GROUP_CREATED, FinanceProjectionProtocol.GROUP_CREATED,
            GroupFactWire.MEMBER_ADDED, FinanceProjectionProtocol.MEMBER_ADDED,
            GroupFactWire.MEMBER_REMOVED, FinanceProjectionProtocol.MEMBER_REMOVED);
        when(projection.activate(any())).thenReturn(ActivationOutcome.ACTIVATED);
        when(projection.applyMembershipChange(any())).thenReturn(MembershipOutcome.INSERTED);
        Set<String> accepted = new HashSet<>();
        Set<String> rejected = new HashSet<>();
        for (GoldenFactVectors.Vector vector : GoldenFactVectors.forOwner("groups")) {
            String route = routes.get(vector.type());
            if (route == null) {
                assertFalse(vector.valid(), () -> "no route for " + vector);
                continue;
            }
            clearInvocations(projection);
            if (vector.valid()) {
                MockHttpServletResponse response = send(GroupFactBodies.path(VECTOR_GROUP, route), vector.body());
                assertEquals(200, response.getStatus(), vector + " -> " + response.getContentAsString());
                verifyDispatched(GroupFactWire.decode(
                    new WireFact(vector.type(), vector.messageId(), vector.contentType(), vector.body())));
                accepted.add(route);
            } else if (codecRejectsBody(vector)) {
                List<String> targets = route.equals(FinanceProjectionProtocol.GROUP_CREATED) ? List.of(route)
                    : List.of(FinanceProjectionProtocol.MEMBER_ADDED, FinanceProjectionProtocol.MEMBER_REMOVED);
                for (String target : targets) {
                    assertProblem(send(GroupFactBodies.path(VECTOR_GROUP, target), vector.body()), 400,
                        "validation_failed", vector + " to " + target);
                    rejected.add(target);
                }
            }
            verifyNoMoreInteractions(projection);
        }
        assertEquals(Set.copyOf(routes.values()), accepted);
        assertEquals(Set.copyOf(routes.values()), rejected);
    }

    /** Whether the body alone is invalid, judged with an envelope that raises no objection. */
    private static boolean codecRejectsBody(GoldenFactVectors.Vector vector) {
        try {
            GroupFactWire.decode(new WireFact(vector.type(), null, MediaType.APPLICATION_JSON_VALUE, vector.body()));
            return false;
        } catch (MalformedFactException invalidBody) {
            return true;
        }
    }

    private void verifyDispatched(Record fact) {
        switch (fact) {
            case GroupCreatedV1 created -> verify(projection).activate(new ActivateFinancialGroup(created.groupId()));
            case GroupMemberAddedV1 added -> verify(projection).applyMembershipChange(new ApplyMembershipChange(
                added.groupId(), added.userId(), added.membershipRevision(), MembershipState.ACTIVE));
            case GroupMemberRemovedV1 removed -> verify(projection).applyMembershipChange(new ApplyMembershipChange(
                removed.groupId(), removed.userId(), removed.membershipRevision(), MembershipState.REMOVED));
            default -> throw new AssertionError("unexpected fact " + fact);
        }
    }

    @Test
    void invalidFieldsAreReportedByName() throws Exception {
        MockHttpServletResponse response = deliver(FinanceProjectionProtocol.MEMBER_ADDED, "{\"membershipRevision\":0}");

        assertEquals(List.of("eventId", "groupId", "userId", "membershipRevision", "occurredAt"),
            JsonPath.read(response.getContentAsString(), "$.fieldErrors[*].field"));
    }

    @Test
    void aNoncanonicalPathGroupIsRejectedEvenIfTheBodyNamesTheSameGroup() throws Exception {
        String upper = GROUP.toString().toUpperCase();
        String path = GroupFactBodies.path(GROUP, FinanceProjectionProtocol.GROUP_CREATED)
            .replace(GROUP.toString(), upper);

        assertProblem(send(path, GroupFactBodies.created(EVENT, GROUP)), 400, "validation_failed", path);
        verifyNoInteractions(ingress);
    }

    @Test
    void factsUpToTheLimitAreAcceptedAndLargerOnesRejected() throws Exception {
        when(projection.activate(any())).thenReturn(ActivationOutcome.ACTIVATED);
        String body = GroupFactBodies.created(EVENT, GROUP);

        assertSettled(deliver(FinanceProjectionProtocol.GROUP_CREATED,
            GroupFactBodies.padded(body, FinanceProjectionProtocol.MAX_FACT_BYTES)), "COMMITTED");
        assertProblem(deliver(FinanceProjectionProtocol.GROUP_CREATED,
            GroupFactBodies.padded(body, FinanceProjectionProtocol.MAX_FACT_BYTES + 1)), 400, "validation_failed",
            "oversized");
        verify(projection, times(1)).activate(any());
    }

    /**
     * A persistence failure never becomes a fact error, even if I/O or decoding of stored data caused
     * it: the gateway would discard a valid fact.
     */
    @Test
    void persistenceFailuresAreServerErrorsEvenIfCausedByIoOrDecoding() throws Exception {
        for (RuntimeException failure : List.of(new IllegalStateException("database unavailable"),
                new IllegalStateException(new IOException("connection reset")),
                new IllegalStateException(new StreamReadException(null, "unreadable column")))) {
            doThrow(failure).when(projection).applyMembershipChange(any());

            assertProblem(deliver(FinanceProjectionProtocol.MEMBER_ADDED,
                GroupFactBodies.membership(EVENT, GROUP, USER, 1)), 500, "internal_error", failure.toString());
        }
    }

    /** A sender that stalls is a transport failure, not evidence about the fact. */
    @Test
    void aBodyThatCannotBeReadKeepsTheCommonErrorCode() throws Exception {
        MockHttpServletResponse response = mvc.perform(new StalledTransfer(
                GroupFactBodies.path(GROUP, FinanceProjectionProtocol.MEMBER_ADDED))
            .header(HttpHeaders.AUTHORIZATION, gateway()).contentType(MediaType.APPLICATION_JSON))
            .andReturn().getResponse();

        assertProblem(response, 400, "malformed_request", "stalled transfer");
        verifyNoInteractions(ingress);
    }

    /** Negotiation must fail before the operation, not after it committed. */
    @Test
    void anUnacceptableResponseTypeIsRejectedBeforeDispatch() throws Exception {
        MockHttpServletResponse response = mvc.perform(
            post(GroupFactBodies.path(GROUP, FinanceProjectionProtocol.GROUP_CREATED))
                .header(HttpHeaders.AUTHORIZATION, gateway()).accept(MediaType.TEXT_PLAIN)
                .contentType(MediaType.APPLICATION_JSON).content(GroupFactBodies.created(EVENT, GROUP)))
            .andReturn().getResponse();

        assertEquals(406, response.getStatus(), response.getContentAsString());
        verifyNoInteractions(ingress);
    }

    @Test
    void anotherMediaTypeIsNotAFactError() throws Exception {
        MockHttpServletResponse response = mvc.perform(
            post(GroupFactBodies.path(GROUP, FinanceProjectionProtocol.GROUP_CREATED))
                .header(HttpHeaders.AUTHORIZATION, gateway()).contentType(MediaType.TEXT_PLAIN)
                .content(GroupFactBodies.created(EVENT, GROUP))).andReturn().getResponse();

        assertProblem(response, 415, "unsupported_media_type", "text/plain");
        verifyNoInteractions(ingress);
    }

    /** A request whose body times out after its first bytes. */
    private static final class StalledTransfer extends AbstractMockHttpServletRequestBuilder<StalledTransfer> {

        StalledTransfer(String path) {
            super(HttpMethod.POST);
            uri(path);
        }

        @Override
        protected MockHttpServletRequest createServletRequest(ServletContext context) {
            InputStream stalled = new SequenceInputStream(
                new ByteArrayInputStream("{\"eventId\":".getBytes(StandardCharsets.UTF_8)), new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new SocketTimeoutException("Read timed out");
                    }
                });
            return new MockHttpServletRequest(context) {
                @Override
                public ServletInputStream getInputStream() {
                    return new DelegatingServletInputStream(stalled);
                }
            };
        }
    }

    /** Keeps this class's context, and so its dispatcher mock, apart from classes running concurrently. */
    @TestConfiguration(proxyBeanMethods = false)
    @Import({TestAccessTokenConfiguration.class, TestServiceTokenConfiguration.class})
    static class Fixture {
    }

    private MockHttpServletResponse deliver(String route, String body) throws Exception {
        return send(GroupFactBodies.path(GROUP, route), body);
    }

    private MockHttpServletResponse send(String path, String body) throws Exception {
        return send(path, body.getBytes(StandardCharsets.UTF_8));
    }

    private MockHttpServletResponse send(String path, byte[] body) throws Exception {
        return mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, gateway())
            .accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn().getResponse();
    }

    private static String gateway() {
        return TestServiceTokens.bearer(TestServiceTokens.messagingGateway(), FinanceProjectionProtocol.AUDIENCE);
    }

    private static void assertSettled(MockHttpServletResponse response, String outcome) throws Exception {
        String body = response.getContentAsString();
        assertEquals(200, response.getStatus(), body);
        assertEquals("no-store", response.getHeader(HttpHeaders.CACHE_CONTROL));
        assertEquals(Map.of("eventId", EVENT.toString(), "groupId", GROUP.toString(), "outcome", outcome),
            JsonPath.read(body, "$"));
    }

    private static void assertProblem(MockHttpServletResponse response, int status, String code, String scenario)
            throws Exception {
        String body = response.getContentAsString();
        assertEquals(status, response.getStatus(), scenario + " -> " + body);
        assertEquals("application/problem+json", response.getContentType(), scenario);
        assertEquals(code, JsonPath.read(body, "$.code"), scenario);
    }
}
