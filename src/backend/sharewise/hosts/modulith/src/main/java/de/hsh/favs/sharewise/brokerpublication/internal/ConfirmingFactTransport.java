package de.hsh.favs.sharewise.brokerpublication.internal;

import de.hsh.favs.sharewise.groups.events.GroupCreatedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.modulith.events.RoutingTarget;
import org.springframework.modulith.events.support.EventExternalizationTransport;

/**
 * Sends one fact with publisher confirms and mandatory routing (P9.3a, D1/D2).
 *
 * <p>The returned future succeeds only after a positive confirm for a message that was not
 * returned as unroutable. A closed gate, a send failure, a negative confirm, a return or a confirm
 * timeout complete it exceptionally, which leaves the registry publication incomplete for the
 * externalized resubmitter. Sending runs on a bounded executor, so neither the committing thread
 * nor Spring's application task executor waits for a connection or a blocked broker; a full queue
 * fails the attempt. Completion runs on a second small executor, never on an AMQP connection
 * thread, because the registry then completes the publication in a new transaction. The timeout
 * covers sending and the confirm together.
 */
final class ConfirmingFactTransport implements EventExternalizationTransport, DisposableBean {

    /** One producer: its exchange, broker identity and template. */
    record Producer(String exchange, String appId, String userId, RabbitTemplate template) {
    }

    private final PublicationGate gate;
    private final Map<String, Producer> producers;
    private final Duration timeout;
    private final ThreadPoolExecutor sends = executor("broker-send-", 2, 10_000, new ThreadPoolExecutor.AbortPolicy());
    // After shutdown a late confirm still completes its future, on the calling thread.
    private final ThreadPoolExecutor completions = executor("broker-confirm-", 2, Integer.MAX_VALUE,
        (task, pool) -> task.run());

    ConfirmingFactTransport(PublicationGate gate, Map<String, Producer> producers, Duration timeout) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.producers = Map.copyOf(producers);
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public CompletableFuture<?> externalize(Object payload, RoutingTarget target) {
        if (!gate.isOpen()) {
            return CompletableFuture.failedFuture(new IllegalStateException("broker publication gate is closed"));
        }
        Producer producer = producers.get(target.getTarget());
        if (producer == null) {
            return CompletableFuture.failedFuture(
                new IllegalStateException("no broker producer for exchange " + target.getTarget()));
        }
        WireFact fact = encode(payload);
        if (!fact.type().equals(target.getKey())) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                "routing key " + target.getKey() + " differs from logical type " + fact.type()));
        }
        CorrelationData correlation = new CorrelationData();
        CompletableFuture<CorrelationData.Confirm> sent;
        try {
            sent = CompletableFuture.supplyAsync(() -> {
                producer.template().send(producer.exchange(), fact.type(), message(fact, producer), correlation);
                return correlation;
            }, sends).thenCompose(CorrelationData::getFuture);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new IllegalStateException("broker send queue is full", e));
        }
        return sent
            .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            .handleAsync((confirm, failure) -> {
                if (failure != null) {
                    throw new CompletionException("no publisher confirm for " + fact.messageId(), failure);
                }
                if (correlation.getReturned() != null) {
                    throw new IllegalStateException("unroutable fact " + fact.messageId() + ": "
                        + correlation.getReturned().getReplyText());
                }
                if (!confirm.ack()) {
                    throw new IllegalStateException("negative publisher confirm for " + fact.messageId()
                        + ": " + confirm.reason());
                }
                return null;
            }, completions);
    }

    static WireFact encode(Object payload) {
        return switch (payload) {
            case UserRegisteredV1 event -> UserRegisteredV1Wire.encode(event);
            case GroupCreatedV1 event -> GroupFactWire.encode(event);
            case GroupMemberAddedV1 event -> GroupFactWire.encode(event);
            case GroupMemberRemovedV1 event -> GroupFactWire.encode(event);
            default -> throw new IllegalArgumentException("not a broker fact: " + payload.getClass().getName());
        };
    }

    static Message message(WireFact fact, Producer producer) {
        MessageProperties properties = new MessageProperties();
        properties.setType(fact.type());
        properties.setMessageId(fact.messageId());
        properties.setContentType(fact.contentType());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setAppId(producer.appId());
        properties.setUserId(producer.userId());
        return new Message(fact.body(), properties);
    }

    private static ThreadPoolExecutor executor(String prefix, int threads, int capacity,
            RejectedExecutionHandler rejection) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(capacity), Thread.ofPlatform().name(prefix, 0).daemon().factory(), rejection);
    }

    @Override
    public void destroy() {
        sends.shutdownNow();
        completions.shutdown();
    }
}
