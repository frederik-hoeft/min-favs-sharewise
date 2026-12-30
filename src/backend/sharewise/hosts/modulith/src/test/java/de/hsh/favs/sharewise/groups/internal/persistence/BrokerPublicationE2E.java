package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitActor;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitDelivered;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitOpenRoot;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ALICE;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.BOB;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.create;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.invitation;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ok;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.redeem;
import static de.hsh.favs.sharewise.testsupport.execution.Eventually.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.brokerpublication.internal.BrokerFactExternalizer;
import de.hsh.favs.sharewise.brokerpublication.internal.PublicationGate;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.groups.events.GroupCreatedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.transactions.CommitFailures;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

/**
 * Group facts reach RabbitMQ through the registry-backed, confirm-aware externalizer
 * (P9.3a D1; P93A-T01 to T05, T08, T10) against PostgreSQL and a real broker.
 */
@Tag("e2e")
class BrokerPublicationE2E {

    private static final String QUEUE = "finance.group-projection";
    private static final String CONSUMER = "finance-messaging-gateway";
    private static final String EXCHANGE = "sharewise.groups.events";
    private static final Duration QUIET = Duration.ofSeconds(3);
    private static final Class<?>[] SOURCES = {ShareWiseApplication.class,
        ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class};

    private RabbitTestBroker broker;

    @BeforeEach
    void createBroker() {
        broker = RabbitTestBroker.create(Duration.ofSeconds(2));
    }

    @AfterEach
    void deleteBroker() {
        broker.close();
    }

    /** P93A-T01: committed facts arrive once with the D2 envelope and the obligation completes. */
    @Test
    void committedGroupFactsArriveWithTheWireContractAndCompleteTheirObligation() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            GroupTestFixture.provision(fixture, ALICE, BOB);
            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            ok(redeem(fixture, BOB, invitation(fixture, group, null, null)));

