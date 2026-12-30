package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol.GROUP_CREATED;
import static de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol.MAX_FACT_BYTES;
import static de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol.MEMBER_ADDED;
import static de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol.MEMBER_REMOVED;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.WAIT;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol;
import de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture;
import de.hsh.favs.sharewise.finance.internal.events.GroupFactBodies;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceFaultTriggers;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.CommittedState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ActorsRecord;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.testsupport.execution.Eventually;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokens;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.TestEventPublisher;
import de.hsh.favs.sharewise.testsupport.postgres.BoundedStatementsConfiguration;
import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Group facts delivered as the Messaging Gateway does, with its signed Service JWT over real HTTP
 * and PostgreSQL (P93C-T06 to T11): acknowledgment only after a commit or a no-op, convergence in
 * every order, no effect of invalid facts, and safe redelivery after every kind of lost success.
 */
@Tag("e2e")
class GroupProjectionHttpE2E {

    private static final String COMMITTED = "COMMITTED";
    private static final String NO_OP = "NO_OP";

    /** One request to a projection route; sending it again redelivers the identical fact. */
    private record Fact(UUID event, UUID group, String route, String body) {

        static Fact created(UUID group) {
            UUID event = UUID.randomUUID();
            return new Fact(event, group, GROUP_CREATED, GroupFactBodies.created(event, group));
        }

        static Fact added(UUID group, UUID user, long revision) {
            return membership(group, MEMBER_ADDED, user, revision);
        }

        static Fact removed(UUID group, UUID user, long revision) {
            return membership(group, MEMBER_REMOVED, user, revision);
        }

        private static Fact membership(UUID group, String route, UUID user, long revision) {
            UUID event = UUID.randomUUID();
            return new Fact(event, group, route, GroupFactBodies.membership(event, group, user, revision));
        }

        String path() {
            return GroupFactBodies.path(group, route);
        }
    }

    @Test
    void eachFactCommitsOnceAndItsRedeliveryIsANoOp() throws Exception {
        withServer(server -> {
            UUID group = UUID.randomUUID();
            for (Fact fact : List.of(Fact.created(group), Fact.added(group, ALICE, 1), Fact.added(group, BOB, 2),
                    Fact.removed(group, BOB, Long.MAX_VALUE))) {
                assertSettled(server, fact, COMMITTED);
                CommittedState applied = server.committed();
                assertSettled(server, fact, NO_OP);
                assertEquals(applied, server.committed(), "The redelivery wrote");
            }
            assertState(server, group, FinancialGroupState.OPEN, actor(group, ALICE, MembershipState.ACTIVE, 1),
                actor(group, BOB, MembershipState.REMOVED, Long.MAX_VALUE));
        });
    }

    /** Includes removal before addition and membership before activation. */
    @Test
    void everyDeliveryOrderConvergesOnTheSameState() throws Exception {
        withServer(server -> {
            for (List<Integer> order : permutations(List.of(0, 1, 2, 3))) {
                UUID group = UUID.randomUUID();
                List<Fact> facts = List.of(Fact.created(group), Fact.added(group, ALICE, 1),
                    Fact.added(group, BOB, 2), Fact.removed(group, BOB, 3));
                for (int index : order) {
                    HttpResponse<String> response = deliver(server, facts.get(index));
                    assertEquals(200, response.statusCode(), () -> order + " -> " + response.body());
                }
                assertState(server, group, FinancialGroupState.OPEN, actor(group, ALICE, MembershipState.ACTIVE, 1),
                    actor(group, BOB, MembershipState.REMOVED, 3));
            }
        });
    }

