package de.hsh.favs.sharewise.identity.internal.auth;

import static de.hsh.favs.sharewise.testsupport.execution.Eventually.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import de.hsh.favs.sharewise.identity.internal.auth.credential.PasswordPolicy;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Group Management consumes IAM registration facts from RabbitMQ (P9.3b D6; P93B-T01, T02, T05,
 * T06) against PostgreSQL and a real broker.
 */
@Tag("e2e")
class IamUserBrokerConsumerE2E {

    private static final String QUEUE = "groups.iam-user-projection";
    private static final String LOCAL_LISTENER = "groups.iam-user-projection.v1";
    private static final String BROKER_LISTENER = "sharewise.broker-fact-publication.v1";

    private RabbitTestBroker broker;

    @BeforeEach
    void createBroker() {
        broker = RabbitTestBroker.create(Duration.ofSeconds(2));
    }

    @AfterEach
    void deleteBroker() {
        broker.close();
    }

    /** P93B-T01: with the local listener disabled, a registration reaches Groups through the broker. */
    @Test
    void registrationIsProjectedThroughTheBrokerAlone() throws Exception {
        try (IntegrationTestContext fixture = start(false)) {
            UUID user = register(fixture, "broker-only@example.org");

            await("user projected through the broker", () -> count(fixture,
                "select count(*) from groups.users where id = ?", user) == 1);
            await("broker obligation completed", () -> publications(fixture, BROKER_LISTENER) == 0);
            assertFalse(fixture.context().containsBean("iamUserEventListener"), "the local listener is disabled");
        }
        assertEquals(0, depth(QUEUE), "acknowledged, nothing returned to the queue");
    }

    /** P93B-T02: duplicate deliveries of one fact leave one row and are all acknowledged. */
    @Test
    void duplicateFactsAreAcknowledgedNoOps() throws Exception {
        try (IntegrationTestContext fixture = start(false)) {
            UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(), Instant.now());
            WireFact fact = UserRegisteredV1Wire.encode(event);
            for (int i = 0; i < 3; i++) {
                publish(fact.messageId(), fact.body());
            }

            await("user projected", () -> count(fixture, "select count(*) from groups.users where id = ?",
                event.userId()) == 1);
            await("all copies taken", () -> broker.messages(QUEUE) == 0);
            assertEquals(1, count(fixture, "select count(*) from groups.users where id = ?", event.userId()));
        }
        assertEquals(0, depth(QUEUE), "every copy acknowledged");
        assertEquals(0, depth(QUEUE + ".retry"));
    }

    /** P93B-T05: a malformed message is dead-lettered with confirms and projects nothing. */
    @Test
    void malformedMessagesAreDeadLettered() throws Exception {
        try (IntegrationTestContext fixture = start(false)) {
            long before = count(fixture, "select count(*) from groups.users", null);

            String messageId = UUID.randomUUID().toString();
            byte[] body = "{\"eventId\":42}".getBytes(StandardCharsets.UTF_8);
            publish(messageId, body);

            await("dead-lettered", () -> depth(QUEUE + ".dead-letter") == 1);
            assertEquals(before, count(fixture, "select count(*) from groups.users", null));
        }
        assertEquals(0, depth(QUEUE), "original acknowledged after the confirmed transfer");
        try (Connection connection = broker.connectionFactory("sharewise-operator").newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse copy = channel.basicGet(QUEUE + ".dead-letter", false);
            assertNotNull(copy);
            assertEquals(messageId, copy.getProps().getMessageId());
            assertEquals(UserRegisteredV1Wire.TYPE, copy.getProps().getType());
            assertEquals("sharewise-iam", copy.getProps().getAppId());
            assertEquals("application/json", copy.getProps().getContentType());
            assertNull(copy.getProps().getUserId());
            assertEquals(broker.user("iam-publisher"),
                String.valueOf(copy.getProps().getHeaders().get("x-original-user-id")));
            assertArrayEquals(body, copy.getBody());
        }
    }

    /** P93B-T06: with both paths active, each registration is projected exactly once. */
    @Test
    void bothPathsTogetherProjectEachUserOnce() throws Exception {
        try (IntegrationTestContext fixture = start(true)) {
            UUID user = register(fixture, "both-paths@example.org");

            await("both obligations completed", () -> publications(fixture, BROKER_LISTENER) == 0
                && publications(fixture, LOCAL_LISTENER) == 0);
            assertEquals(1, count(fixture, "select count(*) from groups.users where id = ?", user));
        }
        assertEquals(0, depth(QUEUE));
    }

    private IntegrationTestContext start(boolean localListener) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("sharewise.messaging.broker.enabled", "true");
        properties.put("sharewise.messaging.broker.host", broker.host());
        properties.put("sharewise.messaging.broker.port", String.valueOf(broker.amqpPort()));
        properties.put("sharewise.messaging.broker.virtual-host", broker.vhost());
        properties.put("sharewise.messaging.broker.publication-enabled", "true");
        for (String identity : new String[] {"iam-publisher", "groups-publisher", "groups-iam-consumer"}) {
            properties.put("sharewise.messaging.broker." + identity + ".username", broker.user(identity));
            properties.put("sharewise.messaging.broker." + identity + ".password", broker.password(identity));
        }
        properties.put("sharewise.groups.iam-user-projection.local-listener.enabled", String.valueOf(localListener));
        return IntegrationTestContext.start(PostgresTestDatabase.ConnectionSettings.fromEnvironment(),
            database -> { }, properties, ShareWiseApplication.class, ProductionEntityScanConfiguration.class,
            IamAuthenticationE2E.Fixtures.class);
    }

    private static UUID register(IntegrationTestContext fixture, String email) {
        Result<AuthenticationResult, RegistrationFailure> registered = fixture.context()
            .getBean(OperationDispatcher.class).dispatch(RegistrationService.class,
                service -> service.register(RegistrationCommand.from(email, "long-enough-password",
                    "Broker user", PasswordPolicy.initial())));
        if (!(registered instanceof Result.Ok<AuthenticationResult, RegistrationFailure> ok)) {
            throw new AssertionError("Expected successful registration but was " + registered);
        }
        return ok.value().userId();
    }

    private void publish(String messageId, byte[] body) throws Exception {
        try (Connection connection = broker.connectionFactory("iam-publisher").newConnection();
             Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("sharewise.iam.events", UserRegisteredV1Wire.TYPE, true,
                new AMQP.BasicProperties.Builder().type(UserRegisteredV1Wire.TYPE).messageId(messageId)
                    .contentType("application/json").deliveryMode(2).appId("sharewise-iam")
                    .userId(broker.user("iam-publisher")).build(), body);
            channel.waitForConfirmsOrDie(10_000);
        }
    }

    /** Exact queue depth from a passive declaration; unacked messages count once their consumer is gone. */
    private long depth(String queue) throws Exception {
        try (Connection connection = broker.connectionFactory("sharewise-operator").newConnection();
             Channel channel = connection.createChannel()) {
            return channel.queueDeclarePassive(queue).getMessageCount();
        }
    }

    private static long publications(IntegrationTestContext fixture, String listenerId) throws SQLException {
        return count(fixture, "select count(*) from messaging.event_publication where listener_id = ?", listenerId);
    }

    private static long count(IntegrationTestContext fixture, String sql, Object parameter) throws SQLException {
        try (java.sql.Connection connection = fixture.connectAsApplication();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            if (parameter != null) {
                statement.setObject(1, parameter);
            }
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }
}
