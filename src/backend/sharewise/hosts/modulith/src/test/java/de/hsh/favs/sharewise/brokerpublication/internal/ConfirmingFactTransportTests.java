package de.hsh.favs.sharewise.brokerpublication.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.modulith.events.RoutingTarget;

/** P9.3a D1/D2: the transport completes only after a positive confirm for a routed message. */
class ConfirmingFactTransportTests {

    private static final Instant AT = Instant.parse("2026-12-27T08:00:00Z");
    private static final String IAM = "sharewise.iam.events";
    private static final String GROUPS = "sharewise.groups.events";

    private final RabbitTemplate iam = mock(RabbitTemplate.class);
    private final RabbitTemplate groups = mock(RabbitTemplate.class);
    private final PublicationGate gate = new PublicationGate(true);
    private final ConfirmingFactTransport transport = new ConfirmingFactTransport(gate, Map.of(
        IAM, new ConfirmingFactTransport.Producer(IAM, "sharewise-iam", "iam-publisher", iam),
        GROUPS, new ConfirmingFactTransport.Producer(GROUPS, "sharewise-groups", "groups-publisher", groups)),
        Duration.ofMillis(300));

    @AfterEach
    void stop() {
        transport.destroy();
    }

    @Test
    void sendsTheD2EnvelopeAndSucceedsOnlyAfterAPositiveConfirm() throws Exception {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(), AT);

        CompletableFuture<?> result = transport.externalize(event,
            RoutingTarget.forTarget(IAM).andKey(UserRegisteredV1Wire.TYPE));

        ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);
        ArgumentCaptor<CorrelationData> correlation = ArgumentCaptor.forClass(CorrelationData.class);
        verify(iam, timeout(5000)).send(org.mockito.ArgumentMatchers.eq(IAM),
            org.mockito.ArgumentMatchers.eq(UserRegisteredV1Wire.TYPE), message.capture(), correlation.capture());
        var properties = message.getValue().getMessageProperties();
        assertEquals(UserRegisteredV1Wire.TYPE, properties.getType());
        assertEquals(event.eventId().toString(), properties.getMessageId());
        assertEquals("application/json", properties.getContentType());
        assertEquals(MessageDeliveryMode.PERSISTENT, properties.getDeliveryMode());
        assertEquals("sharewise-iam", properties.getAppId());
        assertEquals("iam-publisher", properties.getUserId());
        assertArrayEquals(UserRegisteredV1Wire.encode(event).body(), message.getValue().getBody());

        correlation.getValue().getFuture().complete(new CorrelationData.Confirm(true, null));
        assertNull(result.get(5, TimeUnit.SECONDS));
    }

    @Test
    void negativeConfirmsReturnsAndTimeoutsFail() {
        GroupMemberAddedV1 event = new GroupMemberAddedV1(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 7, AT);
        RoutingTarget target = RoutingTarget.forTarget(GROUPS).andKey(GroupFactWire.MEMBER_ADDED);

        CompletableFuture<?> nacked = transport.externalize(event, target);
        lastCorrelation(groups, 1).getFuture().complete(new CorrelationData.Confirm(false, "reject-publish"));
        assertThrows(ExecutionException.class, () -> nacked.get(5, TimeUnit.SECONDS));

        CompletableFuture<?> returned = transport.externalize(event, target);
        CorrelationData correlation = lastCorrelation(groups, 2);
        correlation.setReturned(new ReturnedMessage(new Message(new byte[0]), 312, "NO_ROUTE", GROUPS,
            GroupFactWire.MEMBER_ADDED));
        correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
        assertThrows(ExecutionException.class, () -> returned.get(5, TimeUnit.SECONDS));

        CompletableFuture<?> unconfirmed = transport.externalize(event, target);
        assertThrows(ExecutionException.class, () -> unconfirmed.get(5, TimeUnit.SECONDS));
    }

    @Test
    void aClosedGateAndInconsistentRoutingFailWithoutSending() {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(), AT);
        gate.close();
        assertThrows(ExecutionException.class, () -> transport.externalize(event,
            RoutingTarget.forTarget(IAM).andKey(UserRegisteredV1Wire.TYPE)).get(5, TimeUnit.SECONDS));
        gate.open();
        assertThrows(ExecutionException.class, () -> transport.externalize(event,
            RoutingTarget.forTarget("sharewise.unknown").andKey(UserRegisteredV1Wire.TYPE)).get(5, TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> transport.externalize(event,
            RoutingTarget.forTarget(IAM).andKey(GroupFactWire.MEMBER_ADDED)).get(5, TimeUnit.SECONDS));
        verify(iam, never()).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        assertThrows(IllegalArgumentException.class, () -> ConfirmingFactTransport.encode("not a fact"));
    }

    private static CorrelationData lastCorrelation(RabbitTemplate template, int sends) {
        ArgumentCaptor<CorrelationData> correlation = ArgumentCaptor.forClass(CorrelationData.class);
        verify(template, timeout(5000).times(sends)).send(anyString(), anyString(), any(Message.class),
            correlation.capture());
        return correlation.getValue();
    }
}
