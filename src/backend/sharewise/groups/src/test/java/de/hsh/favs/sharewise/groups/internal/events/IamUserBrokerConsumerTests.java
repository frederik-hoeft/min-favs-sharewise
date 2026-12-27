package de.hsh.favs.sharewise.groups.internal.events;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.rabbitmq.client.Channel;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/** P9.3b D6: acknowledgment follows the effect; malformed facts are dead-lettered with confirms. */
class IamUserBrokerConsumerTests {

    private static final long TAG = 42;

    private final List<UserRegisteredV1> projected = new CopyOnWriteArrayList<>();
    private final RabbitTemplate deadLetters = mock(RabbitTemplate.class);
    private final Channel channel = mock(Channel.class);

    @Test
    void projectsAValidFactAndAcksAfterwards() throws Exception {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(),
            Instant.parse("2026-12-27T08:00:00Z"));

        consumer(projected::add).onMessage(message(UserRegisteredV1Wire.encode(event)), channel);

        assertEquals(List.of(event), projected);
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(TAG, false, false);
    }

    @Test
    void aFailingProjectionIsRejectedToTheRetryPath() throws Exception {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(), Instant.now());

        consumer(fact -> { throw new IllegalStateException("database unavailable"); })
            .onMessage(message(UserRegisteredV1Wire.encode(event)), channel);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(TAG, false);
    }

    @Test
    void malformedFactsAreTransferredWithoutUserIdAndThenAcked() throws Exception {
        confirmTransfers(true, false);
        Message malformed = malformed();

        consumer(projected::add).onMessage(malformed, channel);

        ArgumentCaptor<Message> transferred = ArgumentCaptor.forClass(Message.class);
        verify(deadLetters).send(eq("sharewise.dead-letter"), eq("groups.iam-user-projection"),
            transferred.capture(), any(CorrelationData.class));
        MessageProperties properties = transferred.getValue().getMessageProperties();
        assertEquals("message-1", properties.getMessageId());
        assertEquals("iam.user-registered.v1", properties.getType());
        assertEquals("sharewise-iam", properties.getAppId());
        assertNull(properties.getUserId());
        assertEquals("iam-publisher", properties.getHeaders().get("x-original-user-id"));
        assertArrayEquals(malformed.getBody(), transferred.getValue().getBody());
        assertTrue(projected.isEmpty());
        verify(channel).basicAck(TAG, false);
    }

    @Test
    void anUnconfirmedOrReturnedTransferLeavesTheMessageOnTheRetryPath() throws Exception {
        confirmTransfers(false, false);
        consumer(projected::add).onMessage(malformed(), channel);
        confirmTransfers(true, true);
        consumer(projected::add).onMessage(malformed(), channel);

        verify(channel, org.mockito.Mockito.times(2)).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(TAG, false);
    }

    @Test
    void anUnansweredTransferTimesOutToTheRetryPath() throws Exception {
        org.mockito.Mockito.reset(deadLetters);
        new IamUserBrokerConsumer(projected::add, deadLetters, Duration.ofMillis(50)).onMessage(malformed(), channel);

        verify(channel).basicNack(TAG, false, false);
    }

    @Test
    void aJavaTypeHeaderIsDeadLetteredEvenWithAValidBody() throws Exception {
        confirmTransfers(true, false);
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        Message message = message(UserRegisteredV1Wire.encode(event));
        message.getMessageProperties().setHeader("__TypeId__", UserRegisteredV1.class.getName());

        consumer(projected::add).onMessage(message, channel);

        assertTrue(projected.isEmpty());
        verify(deadLetters).send(eq("sharewise.dead-letter"), eq("groups.iam-user-projection"), any(Message.class),
            any(CorrelationData.class));
        verify(channel).basicAck(TAG, false);
    }

    @Test
    void anUnexpectedFailureIsNackedInsteadOfLeftUnacknowledged() throws Exception {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(), Instant.now());

        assertThrows(AssertionError.class, () -> consumer(fact -> { throw new AssertionError("boom"); })
            .onMessage(message(UserRegisteredV1Wire.encode(event)), channel));

        verify(channel).basicNack(TAG, false, false);
    }

    @Test
    void wireFactsKeepTheHeaderNamesSoJavaTypeHeadersAreRejected() {
        MessageProperties properties = new MessageProperties();
        properties.setType("iam.user-registered.v1");
        properties.setContentType("application/json");
        properties.setHeader("__TypeId__", "x");

        WireFact fact = IamUserBrokerConsumer.wireFact(properties, new byte[0]);

        assertTrue(fact.headers().contains("__TypeId__"));
    }

    private IamUserBrokerConsumer consumer(java.util.function.Consumer<UserRegisteredV1> projection) {
        return new IamUserBrokerConsumer(projection, deadLetters, Duration.ofSeconds(2));
    }

    private void confirmTransfers(boolean ack, boolean returned) {
        org.mockito.Mockito.reset(deadLetters);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            if (returned) {
                correlation.setReturned(new ReturnedMessage(invocation.getArgument(2), 312, "NO_ROUTE",
                    "sharewise.dead-letter", "groups.iam-user-projection"));
            }
            correlation.getFuture().complete(new CorrelationData.Confirm(ack, ack ? null : "nack"));
            return null;
        }).when(deadLetters).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    private static Message malformed() {
        MessageProperties properties = new MessageProperties();
        properties.setType("iam.user-registered.v1");
        properties.setMessageId("message-1");
        properties.setContentType("application/json");
        properties.setAppId("sharewise-iam");
        properties.setReceivedUserId("iam-publisher");
        properties.setDeliveryTag(TAG);
        return new Message("{\"eventId\":42}".getBytes(StandardCharsets.UTF_8), properties);
    }

    private static Message message(WireFact fact) {
        MessageProperties properties = new MessageProperties();
        properties.setType(fact.type());
        properties.setMessageId(fact.messageId());
        properties.setContentType(fact.contentType());
        properties.setDeliveryTag(TAG);
        return new Message(fact.body(), properties);
    }
}
