package de.hsh.favs.sharewise.messaging;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

/**
 * Consumes Group facts from {@code finance.group-projection} and settles each delivery according
 * to {@link ProjectionDeliveryService} (D5, D7).
 *
 * <p>A correlated Finance outcome acks. A permanent failure is transferred to
 * {@code sharewise.dead-letter} by a confirmed, mandatory publication and only then acked. Every
 * other failure, including an unconfirmed transfer, nacks without requeue, so the broker delays
 * the message through its retry queue (INV-4, INV-7). That includes unexpected exceptions and
 * errors: they never escape, because the container would neither settle the delivery nor survive an
 * error. Logs never contain message identifiers.
 */
final class GroupFactConsumer implements ChannelAwareMessageListener {

    static final String QUEUE = "finance.group-projection";
    static final String DEAD_LETTER_EXCHANGE = "sharewise.dead-letter";
    static final String ORIGINAL_USER_HEADER = "x-original-user-id";
    static final String TRANSFERS_METRIC = "sharewise.messaging.dead.letter.transfers";
    static final String UNEXPECTED_METRIC = "sharewise.messaging.unexpected.failures";

    private static final Logger LOG = LoggerFactory.getLogger(GroupFactConsumer.class);
    private static final int LOGGED_CAUSES = 4;
    private static final int LOGGED_FRAMES = 12;

    private final ProjectionDeliveryService deliveries;
    private final RabbitTemplate deadLetters;
    private final Executor publisher;
    private final Semaphore transfers;
    private final Duration confirmTimeout;
    private final MeterRegistry meters;

    GroupFactConsumer(ProjectionDeliveryService deliveries, RabbitTemplate deadLetters, Executor publisher,
            int maxTransfers, Duration confirmTimeout, MeterRegistry meters) {
        this.deliveries = Objects.requireNonNull(deliveries, "deliveries");
        this.deadLetters = Objects.requireNonNull(deadLetters, "deadLetters");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.transfers = new Semaphore(maxTransfers);
        this.confirmTimeout = Objects.requireNonNull(confirmTimeout, "confirmTimeout");
        this.meters = Objects.requireNonNull(meters, "meters");
    }

    @Override
    public void onMessage(Message message, Channel channel) throws Exception {
        long tag = message.getMessageProperties().getDeliveryTag();
        boolean settled;
        try {
            settled = settled(message);
        } catch (Exception | Error unexpected) {
            LOG.error("Unexpected failure while delivering a Group fact; retrying later: {}",
                    withoutMessages(unexpected));
            meters.counter(UNEXPECTED_METRIC).increment();
            settled = false;
        }
        if (settled) {
            channel.basicAck(tag, false);
        } else {
            channel.basicNack(tag, false, false);
        }
    }

    /** Whether Finance or the dead-letter queue now owns the fact. */
    private boolean settled(Message message) {
        return switch (deliveries.deliver(incoming(message))) {
            case DeliveryDecision.Acknowledge ignored -> true;
            case DeliveryDecision.RetryTransient ignored -> false;
            case DeliveryDecision.DeadLetter ignored -> {
                boolean transferred = transfer(message);
                meters.counter(TRANSFERS_METRIC, "outcome", transferred ? "confirmed" : "failed").increment();
                yield transferred;
            }
        };
    }

    /** Types and locations of the failure and its causes; their messages may quote the fact. */
    private static String withoutMessages(Throwable failure) {
        StringBuilder description = new StringBuilder();
        Throwable current = failure;
        for (int depth = 0; current != null && depth < LOGGED_CAUSES; depth++) {
            description.append(depth == 0 ? "" : " caused by ").append(current.getClass().getName());
            StackTraceElement[] frames = current.getStackTrace();
            for (int index = 0; index < Math.min(frames.length, LOGGED_FRAMES); index++) {
                description.append(" at ").append(frames[index]);
            }
            current = current.getCause();
        }
        return description.toString();
    }

    static IncomingGroupMessage incoming(Message message) {
        MessageProperties properties = message.getMessageProperties();
        return new IncomingGroupMessage(properties.getType(), properties.getMessageId(), properties.getContentType(),
                properties.getAppId(), properties.getReceivedUserId(), properties.getHeaders(), message.getBody());
    }

    /**
     * Confirmed transfer that keeps message ID, type, app ID, content type, headers and body (INV-3).
     * The timeout also covers opening the channel and publishing, which block while a broker alarm
     * stops the publisher connection. A transfer that completes later leaves a duplicate dead letter;
     * publications that are still blocked count against the limit, so retries cannot pile them up.
     */
    private boolean transfer(Message message) {
        Message copy = new Message(message.getBody(), transferProperties(message.getMessageProperties()));
        CorrelationData correlation = new CorrelationData();
        if (!transfers.tryAcquire()) {
            LOG.warn("Dead-letter transfers are blocked; retrying later");
            return false;
        }
        try {
            CorrelationData.Confirm confirm = submit(copy, correlation)
                    .thenCompose(ignored -> correlation.getFuture())
                    .get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (confirm.ack() && correlation.getReturned() == null) {
                return true;
            }
            LOG.warn("Dead-letter transfer was refused or unroutable; retrying later");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
            LOG.warn("Dead-letter transfer failed with {}; retrying later", cause.getClass().getName());
        }
        return false;
    }

    /** The publication returns the transfer slot, unless it could not even be submitted. */
    private CompletableFuture<Void> submit(Message copy, CorrelationData correlation) {
        try {
            return CompletableFuture.runAsync(() -> publish(copy, correlation), publisher);
        } catch (RuntimeException rejected) {
            transfers.release();
            throw rejected;
        }
    }

    private void publish(Message copy, CorrelationData correlation) {
        try {
            deadLetters.send(DEAD_LETTER_EXCHANGE, QUEUE, copy, correlation);
        } finally {
            transfers.release();
        }
    }

    private static MessageProperties transferProperties(MessageProperties original) {
        MessageProperties properties = new MessageProperties();
        properties.setType(original.getType());
        properties.setMessageId(original.getMessageId());
        properties.setAppId(original.getAppId());
        properties.setContentType(original.getContentType());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        Map<String, Object> headers = new HashMap<>(original.getHeaders());
        headers.values().removeIf(Objects::isNull);
        // RabbitMQ would also route the copy to the keys in these headers.
        headers.keySet().removeAll(Set.of("CC", "BCC"));
        headers.forEach(properties::setHeader);
        // RabbitMQ refuses a user_id other than the publishing connection's own.
        if (original.getReceivedUserId() != null) {
            properties.setHeader(ORIGINAL_USER_HEADER, original.getReceivedUserId());
        }
        return properties;
    }
}