    @Test
    void invalidFactsAreValidationFailuresThatNeverReachFinance() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE);
            CommittedState before = server.committed();
            server.statements().clear();
            for (Map.Entry<String, String> invalid : GroupFactBodies.invalidMemberships(group, BOB).entrySet()) {
                HttpResponse<String> response = server.send("POST", GroupFactBodies.path(group, MEMBER_ADDED),
                    gateway(), invalid.getValue());
                assertEquals(400, response.statusCode(), () -> invalid.getKey() + " -> " + response.body());
                assertProblem(response, 400, "validation_failed");
            }

            String fact = GroupFactBodies.membership(UUID.randomUUID(), group, BOB, 2);
            String oversized = GroupFactBodies.padded(fact, MAX_FACT_BYTES + 1);
            assertProblem(server.send("POST", GroupFactBodies.path(group, MEMBER_ADDED), gateway(), oversized),
                400, "validation_failed");
            assertProblem(chunked(server, group, oversized), 400, "validation_failed");
            assertEquals(List.of(), server.statements().statementsOn("finance"));
            assertEquals(before, server.committed());

            HttpResponse<String> largest = chunked(server, group, GroupFactBodies.padded(fact, MAX_FACT_BYTES));
            assertEquals(200, largest.statusCode(), largest.body());
        });
    }

    /**
     * The gateway discards a fact on {@code validation_failed}, so a broken connection must not cause
     * it. This pins the server's answer, which replaces the controller's; the controller's own mapping
     * of read failures is covered by {@code GroupProjectionControllerTests}.
     */
    @Test
    void anIncompleteTransferIsNotReportedAsAnInvalidFact() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE);
            CommittedState before = server.committed();
            String fact = GroupFactBodies.membership(UUID.randomUUID(), group, BOB, 2);
            String half = fact.substring(0, fact.length() / 2);
            for (String framing : List.of("Content-Length: " + fact.length() + "\r\n\r\n" + half,
                    "Transfer-Encoding: chunked\r\n\r\n" + Integer.toHexString(fact.length()) + "\r\n" + half)) {
                try (Socket socket = open(server, group, framing)) {
                    socket.shutdownOutput();
                    String answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    // Tomcat's own error response: a 400 without any problem code.
                    assertTrue(answer.startsWith("HTTP/1.1 400"), answer);
                    assertFalse(answer.contains("\"code\""), answer);
                }
            }
            assertEquals(before, server.committed());
        });
    }

    @Test
    void aRolledBackFactIsNeverAcknowledgedAndCommitsOnRedelivery() throws Exception {
        withServer(FinanceFaultTriggers::install, server -> {
            for (FinanceFaultTriggers.Point point : List.of(FinanceFaultTriggers.Point.ACTOR,
                    FinanceFaultTriggers.Point.COMMIT)) {
                UUID group = UUID.randomUUID();
                Fact fact = Fact.added(group, BOB, 2);
                CommittedState before = server.committed();
                FinanceFaultTriggers.arm(server.fixture(), point);
                try {
                    assertProblem(deliver(server, fact), 500, "internal_error");
                    assertEquals(before, server.committed(), point.name());
                } finally {
                    FinanceFaultTriggers.disarm(server.fixture(), point);
                }

                assertSettled(server, fact, COMMITTED);
                assertSettled(server, fact, NO_OP);
                assertWrittenOnce(server.fixture(), group);
            }
        });
    }

    @Test
    void aFailureAfterThePhysicalCommitClaimsNothingAndRedeliveryIsANoOp() throws Exception {
        withServer(server -> {
            LostCommitResult fault = LostCommitResult.install(server.fixture());
            UUID group = UUID.randomUUID();
            Fact fact = Fact.added(group, BOB, 2);

            fault.arm();
            assertProblem(deliver(server, fact), 500, "internal_error");
            assertFalse(fault.isArmed(), "The fault was not reached");
            // The request failed, but PostgreSQL has committed the fact.
            assertState(server, group, FinancialGroupState.PROVISIONING, actor(group, BOB, MembershipState.ACTIVE, 2));

            assertSettled(server, fact, NO_OP);
            assertWrittenOnce(server.fixture(), group);
        });
    }

    @Test
    void aDiscardedResponseIsRedeliveredAsANoOp() throws Exception {
        withServer(server -> {
            UUID group = UUID.randomUUID();
            Fact fact = Fact.added(group, BOB, 2);
            try (Socket socket = open(server, group,
                    "Content-Length: " + fact.body().length() + "\r\n\r\n" + fact.body())) {
                Eventually.await("the fact of the abandoned request",
                    () -> !FinanceTestFixture.actors(server.fixture(), group).isEmpty());
            }

            assertSettled(server, fact, NO_OP);
            assertWrittenOnce(server.fixture(), group);
        });
    }

    @Test
    void concurrentIdenticalRequestsWriteOnce() throws Exception {
        withServer(database -> { }, List.of(BoundedStatementsConfiguration.class), server -> {
            UUID group = UUID.randomUUID();
            FinanceTestFixture.seedRoot(server.fixture(), group, FinancialGroupState.OPEN, 0);
            Fact fact = Fact.added(group, BOB, 2);
            List<String> outcomes;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                Future<HttpResponse<String>> first = workers.submit(() -> deliver(server, fact));
                Future<HttpResponse<String>> second = workers.submit(() -> deliver(server, fact));
                awaitLockWaiters(server.fixture(), holder, 2, WAIT);
                holder.commit();
                outcomes = List.of(outcome(await(first)), outcome(await(second)));
            }

            assertEquals(new TreeSet<>(List.of(COMMITTED, NO_OP)), new TreeSet<>(outcomes));
            assertWrittenOnce(server.fixture(), group);
        });
    }

    /** During the overlap, one fact arrives through both ingress paths, whichever is first. */
    @Test
    void theSameFactThroughTheListenerAndHttpWritesOnce() throws Exception {
        withServer(database -> { },
                List.of(BoundedStatementsConfiguration.class, TestEventPublisher.Configuration.class), server -> {
            IntegrationTestContext fixture = server.fixture();
            for (boolean listenerFirst : List.of(true, false)) {
                UUID group = UUID.randomUUID();
                FinanceTestFixture.seedRoot(fixture, group, FinancialGroupState.OPEN, 0);
                Fact fact = Fact.added(group, BOB, 2);
                GroupMemberAddedV1 event = new GroupMemberAddedV1(fact.event(), group, BOB, 2,
                    Instant.parse(GroupFactBodies.OCCURRED_AT));
                String outcome;
                try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                     Connection holder = FinanceTestFixture.lockRoot(fixture, group)) {
                    if (listenerFirst) {
                        TestEventPublisher.publishCommitted(fixture, event);
                        awaitLockWaiters(fixture, holder, 1, WAIT);
                    }
                    Future<HttpResponse<String>> request = workers.submit(() -> deliver(server, fact));
                    awaitLockWaiters(fixture, holder, listenerFirst ? 2 : 1, WAIT);
                    if (!listenerFirst) {
                        TestEventPublisher.publishCommitted(fixture, event);
                        awaitLockWaiters(fixture, holder, 2, WAIT);
                    }
                    holder.commit();
                    outcome = outcome(await(request));
                }
                GroupDeliveryFixture.awaitDelivered(fixture);

                assertEquals(listenerFirst ? NO_OP : COMMITTED, outcome);
                assertState(server, group, FinancialGroupState.OPEN, actor(group, BOB, MembershipState.ACTIVE, 2));
                assertWrittenOnce(fixture, group);
            }
        });
    }

    private static Map<String, String> gateway() {
        return Map.of("Accept", "application/json", "Authorization",
            TestServiceTokens.bearer(TestServiceTokens.messagingGateway(), FinanceProjectionProtocol.AUDIENCE));
    }

    private static HttpResponse<String> deliver(FinanceHttpFixture.Server server, Fact fact) throws Exception {
        return server.send("POST", fact.path(), gateway(), fact.body());
    }

    /** A body of unknown length, which the client sends chunked. */
    private static HttpResponse<String> chunked(FinanceHttpFixture.Server server, UUID group, String body)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                server.base().resolve(GroupFactBodies.path(group, MEMBER_ADDED)))
            .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))));
        gateway().forEach(request::header);
        return server.client().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Sends a member-added request whose remaining header and body the test writes itself. */
    private static Socket open(FinanceHttpFixture.Server server, UUID group, String rest) throws Exception {
        Socket socket = new Socket(server.base().getHost(), server.base().getPort());
        socket.setSoTimeout((int) Duration.ofSeconds(30).toMillis());
        String request = "POST " + GroupFactBodies.path(group, MEMBER_ADDED) + " HTTP/1.1\r\nHost: localhost\r\n"
            + "Connection: close\r\nContent-Type: application/json\r\nAuthorization: "
            + gateway().get("Authorization") + "\r\n" + rest;
        socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
        return socket;
    }

    private static void assertSettled(FinanceHttpFixture.Server server, Fact fact, String outcome) throws Exception {
        HttpResponse<String> response = deliver(server, fact);
        assertEquals(outcome, outcome(response));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        assertEquals(Map.of("eventId", fact.event().toString(), "groupId", fact.group().toString(),
            "outcome", outcome), JsonPath.read(response.body(), "$"));
    }

    private static String outcome(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return JsonPath.read(response.body(), "$.outcome");
    }

    private static void assertState(FinanceHttpFixture.Server server, UUID group, FinancialGroupState state,
            FinancialActor... actors) throws Exception {
        assertEquals(Optional.of(new FinancialGroup(group, state, new FinancialRevision(0))),
            FinanceTestFixture.root(server.fixture(), group));
        assertEquals(List.of(actors), FinanceTestFixture.actors(server.fixture(), group));
    }

    /** The group's only actor was inserted and never written again. */
    private static void assertWrittenOnce(IntegrationTestContext fixture, UUID group) throws Exception {
        assertEquals(List.of(actor(group, BOB, MembershipState.ACTIVE, 2)), FinanceTestFixture.actors(fixture, group));
        ActorsRecord row = FinanceTestFixture.actorRow(fixture, group, BOB);
        assertEquals(row.getCreatedAt(), row.getUpdatedAt());
    }

    private static FinancialActor actor(UUID group, UUID user, MembershipState state, long revision) {
        return new FinancialActor(group, user, state, revision);
    }

    private static List<List<Integer>> permutations(List<Integer> values) {
        if (values.isEmpty()) {
            return List.of(List.of());
        }
        List<List<Integer>> result = new ArrayList<>();
        for (Integer head : values) {
            List<Integer> rest = new ArrayList<>(values);
            rest.remove(head);
            for (List<Integer> tail : permutations(rest)) {
                List<Integer> permutation = new ArrayList<>(List.of(head));
                permutation.addAll(tail);
                result.add(permutation);
            }
        }
        return result;
    }

    /**
     * Fails the next request's transaction once the real transaction manager has committed it, as if
     * the commit's result were lost. Background transactions run outside a request and are ignored.
     */
    private static final class LostCommitResult implements TransactionExecutionListener {
        private final AtomicBoolean armed = new AtomicBoolean();

        static LostCommitResult install(IntegrationTestContext fixture) {
            JpaTransactionManager manager = assertInstanceOf(JpaTransactionManager.class,
                fixture.context().getBean(PlatformTransactionManager.class));
            LostCommitResult fault = new LostCommitResult();
            List<TransactionExecutionListener> listeners = new ArrayList<>(manager.getTransactionExecutionListeners());
            listeners.add(fault);
            manager.setTransactionExecutionListeners(listeners);
            return fault;
        }

        void arm() {
            armed.set(true);
        }

        boolean isArmed() {
            return armed.get();
        }

        @Override
        public void afterCommit(TransactionExecution transaction, Throwable commitFailure) {
            if (transaction.isNewTransaction() && commitFailure == null
                    && RequestContextHolder.getRequestAttributes() != null && armed.compareAndSet(true, false)) {
                throw new IllegalStateException("Simulated lost commit result");
            }
        }
    }
}
