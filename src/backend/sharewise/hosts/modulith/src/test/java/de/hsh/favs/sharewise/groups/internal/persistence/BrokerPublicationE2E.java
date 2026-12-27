package de.hsh.favs.sharewise.groups.internal.persistence;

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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Group facts reach RabbitMQ through the registry-backed, confirm-aware externalizer
 * (P9.3a D1; P93A-T01 to T05, T10) against PostgreSQL and a real broker.
 */
@Tag("e2e")
class BrokerPublicationE2E {

    private static final String QUEUE = "finance.group-projection";
    private static final String CONSUMER = "finance-messaging-gateway";
    private static final String EXCHANGE = "sharewise.groups.events";
    private static final Duration QUIET = Duration.ofSeconds(3);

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

    private IntegrationTestContext start(boolean gateOpen) {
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
        return IntegrationTestContext.start(PostgresTestDatabase.ConnectionSettings.fromEnvironment(),
            database -> { }, properties, ShareWiseApplication.class, ProductionEntityScanConfiguration.class,
            IdentityTestConfiguration.class);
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
