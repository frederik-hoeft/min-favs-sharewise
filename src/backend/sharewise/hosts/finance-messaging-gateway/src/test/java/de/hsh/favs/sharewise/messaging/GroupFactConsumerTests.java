package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.execution.Eventually;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** How each delivery decision settles the original message (D5, D7, INV-3, INV-7). */
class GroupFactConsumerTests {

    private static final long TAG = 42;
    private static final String EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789a1";
    private static final String GROUP_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789a5";
    private static final String VALID = "{\"eventId\":\"" + EVENT_ID + "\",\"groupId\":\"" + GROUP_ID
            + "\",\"occurredAt\":\"2026-12-25T12:00:00Z\"}";

    private final InterServiceHttpClient http = mock(InterServiceHttpClient.class);
    private final RabbitTemplate deadLetters = mock(RabbitTemplate.class);
    private final ExecutorService publisher = Executors.newVirtualThreadPerTaskExecutor();
    private final Channel channel = mock(Channel.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final GroupFactConsumer consumer = new GroupFactConsumer(
            new ProjectionDeliveryService(new StrictGroupFactDecoder(), new FinanceProjectionHttpClient(http), meters),
            deadLetters, publisher, 1, Duration.ofMillis(200), meters);

    @AfterEach
    void stopPublisher() {
        publisher.shutdownNow();
    }

    @Test
    void acknowledgesACorrelatedOutcome() throws Exception {
        financeAnswers(Result.ok(new FinanceProjectionHttpClient.ProjectionOutcome(EVENT_ID, GROUP_ID, "NO_OP")));

        consumer.onMessage(message(VALID), channel);

        verify(channel).basicAck(TAG, false);
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(deadLetters);
    }

    @Test
    void delaysATransientFailureWithoutRequeueing() throws Exception {
        financeAnswers(Result.err(
                InterServiceHttpFailure.unavailable(FinanceProjectionHttpClient.DESTINATION, "timeout")));

        consumer.onMessage(message(VALID), channel);

        assertDelayed();
        verifyNoInteractions(deadLetters);
    }

    @Test
    void acknowledgesAPermanentFailureOnlyAfterAConfirmedTransfer() throws Exception {
        transferEndsWith(correlation -> {
            verifyNoInteractions(channel);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
        });

        consumer.onMessage(message("{malformed"), channel);

        verify(channel).basicAck(TAG, false);
        verifyNoMoreInteractions(channel);
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(deadLetters).send(eq("sharewise.dead-letter"), eq("finance.group-projection"), captor.capture(),
                any(CorrelationData.class));
        Message transferred = captor.getValue();
        MessageProperties properties = transferred.getMessageProperties();
        assertThat(transferred.getBody()).isEqualTo("{malformed".getBytes(StandardCharsets.UTF_8));
        assertThat(properties.getType()).isEqualTo(GroupFact.TYPE_GROUP_CREATED_V1);
        assertThat(properties.getMessageId()).isEqualTo(EVENT_ID);
        assertThat(properties.getAppId()).isEqualTo("sharewise-groups");
        assertThat(properties.getContentType()).isEqualTo("application/json");
        assertThat(properties.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(properties.getUserId()).isNull();
        assertThat(properties.getHeaders()).containsEntry("x-original-user-id", "groups-publisher")
                .containsEntry("x-custom", "kept").doesNotContainKeys("x-empty", "CC");
        assertThat(meters.counter(GroupFactConsumer.TRANSFERS_METRIC, "outcome", "confirmed").count()).isEqualTo(1);
    }

    @Test
    void delaysThePermanentFailureWhenItsTransferIsNotConfirmed() throws Exception {
        transferEndsWith(correlation ->
                correlation.getFuture().complete(new CorrelationData.Confirm(false, "refused")));
        consumer.onMessage(message("{malformed"), channel);
        assertDelayed();
        assertThat(meters.counter(GroupFactConsumer.TRANSFERS_METRIC, "outcome", "failed").count()).isEqualTo(1);
    }

    @Test
    void delaysThePermanentFailureWhenItsTransferIsUnroutable() throws Exception {
        transferEndsWith(correlation -> {
            correlation.setReturned(new ReturnedMessage(message("{malformed"), 312, "NO_ROUTE", "exchange", "key"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
        });
        consumer.onMessage(message("{malformed"), channel);
        assertDelayed();
    }

    @Test
    void delaysThePermanentFailureWhenNoConfirmArrivesInTime() throws Exception {
        consumer.onMessage(message("{malformed"), channel);
        assertDelayed();
    }

    /** The consumer has a single transfer slot here, so each further transfer needs it back. */
    @Test
    void reusesTheTransferSlotAfterEveryOutcome() throws Exception {
        transferEndsWith(correlation ->
                correlation.getFuture().complete(new CorrelationData.Confirm(true, null)));
        consumer.onMessage(message("{malformed"), mock(Channel.class));
        doThrow(new AmqpConnectException(new IllegalStateException("down"))).when(deadLetters)
                .send(any(String.class), any(String.class), any(Message.class), any(CorrelationData.class));
        consumer.onMessage(message("{malformed"), mock(Channel.class));
        CountDownLatch alarm = new CountDownLatch(1);
        CountDownLatch cleared = new CountDownLatch(1);
        doAnswer(invocation -> {
            alarm.await();
            cleared.countDown();
            return null;
        }).when(deadLetters).send(any(String.class), any(String.class), any(Message.class),
                any(CorrelationData.class));
        consumer.onMessage(message("{malformed"), mock(Channel.class));
        alarm.countDown();
        assertThat(cleared.await(5, TimeUnit.SECONDS)).isTrue();

        transferEndsWith(correlation ->
                correlation.getFuture().complete(new CorrelationData.Confirm(true, null)));
        Eventually.await("a transfer after the alarm", () -> {
            Channel last = mock(Channel.class);
            consumer.onMessage(message("{malformed"), last);
            return mockingDetails(last).getInvocations().stream()
                    .anyMatch(invocation -> invocation.getMethod().getName().equals("basicAck"));
        });
        assertThat(meters.counter(GroupFactConsumer.TRANSFERS_METRIC, "outcome", "confirmed").count()).isEqualTo(2);
    }

    /** During shutdown the publisher refuses work; the original must still be settled. */
    @Test
    void delaysThePermanentFailureAndKeepsTheTransferSlotWhenThePublisherRefuses() throws Exception {
        AtomicBoolean refuses = new AtomicBoolean(true);
        Executor refusingOnce = task -> {
            if (refuses.getAndSet(false)) {
                throw new RejectedExecutionException("shut down");
            }
            task.run();
        };
        GroupFactConsumer stopping = new GroupFactConsumer(new ProjectionDeliveryService(
                new StrictGroupFactDecoder(), new FinanceProjectionHttpClient(http), meters),
                deadLetters, refusingOnce, 1, Duration.ofMillis(200), meters);
        transferEndsWith(correlation ->
                correlation.getFuture().complete(new CorrelationData.Confirm(true, null)));

        stopping.onMessage(message("{malformed"), channel);
        assertDelayed();
        verifyNoInteractions(deadLetters);

        Channel second = mock(Channel.class);
        stopping.onMessage(message("{malformed"), second);
        verify(second).basicAck(TAG, false);
    }

    /** A broker alarm blocks the publisher connection before any confirm can be awaited. */
    @Test
    void delaysThePermanentFailureWhenPublishingBlocks() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        doAnswer(invocation -> {
            never.await();
            return null;
        }).when(deadLetters).send(any(String.class), any(String.class), any(Message.class),
                any(CorrelationData.class));

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> consumer.onMessage(message("{malformed"), channel));
        assertDelayed();

        // The blocked publication still holds the only transfer, so a retry adds no second one.
        Channel second = mock(Channel.class);
        consumer.onMessage(message("{malformed"), second);
        verify(second).basicNack(TAG, false, false);
        verify(deadLetters).send(any(String.class), any(String.class), any(Message.class),
                any(CorrelationData.class));
    }

    @Test
    void delaysThePermanentFailureWhenPublishingFails() throws Exception {
        doThrow(new AmqpConnectException(new IllegalStateException("down"))).when(deadLetters)
                .send(any(String.class), any(String.class), any(Message.class), any(CorrelationData.class));
        consumer.onMessage(message("{malformed"), channel);
        assertDelayed();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void delaysUnexpectedExceptionsAndErrorsWithoutLettingThemEscape(CapturedOutput output) throws Exception {
        when(http.execute(any(), any(), any(ResponseContract.class))).thenThrow(new IllegalStateException("bug"));
        consumer.onMessage(message(VALID), channel);
        assertDelayed();

        Channel second = mock(Channel.class);
        when(http.execute(any(), any(), any(ResponseContract.class))).thenThrow(new LinkageError("quoted " + GROUP_ID));
        consumer.onMessage(message(VALID), second);
        verify(second).basicNack(TAG, false, false);
        verifyNoMoreInteractions(second);
        assertThat(meters.counter(GroupFactConsumer.UNEXPECTED_METRIC).count()).isEqualTo(2);
        assertThat(output.getAll()).contains("java.lang.LinkageError at ").doesNotContain(GROUP_ID);
    }

    @Test
    void countsRejectionsByTheirExactStatus() throws Exception {
        financeAnswers(Result.err(new InterServiceHttpFailure.Unavailable(FinanceProjectionHttpClient.DESTINATION,
                "unauthorized", Optional.of(401), Optional.of("remote_text"))));

        consumer.onMessage(message(VALID), channel);

        assertDelayed();
        assertThat(meters.get("sharewise.messaging.deliveries").tag("reason", "http_401").counter().count())
                .isEqualTo(1);
    }

    private void assertDelayed() throws Exception {
        verify(channel).basicNack(TAG, false, false);
        verifyNoMoreInteractions(channel);
    }

    private void financeAnswers(Result<?, InterServiceHttpFailure> result) {
        doAnswer(invocation -> result).when(http).execute(any(), any(), any(ResponseContract.class));
    }

    private void transferEndsWith(Consumer<CorrelationData> outcome) {
        doAnswer(invocation -> {
            outcome.accept(invocation.getArgument(3));
            return null;
        }).when(deadLetters).send(any(String.class), any(String.class), any(Message.class),
                any(CorrelationData.class));
    }

    private static Message message(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setDeliveryTag(TAG);
        properties.setType(GroupFact.TYPE_GROUP_CREATED_V1);
        properties.setMessageId(EVENT_ID);
        properties.setContentType("application/json");
        properties.setAppId("sharewise-groups");
        properties.setReceivedUserId("groups-publisher");
        properties.setHeader("x-custom", "kept");
        properties.setHeader("x-empty", null);
        properties.setHeader("CC", List.of("elsewhere"));
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}
