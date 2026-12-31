package de.hsh.favs.sharewise.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Transport-neutral orchestrator applying strict decoding, single-attempt HTTP forwarding,
 * correlation verification and the D5 outcome classification table (D1, D5, INV-1–INV-5).
 * Never logs credentials, full payloads, {@code groupId}, {@code userId} or {@code eventId}.
 */
public final class ProjectionDeliveryService {

    private static final Logger LOG = LoggerFactory.getLogger(ProjectionDeliveryService.class);

    private static final String CODE_VALIDATION_FAILED = "validation_failed";
    private static final String CODE_INVALID_ROUTING_PATH = "invalid_routing_path";
    private static final String CODE_ROUTE_NOT_FOUND = "route_not_found";

    private final StrictGroupFactDecoder decoder;
    private final FinanceProjectionHttpClient httpClient;
    private final MeterRegistry meterRegistry;

    public ProjectionDeliveryService(StrictGroupFactDecoder decoder, FinanceProjectionHttpClient httpClient) {
        this(decoder, httpClient, new SimpleMeterRegistry());
    }

    public ProjectionDeliveryService(
            StrictGroupFactDecoder decoder,
            FinanceProjectionHttpClient httpClient,
            MeterRegistry meterRegistry) {
        this.decoder = Objects.requireNonNull(decoder, "decoder");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry");
    }

    public DeliveryDecision deliver(IncomingGroupMessage message) {
        long startNanos = System.nanoTime();
        DecodeResult decodeResult = decoder.decode(message);
        GroupFact fact;
        switch (decodeResult) {
            case DecodeResult.Invalid invalid -> {
                String safeType = safeEventType(message == null ? null : message.type());
                LOG.warn("event_type={} status=none decision=dead_letter reason={}",
                        safeType, invalid.reason());
                recordDecodeFailure(safeType, invalid.reason());
                DeliveryDecision decision = new DeliveryDecision.DeadLetter(null, invalid.reason());
                recordDelivery(safeType, decision, System.nanoTime() - startNanos);
                return decision;
            }
            case DecodeResult.Decoded decoded -> fact = decoded.fact();
        }

        ProjectionAttemptResult attempt = httpClient.send(fact);
        DeliveryDecision decision = switch (attempt) {
            case ProjectionAttemptResult.Succeeded succeeded ->
                    new DeliveryDecision.Acknowledge(succeeded.httpStatus(), succeeded.outcome());
            case ProjectionAttemptResult.TransportFailure failure -> {
                LOG.warn("event_type={} status=none decision=retry_transient reason={}",
                        fact.logicalType(), failure.reason());
                yield new DeliveryDecision.RetryTransient(null, failure.reason());
            }
            case ProjectionAttemptResult.InvalidSuccessResponse invalid -> {
                LOG.warn("event_type={} status={} decision=retry_transient reason={}",
                        fact.logicalType(), invalid.httpStatus(), invalid.reason());
                yield new DeliveryDecision.RetryTransient(invalid.httpStatus(), invalid.reason());
            }
            case ProjectionAttemptResult.HttpRejected rejected ->
                    classifyHttpRejection(fact.logicalType(), rejected.httpStatus(), rejected.problemCode());
        };
        recordDelivery(
                fact.logicalType(),
                decision,
                System.nanoTime() - startNanos);
        return decision;
    }

    private void recordDecodeFailure(String safeType, String reason) {
        Counter.builder("sharewise.messaging.decode.failures")
                .tag("event_type", safeType)
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
    }

    private void recordDelivery(String eventType, DeliveryDecision outcome, long durationNanos) {
        String decision = decisionTag(outcome);
        String statusClass = statusClassTag(outcome);
        Counter.builder("sharewise.messaging.deliveries")
                .tag("event_type", eventType)
                .tag("decision", decision)
                .tag("http_status_class", statusClass)
                .tag("reason", reasonTag(outcome))
                .register(meterRegistry)
                .increment();
        Timer.builder("sharewise.messaging.delivery.duration")
                .tag("event_type", eventType)
                .tag("decision", decision)
                .tag("http_status_class", statusClass)
                .register(meterRegistry)
                .record(durationNanos, TimeUnit.NANOSECONDS);
    }

    private static String decisionTag(DeliveryDecision decision) {
        return switch (decision) {
            case DeliveryDecision.Acknowledge ignored -> "acknowledge";
            case DeliveryDecision.RetryTransient ignored -> "retry_transient";
            case DeliveryDecision.DeadLetter ignored -> "dead_letter";
        };
    }

    /** The exact status of a rejection, otherwise this gateway's own reason; never a remote text. */
    private static String reasonTag(DeliveryDecision decision) {
        return switch (decision) {
            case DeliveryDecision.Acknowledge ignored -> "none";
            case DeliveryDecision.RetryTransient retry -> reasonTag(retry.httpStatus(), retry.reason());
            case DeliveryDecision.DeadLetter deadLetter -> reasonTag(deadLetter.httpStatus(), deadLetter.reason());
        };
    }

    private static String reasonTag(Integer status, String reason) {
        return status == null || status < 300 ? reason : "http_" + status;
    }

    private static String statusClassTag(DeliveryDecision decision) {
        Integer status = switch (decision) {
            case DeliveryDecision.Acknowledge ack -> ack.httpStatus();
            case DeliveryDecision.RetryTransient retry -> retry.httpStatus();
            case DeliveryDecision.DeadLetter dlq -> dlq.httpStatus();
        };
        if (status == null) {
            return "none";
        }
        return (status / 100) + "xx";
    }

    private DeliveryDecision classifyHttpRejection(String eventType, int status, String problemCode) {
        if (status == 400 && (CODE_VALIDATION_FAILED.equals(problemCode)
                || CODE_INVALID_ROUTING_PATH.equals(problemCode))) {
            LOG.warn("event_type={} status=400 decision=dead_letter reason={}", eventType, problemCode);
            return new DeliveryDecision.DeadLetter(400, problemCode);
        }
        if (status == 422) {
            String reason = problemCode != null ? problemCode : "unprocessable_entity";
            LOG.warn("event_type={} status=422 decision=dead_letter reason={}", eventType, reason);
            return new DeliveryDecision.DeadLetter(422, reason);
        }
        if (status == 401 || status == 403) {
            String reason = problemCode != null ? problemCode : "auth_or_config_error";
            LOG.warn("event_type={} status={} decision=retry_transient reason={}", eventType, status, reason);
            return new DeliveryDecision.RetryTransient(status, reason);
        }
        if (status == 404) {
            String reason = CODE_ROUTE_NOT_FOUND.equals(problemCode) ? CODE_ROUTE_NOT_FOUND : "target_not_found";
            LOG.warn("event_type={} status=404 decision=retry_transient reason={}", eventType, reason);
            return new DeliveryDecision.RetryTransient(404, reason);
        }
        String reason = problemCode != null ? problemCode : "http_" + status;
        LOG.warn("event_type={} status={} decision=retry_transient reason={}", eventType, status, reason);
        return new DeliveryDecision.RetryTransient(status, reason);
    }

    private static String safeEventType(String type) {
        if (GroupFact.TYPE_GROUP_CREATED_V1.equals(type)
                || GroupFact.TYPE_MEMBER_ADDED_V1.equals(type)
                || GroupFact.TYPE_MEMBER_REMOVED_V1.equals(type)) {
            return type;
        }
        return "unknown";
    }
}