            List<GetResponse> messages = awaitMessages(3);
            List<Record> facts = new ArrayList<>();
            for (GetResponse message : messages) {
                assertEquals("application/json", message.getProps().getContentType());
                assertEquals(2, message.getProps().getDeliveryMode());
                assertEquals("sharewise-groups", message.getProps().getAppId());
                assertEquals(broker.user("groups-publisher"), message.getProps().getUserId());
                assertEquals(message.getProps().getType(), message.getEnvelope().getRoutingKey());
                facts.add(GroupFactWire.decode(wireFact(message)));
            }
            assertTrue(facts.stream().anyMatch(fact -> fact instanceof GroupCreatedV1 created
                && created.groupId().equals(group)), facts.toString());
            assertTrue(facts.stream().anyMatch(fact -> fact instanceof GroupMemberAddedV1 added
                && added.userId().equals(BOB) && added.groupId().equals(group)), facts.toString());
            await("externalized obligations completed", () -> outstanding(fixture) == 0);
        }
    }

    /** P93A-T02: a rolled-back change leaves neither an obligation nor a message. */
    @Test
    void rolledBackChangesPublishNothing() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            GroupTestFixture.provision(fixture, ALICE);
            IllegalStateException expected = CommitFailures.failNextCommit(fixture);

            IllegalStateException actual = assertThrows(IllegalStateException.class,
                () -> create(fixture, ALICE, "Trip"));

            assertSame(expected, actual);
            Thread.sleep(QUIET.toMillis());
            assertEquals(0, outstanding(fixture));
            assertEquals(0, drain().size());
        }
    }

    /** P93A-T03 (publication path): refused publications stay outstanding until accepted. */
    @Test
    void refusedPublicationsStayOutstandingUntilTheBrokerAcceptsThem() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            GroupTestFixture.provision(fixture, ALICE);
            broker.revokeWrite("groups-publisher");

            ok(create(fixture, ALICE, "Trip"));
            await("failed attempt recorded", () -> failedAttempts(fixture) >= 1);
            assertEquals(0, drain().size());

            broker.restorePermissions("groups-publisher");
            awaitMessages(2);
            await("obligations completed", () -> outstanding(fixture) == 0);
        }
    }

    /**
     * P9.3c D6 (dual ingress): each Group fact owes one local and one broker delivery. A refusing
     * broker does not delay the local Finance listener, whose success does not settle the broker's
     * obligation either.
     */
    @Test
    void financeConvergesLocallyWhileTheBrokerRefusesTheSameFacts() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            GroupTestFixture.provision(fixture, ALICE, BOB);
            broker.revokeWrite("groups-publisher");

            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            ok(redeem(fixture, BOB, invitation(fixture, group, null, null)));

            awaitOpenRoot(fixture, group);
            awaitActor(fixture, group, ALICE, MembershipState.ACTIVE, 1);
            awaitActor(fixture, group, BOB, MembershipState.ACTIVE, 2);
            awaitDelivered(fixture);
            await("every broker attempt refused", () -> failedAttempts(fixture) == 3);
            assertEquals(3, outstanding(fixture));
            assertEquals(0, drain().size());

            broker.restorePermissions("groups-publisher");
            awaitMessages(3);
            await("broker obligations completed", () -> outstanding(fixture) == 0);
        }
    }

    /** P93A-T04: an unroutable fact is returned and retried until its binding exists again. */
    @Test
    void unroutableFactsStayOutstandingUntilTheBindingIsRestored() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            GroupTestFixture.provision(fixture, ALICE);
            broker.unbind(EXCHANGE, QUEUE, GroupFactWire.GROUP_CREATED);

            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            await("returned creation recorded as failed", () -> failedAttempts(fixture) >= 1);

            broker.bind(EXCHANGE, QUEUE, GroupFactWire.GROUP_CREATED);
            await("creation delivered", () -> drainFacts().stream()
                .anyMatch(fact -> fact instanceof GroupCreatedV1 created && created.groupId().equals(group)));
            await("obligations completed", () -> outstanding(fixture) == 0);
        }
    }

    /** P93A-T05: a negative confirm keeps the fact outstanding; duplicates keep their message ID. */
    @Test
    void negativelyConfirmedFactsAreRetriedWithTheirMessageId() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            GroupTestFixture.provision(fixture, ALICE);
            broker.addRejectingQueue("rejecting", EXCHANGE, GroupFactWire.GROUP_CREATED);

            ok(create(fixture, ALICE, "Trip"));
            await("negative confirm recorded as failed", () -> failedAttempts(fixture) >= 1);

            broker.deleteQueue("rejecting");
            await("obligations completed", () -> outstanding(fixture) == 0);
            Map<String, String> typeById = new HashMap<>();
            for (GetResponse message : drain()) {
                String previous = typeById.put(message.getProps().getMessageId(), message.getProps().getType());
                assertTrue(previous == null || previous.equals(message.getProps().getType()),
                    "a duplicate carries the same message ID and type");
            }
            assertTrue(typeById.containsValue(GroupFactWire.GROUP_CREATED));
        }
    }

    /** P93A-T10: a closed gate sends nothing; opening it delivers the backlog. */
    @Test
    void aClosedGateDelaysButNeverDropsFacts() throws Exception {
        try (IntegrationTestContext fixture = start(false)) {
            GroupTestFixture.provision(fixture, ALICE);
            for (int i = 0; i < 5; i++) {
                ok(create(fixture, ALICE, "Trip " + i));
            }
            await("attempts failed at the closed gate", () -> failedAttempts(fixture) >= 5);
            assertEquals(0, drain().size());

            fixture.context().getBean(PublicationGate.class).open();

            await("backlog delivered", () -> outstanding(fixture) == 0);
            long created = drain().stream()
                .filter(message -> GroupFactWire.GROUP_CREATED.equals(message.getProps().getType()))
                .map(message -> message.getProps().getMessageId()).distinct().count();
            assertEquals(5, created);
        }
    }

    /**
     * P93A-T08: two application instances on one database resubmit the same outstanding
     * publications concurrently. Every fact arrives at least once, duplicates carry the same
     * message ID and type, no obligation remains, and both instances published confirmed facts.
     *
     * <p>Both gates stay closed until both instances run, and the peer does not republish on
     * startup, so the backlog is drained by the two scheduled resubmitters competing for it; a
     * small per-tick budget makes them interleave.
     */
    @Test
    void concurrentRelaysDeliverEveryOutstandingFactWithoutLosingAny() throws Exception {
        int groups = 20;
        try (IntegrationTestContext first = IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
                relayProperties(false), SOURCES)) {
            GroupTestFixture.provision(first, ALICE);
            for (int i = 0; i < groups; i++) {
                ok(create(first, ALICE, "Trip " + i));
            }
            await("every obligation failed at the closed gate",
                () -> outstanding(first) >= groups && failedAttempts(first) == outstanding(first));
            long expected = outstanding(first);
            assertEquals(0, drain().size());

            Map<String, Object> peerProperties = relayProperties(false);
            try (IntegrationTestContext second = first.startPeer(peerProperties, SOURCES)) {
                AtomicLong firstConfirms = countConfirms(first);
                AtomicLong secondConfirms = countConfirms(second);
                first.context().getBean(PublicationGate.class).open();
                second.context().getBean(PublicationGate.class).open();

                await("both relays drained the backlog", () -> outstanding(first) == 0);

                Map<String, String> typeById = new HashMap<>();
                for (GetResponse message : drain()) {
                    String previous = typeById.put(message.getProps().getMessageId(),
                        message.getProps().getType());
                    assertTrue(previous == null || previous.equals(message.getProps().getType()),
                        "a duplicate carries the same message ID and type");
                }
                assertEquals(expected, typeById.size(), "every outstanding fact arrived at least once");
                assertEquals(groups, typeById.values().stream()
                    .filter(GroupFactWire.GROUP_CREATED::equals).count());
                assertTrue(firstConfirms.get() > 0, "the first instance relayed facts");
                assertTrue(secondConfirms.get() > 0, "the second instance relayed facts");
            }
        }
    }

    /** T08: no startup republication and a small per-tick budget, so both relays compete. */
    private Map<String, Object> relayProperties(boolean gateOpen) {
        Map<String, Object> properties = properties(gateOpen);
        properties.put("spring.modulith.events.republish-outstanding-events-on-restart", "false");
        properties.put("sharewise.events.externalized-resubmission.max-in-flight", "5");
        return properties;
    }

    /** Counts broker confirms on every channel the instance's Groups publisher opens from now on. */
    private static AtomicLong countConfirms(IntegrationTestContext instance) {
        AtomicLong confirms = new AtomicLong();
        instance.context().getBean("groupsPublisherConnectionFactory", CachingConnectionFactory.class)
            .addChannelListener((channel, transactional) -> channel.addConfirmListener(
                (deliveryTag, multiple) -> confirms.incrementAndGet(), (deliveryTag, multiple) -> { }));
        return confirms;
    }

    private IntegrationTestContext start(boolean gateOpen) {
        return IntegrationTestContext.start(PostgresTestDatabase.ConnectionSettings.fromEnvironment(),
            database -> { }, properties(gateOpen), SOURCES);
    }

    private Map<String, Object> properties(boolean gateOpen) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("sharewise.messaging.broker.enabled", "true");
        properties.put("sharewise.messaging.broker.host", broker.host());
        properties.put("sharewise.messaging.broker.port", String.valueOf(broker.amqpPort()));
        properties.put("sharewise.messaging.broker.virtual-host", broker.vhost());
        properties.put("sharewise.messaging.broker.publication-enabled", String.valueOf(gateOpen));
        properties.put("sharewise.messaging.broker.confirm-timeout", "PT5S");
        properties.put("sharewise.messaging.broker.iam-publisher.username", broker.user("iam-publisher"));
        properties.put("sharewise.messaging.broker.iam-publisher.password", broker.password("iam-publisher"));
        properties.put("sharewise.messaging.broker.groups-publisher.username", broker.user("groups-publisher"));
        properties.put("sharewise.messaging.broker.groups-publisher.password", broker.password("groups-publisher"));
        properties.put("sharewise.groups.iam-user-projection.broker-consumer.enabled", "false");
        properties.put("sharewise.events.externalized-resubmission.interval", "PT1S");
        properties.put("sharewise.events.externalized-resubmission.initial-backoff", "PT1S");
        properties.put("sharewise.events.externalized-resubmission.max-backoff", "PT2S");
        return properties;
    }

    private static WireFact wireFact(GetResponse message) {
        return new WireFact(message.getProps().getType(), message.getProps().getMessageId(),
            message.getProps().getContentType(), message.getBody());
    }

    private List<GetResponse> awaitMessages(int count) throws Exception {
        List<GetResponse> received = new ArrayList<>();
        await(count + " messages on " + QUEUE, () -> {
            received.addAll(drain());
            return received.size() >= count;
        });
        return received;
    }

    private List<Record> drainFacts() throws Exception {
        List<Record> facts = new ArrayList<>();
        for (GetResponse message : drain()) {
            facts.add(GroupFactWire.decode(wireFact(message)));
        }
        return facts;
    }

    /** Takes and acknowledges every message currently on the Finance subscription. */
    private List<GetResponse> drain() throws Exception {
        List<GetResponse> messages = new ArrayList<>();
        try (Connection connection = broker.connectionFactory(CONSUMER).newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse message;
            while ((message = channel.basicGet(QUEUE, true)) != null) {
                messages.add(message);
            }
        }
        return messages;
    }

    private static long outstanding(IntegrationTestContext fixture) throws SQLException {
        return externalized(fixture, "select count(*)");
    }

    /** Outstanding obligations with at least one failed delivery attempt. */
    private static long failedAttempts(IntegrationTestContext fixture) throws SQLException {
        return externalized(fixture, "select count(*) filter (where status = 'FAILED'"
            + " or completion_attempts > 1)");
    }

    private static long externalized(IntegrationTestContext fixture, String select) throws SQLException {
        try (java.sql.Connection connection = fixture.connectAsApplication();
             PreparedStatement statement = connection.prepareStatement(select
                 + " from messaging.event_publication where listener_id = ?")) {
            statement.setString(1, BrokerFactExternalizer.LISTENER_ID);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }
}
