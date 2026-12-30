package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

class PipelineComposerTests {
    private static final DestinationId GROUPS = new DestinationId("groups");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final HttpDestination ENDPOINT = HttpDestination.of(
        GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false);

    @Test
    void shuffledAttemptPrioritiesProduceTheSameInvocationOrder() {
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        LogicalDispatch outerFirst = PipelineComposer.compose(ENDPOINT, List.of(),
            new RecordingAdapter("adapter"),
            List.of(recordingAttempt("gate", 0, first), recordingAttempt("prepared", 200, first)));
        LogicalDispatch outerSecond = PipelineComposer.compose(ENDPOINT, List.of(),
            new RecordingAdapter("adapter"),
            List.of(recordingAttempt("prepared", 200, second), recordingAttempt("gate", 0, second)));
        assertEquals("ok", dispatch(outerFirst));
        assertEquals("ok", dispatch(outerSecond));
        assertEquals(List.of("gate", "prepared"), first);
        assertEquals(List.of("gate", "prepared"), second);
    }

    @Test
    void duplicateAttemptPriorityIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"),
                List.of(recordingAttempt("gate", 0, new ArrayList<>()),
                    recordingAttempt("prepared", 0, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("priority"));
    }

    @Test
    void duplicateAttemptIdIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"),
                List.of(recordingAttempt("gate", 0, new ArrayList<>()),
                    recordingAttempt("gate", 100, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("id"));
    }

