package de.hsh.favs.sharewise.tests.messaging;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The production broker topology and identities behave as P9.3a D3/D4 require
 * (P93A-T07, T11, T12, T13) against a real RabbitMQ.
 */
@Tag("e2e")
class BrokerTopologyE2E {

    private static final String IAM_EXCHANGE = "sharewise.iam.events";
    private static final String GROUPS_EXCHANGE = "sharewise.groups.events";
    private static final String USER_REGISTERED = "iam.user-registered.v1";
    private static final String GROUPS_QUEUE = "groups.iam-user-projection";
    private static final String FINANCE_QUEUE = "finance.group-projection";
    private static final Duration RETRY_DELAY = Duration.ofSeconds(2);
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private RabbitTestBroker broker;

    @BeforeEach
    void createBroker() {
        broker = RabbitTestBroker.create(RETRY_DELAY);
    }

    @AfterEach
    void deleteBroker() {
        broker.close();
    }

    @Test
    void publishersReachOnlyTheirSubscriptionsAndEveryForbiddenOperationIsDenied() throws Exception {
        String messageId = publishUserRegistered();
        assertEquals(messageId, awaitMessage(GROUPS_QUEUE, TIMEOUT).getProps().getMessageId());

        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        List<String> identities = List.of("iam-publisher", "groups-publisher", "groups-iam-consumer",
            "finance-messaging-gateway", "sharewise-operator");
        for (String identity : identities) {
            String other = identity.equals("iam-publisher") ? "groups-publisher" : "iam-publisher";
            AMQP.BasicProperties spoofed = new AMQP.BasicProperties.Builder().userId(broker.user(other)).build();
            assertDenied(identity, channel -> channel.basicPublish("", GROUPS_QUEUE, null, body));
            assertDenied(identity, channel -> channel.basicPublish("sharewise.retry", GROUPS_QUEUE, null, body));
            assertDenied(identity, channel -> channel.queueDeclare("rogue", true, false, false, null));
            assertDenied(identity, channel -> channel.exchangeDeclare("rogue", "topic", true));
            if (!identity.equals("sharewise-operator")) {
                assertDenied(identity, channel -> channel.basicPublish("sharewise.redeliver", GROUPS_QUEUE, null, body));
            }
            if (!identity.equals("iam-publisher")) {
                assertDenied(identity, channel -> channel.basicPublish(IAM_EXCHANGE, USER_REGISTERED, null, body));
            }
            if (!identity.equals("groups-publisher")) {
                assertDenied(identity, channel -> channel.basicPublish(GROUPS_EXCHANGE, "groups.member-added.v1", null, body));
            }
            if (!identity.equals("groups-iam-consumer")) {
                assertDenied(identity, channel -> channel.basicGet(GROUPS_QUEUE, false));
            }
            if (!identity.equals("finance-messaging-gateway")) {
                assertDenied(identity, channel -> channel.basicGet(FINANCE_QUEUE, false));
            }
            assertDenied(identity, channel -> channel.basicPublish(identity.startsWith("groups-p")
                ? GROUPS_EXCHANGE : IAM_EXCHANGE, identity.startsWith("groups-p") ? "groups.member-added.v1"
                : USER_REGISTERED, spoofed, body));
        }
        assertDenied("iam-publisher", channel -> channel.basicPublish(IAM_EXCHANGE, "groups.member-added.v1", null, body));
        assertDenied("groups-publisher", channel -> channel.basicPublish(GROUPS_EXCHANGE, USER_REGISTERED, null, body));
        assertDenied("groups-iam-consumer", channel -> channel.basicPublish("sharewise.dead-letter", FINANCE_QUEUE, null, body));
        assertDenied("finance-messaging-gateway", channel -> channel.basicPublish("sharewise.dead-letter", GROUPS_QUEUE, null, body));

        assertEquals(1, countAvailable(GROUPS_QUEUE), "only the permitted publication reached the subscription");
        assertEquals(0, countAvailable(FINANCE_QUEUE));
    }

    @Test
    void rejectedMessagesReturnUnchangedAfterTheRetryDelay() throws Exception {
        String messageId = publishUserRegistered();
        Instant rejected;
        try (Connection connection = broker.connectionFactory("groups-iam-consumer").newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse delivery = awaitGet(channel, GROUPS_QUEUE, TIMEOUT);
            assertNotNull(delivery);
            rejected = Instant.now();
            channel.basicNack(delivery.getEnvelope().getDeliveryTag(), false, false);
            assertNull(channel.basicGet(GROUPS_QUEUE, false), "no immediate requeue loop");
        }

        GetResponse again = awaitMessage(GROUPS_QUEUE, TIMEOUT);

        assertTrue(Duration.between(rejected, Instant.now()).compareTo(RETRY_DELAY.minusMillis(500)) >= 0);
        assertUnchanged(messageId, again);
        assertEquals(broker.user("iam-publisher"), again.getProps().getUserId());
    }

    @Test
    void repeatedConsumerCrashesNeverDropOrDeadLetterAMessage() throws Exception {
        String messageId = publishUserRegistered();
        awaitMessage(GROUPS_QUEUE, TIMEOUT);
        for (int crash = 0; crash < 25; crash++) {
            try (Connection connection = broker.connectionFactory("groups-iam-consumer").newConnection()) {
                Channel channel = connection.createChannel();
                assertNotNull(awaitGet(channel, GROUPS_QUEUE, TIMEOUT), "crash " + crash);
            }
        }

        try (Connection connection = broker.connectionFactory("groups-iam-consumer").newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse delivery = awaitGet(channel, GROUPS_QUEUE, TIMEOUT);
            assertNotNull(delivery);
            assertEquals(messageId, delivery.getProps().getMessageId());
            channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
        }
        assertEquals(0, broker.messages(GROUPS_QUEUE + ".retry"));
    }

