package de.hsh.favs.sharewise.groups.internal.events;

import com.rabbitmq.client.Channel;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.MalformedFactException;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

/**
 * Consumes IAM registration facts from {@code groups.iam-user-projection} (P9.3b, D6).
 *
 * <p>Outcomes: the projection returned (inserted and committed, or already present) acks; a
 * message that violates the wire contract is transferred to {@code sharewise.dead-letter} with a
 * confirmed, mandatory publication on a separate channel and only then acked; every other failure,
 * including an unconfirmed transfer, nacks without requeue, so the broker delays it through the
 * retry queue. Acknowledgment therefore always follows the effect (INV-5).
 */
final class IamUserBrokerConsumer implements ChannelAwareMessageListener {

    static final String QUEUE = "groups.iam-user-projection";
    static final String DEAD_LETTER_EXCHANGE = "sharewise.dead-letter";
    static final String ORIGINAL_USER_HEADER = "x-original-user-id";

    private static final Logger LOG = LoggerFactory.getLogger(IamUserBrokerConsumer.class);

    private final Consumer<UserRegisteredV1> projection;
    private final RabbitTemplate deadLetters;
    private final Duration confirmTimeout;

    IamUserBrokerConsumer(Consumer<UserRegisteredV1> projection, RabbitTemplate deadLetters, Duration confirmTimeout) {
        this.projection = Objects.requireNonNull(projection, "projection");
        this.deadLetters = Objects.requireNonNull(deadLetters, "deadLetters");
        this.confirmTimeout = Objects.requireNonNull(confirmTimeout, "confirmTimeout");
    }

    @Override
    public void onMessage(Message message, Channel channel) throws Exception {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            handle(message, channel, tag);
        } catch (Exception | Error unexpected) {
            // Manual acknowledgment: the container would neither ack nor nack an escaped failure.
            LOG.warn("Unexpected failure for IAM fact {}; retrying later: {}",
                message.getMessageProperties().getMessageId(), unexpected.toString());
            channel.basicNack(tag, false, false);
            if (unexpected instanceof Error error) {
                throw error;
            }
        }
    }

    private void handle(Message message, Channel channel, long tag) throws Exception {
        UserRegisteredV1 event;
        try {
            event = UserRegisteredV1Wire.decode(wireFact(message.getMessageProperties(), message.getBody()));
        } catch (MalformedFactException e) {
            LOG.warn("Dead-lettering malformed IAM fact {}: {}", message.getMessageProperties().getMessageId(),
                e.getMessage());
            if (deadLetter(message)) {
                channel.basicAck(tag, false);
            } else {
                channel.basicNack(tag, false, false);
            }
            return;
        }
        try {
            projection.accept(event);
        } catch (RuntimeException e) {
            LOG.warn("Projection of IAM fact {} failed; retrying later: {}", event.eventId(), e.toString());
            channel.basicNack(tag, false, false);
            return;
        }
        channel.basicAck(tag, false);
    }

    static WireFact wireFact(MessageProperties properties, byte[] body) {
        return new WireFact(Objects.requireNonNullElse(properties.getType(), ""), properties.getMessageId(),
            Objects.requireNonNullElse(properties.getContentType(), ""), body, properties.getHeaders().keySet());
    }

    /** Confirmed transfer keeping message ID, type, app ID, content type and body (D3). */
    private boolean deadLetter(Message message) {
        MessageProperties original = message.getMessageProperties();
        MessageProperties properties = new MessageProperties();
        properties.setType(original.getType());
        properties.setMessageId(original.getMessageId());
        properties.setAppId(original.getAppId());
        properties.setContentType(original.getContentType());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        Map<String, Object> headers = new HashMap<>();
        original.getHeaders().forEach((name, value) -> {
            if (value != null) {
                headers.put(name, value);
            }
        });
        if (original.getReceivedUserId() != null) {
            headers.put(ORIGINAL_USER_HEADER, original.getReceivedUserId());
        }
        headers.forEach(properties::setHeader);
        CorrelationData correlation = new CorrelationData();
        try {
            deadLetters.send(DEAD_LETTER_EXCHANGE, QUEUE, new Message(message.getBody(), properties), correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return confirm.ack() && correlation.getReturned() == null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            LOG.warn("Dead-letter transfer of {} failed: {}", original.getMessageId(), e.toString());
            return false;
        }
    }
}