    @Test
    void missingAttemptHandlersAreRejected() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"), List.of()));
        assertTrue(missing.getMessage().contains("attempt"));
    }

    @Test
    void attemptWrapperRequiresNext() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new OnceAdapterFactory(),
                List.of(new AttemptGateHandlerFactory(List.of()))));
        assertTrue(missing.getMessage().contains("next"));
    }

    @Test
    void circuitBreakerFactoryRequiresNext() {
        AtomicBoolean created = new AtomicBoolean();
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new OnceAdapterFactory(),
                List.of(new CircuitBreakerHandlerFactory(diagnostics -> created.set(true)))));
        assertTrue(missing.getMessage().contains("next"));
        assertFalse(created.get());
    }

    @Test
    void circuitBreakerFactoryAllocatesIndependentlyPerCreate() {
        List<Supplier<String>> diagnostics = new ArrayList<>();
        CircuitBreakerHandlerFactory factory = new CircuitBreakerHandlerFactory(diagnostics::add);
        AttemptDispatch failing = new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                return classified(
                    Result.err(InterServiceHttpFailure.unavailable(call.endpoint().id(), "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE);
            }
        };
        HttpDestination other = HttpDestination.of(
            new DestinationId("iam"), URI.create("https://iam.test"), "urn:sharewise:api:iam", false);
        AttemptDispatch first = factory.create(ENDPOINT, Optional.of(failing));
        AttemptDispatch second = factory.create(other, Optional.of(failing));
        assertEquals(2, diagnostics.size());
        assertNotSame(diagnostics.get(0), diagnostics.get(1));
        PreparedCall<String> firstCall = prepared(ENDPOINT, InterServiceCall.get("/v1/echo"));
        PreparedCall<String> secondCall = prepared(other, InterServiceCall.get("/v1/echo"));
        for (int i = 0; i < 4; i++) {
            first.attempt(firstCall);
        }
        assertEquals(CircuitBreaker.State.OPEN.toString(), diagnostics.get(0).get());
        assertEquals(CircuitBreaker.State.CLOSED.toString(), diagnostics.get(1).get());
        second.attempt(secondCall);
        assertEquals(CircuitBreaker.State.OPEN.toString(), diagnostics.get(0).get());
        assertEquals(CircuitBreaker.State.CLOSED.toString(), diagnostics.get(1).get());
    }

    @Test
    void preparedAttemptRejectsPresentNext() {
        try (HttpClient client = HttpClient.newHttpClient()) {
            IllegalStateException terminal = assertThrows(IllegalStateException.class,
                () -> PipelineComposer.compose(ENDPOINT, List.of(), new OnceAdapterFactory(),
                    List.of(
                        new PreparedAttemptHandlerFactory(
                            new RequestPreparation(unusedSigner(), ENDPOINT),
                            new JdkHttpExchange(client, Duration.ofSeconds(1)),
                            new ResponseProcessor(),
                            new AtomicBoolean()),
                        recordingAttempt("inner", 300, new ArrayList<>()))));
            assertTrue(terminal.getMessage().contains("terminal"));
        }
    }

    @Test
    void shuffledLogicalPrioritiesProduceTheSameInvocationOrder() {
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        LogicalDispatch outerFirst = PipelineComposer.compose(ENDPOINT,
            List.of(recordingLogical("outer", 0, first), recordingLogical("inner", 50, first)),
            new RecordingAdapter("adapter"),
            List.of(recordingAttempt("prepared", 200, first)));
        LogicalDispatch outerSecond = PipelineComposer.compose(ENDPOINT,
            List.of(recordingLogical("inner", 50, second), recordingLogical("outer", 0, second)),
            new RecordingAdapter("adapter"),
            List.of(recordingAttempt("prepared", 200, second)));
        assertEquals("ok", dispatch(outerFirst));
        assertEquals("ok", dispatch(outerSecond));
        assertEquals(List.of("outer", "inner", "prepared"), first);
        assertEquals(List.of("outer", "inner", "prepared"), second);
    }

    @Test
    void duplicateLogicalPriorityIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT,
                List.of(recordingLogical("a", 0, new ArrayList<>()), recordingLogical("b", 0, new ArrayList<>())),
                new RecordingAdapter("adapter"),
                List.of(recordingAttempt("prepared", 200, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("priority"));
    }

    @Test
    void retryAdapterWithoutBreakerRetriesClassifiedFailure() {
        AtomicInteger attempts = new AtomicInteger();
        AttemptHandlerFactory inner = new AttemptHandlerFactory() {
            @Override
            public String id() {
                return "prepared";
            }

            @Override
            public int priority() {
                return PreparedAttemptHandlerFactory.PRIORITY;
            }

            @Override
            public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
                return new AttemptDispatch() {
                    @Override
                    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                        if (attempts.incrementAndGet() == 1) {
                            return new AttemptOutcome<>(
                                Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                                AttemptOutcome.BreakerClass.FAILURE,
                                AttemptOutcome.RetryClass.RETRYABLE,
                                false);
                        }
                        return success();
                    }
                };
            }
        };
        LogicalDispatch pipeline = retryWithoutBreaker(inner);
        assertEquals("ok", dispatch(pipeline, InterServiceCall.get("/v1/echo")));
        assertEquals(2, attempts.get());
    }

    @Test
    void retryAdapterWithoutBreakerDoesNotReplayAnUncertainCall() {
        AtomicInteger attempts = new AtomicInteger();
        LogicalDispatch pipeline = retryWithoutBreaker(alwaysRetryableFailure(attempts));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            dispatchResult(pipeline, InterServiceCall.uncertain(HttpMethod.POST, "/v1/echo"))
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("http_error", unavailable.reason());
        assertEquals(1, attempts.get());
    }

    @Test
    void retryAdapterWithoutBreakerDoesNotReplayAProtocolError() {
        AtomicInteger attempts = new AtomicInteger();
        LogicalDispatch pipeline = retryWithoutBreaker(constantAttempt(attempts, classified(
            Result.err(InterServiceHttpFailure.unavailable(GROUPS, "tls")),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.NOT_RETRYABLE)));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            dispatchResult(pipeline, InterServiceCall.get("/v1/echo"))
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("tls", unavailable.reason());
        assertEquals(1, attempts.get());
    }

    @Test
    void retryAdapterWithoutBreakerDoesNotReplayANonRetryableOutcome() {
        AtomicInteger attempts = new AtomicInteger();
        LogicalDispatch pipeline = retryWithoutBreaker(constantAttempt(attempts, classified(
            Result.err(InterServiceHttpFailure.denied(GROUPS, 404, "group_not_found")),
            AttemptOutcome.BreakerClass.SUCCESS,
            AttemptOutcome.RetryClass.NOT_RETRYABLE)));
        InterServiceHttpFailure.Denied denied = assertInstanceOf(
            InterServiceHttpFailure.Denied.class,
            dispatchResult(pipeline, InterServiceCall.get("/v1/echo"))
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(404, denied.status());
        assertEquals(1, attempts.get());
    }

    @Test
    void duplicateLogicalIdIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT,
                List.of(recordingLogical("bulkhead", 0, new ArrayList<>()),
                    recordingLogical("bulkhead", 50, new ArrayList<>())),
                new RecordingAdapter("adapter"),
                List.of(recordingAttempt("prepared", 200, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("id"));
    }

    private static String dispatch(LogicalDispatch pipeline) {
        return dispatch(pipeline, InterServiceCall.get("/v1/echo"));
    }

    private static String dispatch(LogicalDispatch pipeline, InterServiceCall call) {
        return dispatchResult(pipeline, call).fold(value -> value, error -> {
            throw new AssertionError(error);
        });
    }

    private static Result<String, InterServiceHttpFailure> dispatchResult(
            LogicalDispatch pipeline, InterServiceCall call) {
        return pipeline.dispatch(prepared(ENDPOINT, call));
    }

    private static PreparedCall<String> prepared(HttpDestination endpoint, InterServiceCall call) {
        return new PreparedCall<>(endpoint, call, endpoint.baseUri().resolve(call.path()), Optional.empty(),
            Optional.empty(), JsonResponseContract.of(String.class));
    }

    private static LogicalDispatch retryWithoutBreaker(AttemptHandlerFactory inner) {
        return PipelineComposer.compose(ENDPOINT, List.of(), new RetryAdapterFactory(),
            List.of(new AttemptGateHandlerFactory(List.of()), inner));
    }

    private static AttemptHandlerFactory alwaysRetryableFailure(AtomicInteger attempts) {
        return constantAttempt(attempts, classified(
            Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.RETRYABLE));
    }

    private static AttemptHandlerFactory constantAttempt(AtomicInteger attempts, AttemptOutcome<String> outcome) {
        return new AttemptHandlerFactory() {
            @Override
            public String id() {
                return "prepared";
            }

            @Override
            public int priority() {
                return PreparedAttemptHandlerFactory.PRIORITY;
            }

            @Override
            public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
                return new AttemptDispatch() {
                    @Override
                    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                        attempts.incrementAndGet();
                        return classified(outcome);
                    }
                };
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> classified(AttemptOutcome<String> outcome) {
        return (AttemptOutcome<T>) outcome;
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> classified(
            Result<String, InterServiceHttpFailure> result,
            AttemptOutcome.BreakerClass breaker,
            AttemptOutcome.RetryClass retry) {
        return (AttemptOutcome<T>) new AttemptOutcome<String>(result, breaker, retry, false);
    }

    private static LogicalHandlerFactory recordingLogical(String id, int priority, List<String> trace) {
        return new LogicalHandlerFactory() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public LogicalDispatch create(HttpDestination destination, LogicalDispatch next) {
                return new LogicalDispatch() {
                    @Override
                    public <T> Result<T, InterServiceHttpFailure> dispatch(PreparedCall<T> call) {
                        trace.add(id);
                        return next.dispatch(call);
                    }
                };
            }
        };
    }

    private static AttemptHandlerFactory recordingAttempt(String id, int priority, List<String> trace) {
        return new AttemptHandlerFactory() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
                return new AttemptDispatch() {
                    @Override
                    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                        trace.add(id);
                        if (next.isPresent()) {
                            return next.get().attempt(call);
                        }
                        return success();
                    }
                };
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> success() {
        return (AttemptOutcome<T>) new AttemptOutcome<String>(Result.ok("ok"),
            AttemptOutcome.BreakerClass.SUCCESS,
            AttemptOutcome.RetryClass.NOT_RETRYABLE,
            false);
    }

    private static final class RecordingAdapter implements LogicalAttemptAdapterFactory {
        private final String id;

        private RecordingAdapter(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public LogicalDispatch create(HttpDestination destination, AttemptDispatch attempts) {
            return new OnceHandler(attempts);
        }
    }

    private static ServiceAudienceSigner unusedSigner() {
        JwtSignatureService signatures = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                throw new IllegalStateException("unused");
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                throw new IllegalStateException("unused");
            }
        };
        return new ServiceAudienceSigner(new ServiceIdentity("groups", "groups-main"), signatures, CLOCK);
    }
}