    @Test
    void deadLetteredMessagesReplayUnchangedThroughTheOperatorShovel() throws Exception {
        String messageId = publishUserRegistered();
        awaitMessage(GROUPS_QUEUE, TIMEOUT);
        try (Connection connection = broker.connectionFactory("groups-iam-consumer").newConnection();
             Channel consumer = connection.createChannel();
             Channel transfer = connection.createChannel()) {
            GetResponse delivery = awaitGet(consumer, GROUPS_QUEUE, TIMEOUT);
            assertNotNull(delivery);
            AMQP.BasicProperties original = delivery.getProps();
            AMQP.BasicProperties copy = original.builder().userId(null)
                .headers(Map.<String, Object>of("x-original-user-id", String.valueOf(original.getUserId())))
                .build();
            transfer.confirmSelect();
            transfer.basicPublish("sharewise.dead-letter", GROUPS_QUEUE, true, copy, delivery.getBody());
            transfer.waitForConfirmsOrDie(TIMEOUT.toMillis());
            consumer.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
        }
        awaitDepth(GROUPS_QUEUE + ".dead-letter", 1);

        broker.replay(GROUPS_QUEUE);

        GetResponse replayed = awaitMessage(GROUPS_QUEUE, TIMEOUT);
        assertUnchanged(messageId, replayed);
        assertNull(replayed.getProps().getUserId());
        assertEquals(broker.user("iam-publisher"),
            String.valueOf(replayed.getProps().getHeaders().get("x-original-user-id")));
    }

    private String publishUserRegistered() throws Exception {
        String messageId = UUID.randomUUID().toString();
        try (Connection connection = broker.connectionFactory("iam-publisher").newConnection();
             Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
                .type(USER_REGISTERED).messageId(messageId).contentType("application/json")
                .deliveryMode(2).appId("sharewise-iam").userId(broker.user("iam-publisher")).build();
            channel.basicPublish(IAM_EXCHANGE, USER_REGISTERED, true, properties, body(messageId));
            channel.waitForConfirmsOrDie(TIMEOUT.toMillis());
        }
        return messageId;
    }

    private static void assertUnchanged(String messageId, GetResponse delivery) {
        AMQP.BasicProperties properties = delivery.getProps();
        assertEquals(messageId, properties.getMessageId());
        assertEquals(USER_REGISTERED, properties.getType());
        assertEquals("application/json", properties.getContentType());
        assertEquals("sharewise-iam", properties.getAppId());
        assertEquals(2, properties.getDeliveryMode());
        assertArrayEquals(body(messageId), delivery.getBody());
    }

    private static byte[] body(String eventId) {
        return ("{\"eventId\":\"" + eventId + "\",\"userId\":\"0190a2b4-0000-4000-8000-00000000b001\","
            + "\"occurredAt\":\"2026-12-27T08:00:00Z\"}").getBytes(StandardCharsets.UTF_8);
    }

    /** Waits until a message is available, then returns it to the queue unacknowledged. */
    private GetResponse awaitMessage(String queue, Duration timeout) throws Exception {
        String identity = queue.equals(GROUPS_QUEUE) ? "groups-iam-consumer" : "finance-messaging-gateway";
        try (Connection connection = broker.connectionFactory(identity).newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse delivery = awaitGet(channel, queue, timeout);
            assertNotNull(delivery, "no message on " + queue + " within " + timeout);
            channel.basicNack(delivery.getEnvelope().getDeliveryTag(), false, true);
            return delivery;
        }
    }

    private static GetResponse awaitGet(Channel channel, String queue, Duration timeout) throws Exception {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            GetResponse delivery = channel.basicGet(queue, false);
            if (delivery != null) {
                return delivery;
            }
            Thread.sleep(100);
        }
        return null;
    }

    private int countAvailable(String queue) throws Exception {
        String identity = queue.equals(GROUPS_QUEUE) ? "groups-iam-consumer" : "finance-messaging-gateway";
        int count = 0;
        try (Connection connection = broker.connectionFactory(identity).newConnection();
             Channel channel = connection.createChannel()) {
            while (channel.basicGet(queue, false) != null) {
                count++;
            }
        }
        return count;
    }

    private void awaitDepth(String queue, long expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(TIMEOUT);
        while (broker.messages(queue) != expected) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError(queue + " never reached " + expected + " messages");
            }
            Thread.sleep(200);
        }
    }

    @FunctionalInterface
    private interface ChannelAction {
        void run(Channel channel) throws Exception;
    }

    /** The broker refuses the action: it fails directly or its publication is never confirmed. */
    private void assertDenied(String identity, ChannelAction action) throws Exception {
        try (Connection connection = broker.connectionFactory(identity).newConnection()) {
            Channel channel = connection.createChannel();
            channel.confirmSelect();
            assertThrows(Exception.class, () -> {
                action.run(channel);
                channel.waitForConfirmsOrDie(TIMEOUT.toMillis());
            }, identity + " must be denied");
        }
    }
}
