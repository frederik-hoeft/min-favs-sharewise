package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerFactory;
import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

class PipelineComposerTests {
    private static final DestinationId GROUPS = new DestinationId("groups");
    private static final InterServiceClientName CLIENT = HttpMiddlewareTemplates.STANDALONE;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final HttpDestination ENDPOINT = HttpDestination.of(
        GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false);
    private static final DestinationBinding BINDING = new DestinationBinding() {
        @Override
        public InterServiceClientName client() {
            return CLIENT;
        }

        @Override
        public List<PreExecutionGuard> guards() {
            return List.of();
        }

        @Override
        public boolean closed() {
            return false;
        }
    };

    @Test
    void shuffledAttemptPrioritiesProduceTheSameInvocationOrder() {
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        LogicalDispatch outerFirst = PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(adapter()),
            List.of(recordingAttempt("gate", 0, first), recordingAttempt("prepared", 200, first)));
        LogicalDispatch outerSecond = PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(adapter()),
            List.of(recordingAttempt("prepared", 200, second), recordingAttempt("gate", 0, second)));
        assertEquals("ok", dispatch(outerFirst));
        assertEquals("ok", dispatch(outerSecond));
        assertEquals(List.of("gate", "prepared"), first);
        assertEquals(List.of("gate", "prepared"), second);
    }

    @Test
    void sameFactoryAtDifferentPrioritiesChangesInvocationOrder() {
        List<String> outerShared = new ArrayList<>();
        List<String> innerShared = new ArrayList<>();
        AttemptHandlerFactory shared = passthroughFactory();
        LogicalDispatch first = PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(adapter()),
            List.of(
                new AttemptHandlerRegistration(CLIENT, "shared", 0, tracing(shared, outerShared)),
                recordingAttempt("prepared", 200, outerShared)));
        LogicalDispatch second = PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(adapter()),
            List.of(
                new AttemptHandlerRegistration(CLIENT, "shared", 200, tracing(shared, innerShared)),
                recordingAttempt("prepared", 0, innerShared)));
        assertEquals("ok", dispatch(first));
        assertEquals("ok", dispatch(second));
        assertEquals(List.of("shared", "prepared"), outerShared);
        assertEquals(List.of("prepared", "shared"), innerShared);
    }

    @Test
    void duplicateAttemptPriorityIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(), List.of(adapter()),
                List.of(recordingAttempt("gate", 0, new ArrayList<>()),
                    recordingAttempt("prepared", 0, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("priority"));
    }

    @Test
    void duplicateAttemptIdIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(), List.of(adapter()),
                List.of(recordingAttempt("gate", 0, new ArrayList<>()),
                    recordingAttempt("gate", 100, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("id"));
    }

    @Test
    void missingAttemptHandlersAreRejected() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(), List.of(adapter()), List.of()));
        assertTrue(missing.getMessage().contains("attempt"));
    }

    @Test
    void twoAdaptersAreRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
                List.of(adapter(), adapter()),
                List.of(recordingAttempt("prepared", 200, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("adapter"));
    }

    @Test
    void zeroAdaptersAreRejected() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(), List.of(),
                List.of(recordingAttempt("prepared", 200, new ArrayList<>()))));
        assertTrue(missing.getMessage().contains("adapter"));
    }

    @Test
    void attemptWrapperRequiresNext() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
                List.of(new LogicalAttemptAdapterRegistration(CLIENT, HttpMiddlewareTemplates.ADAPTER_ID,
                    new OnceAdapterFactory())),
                List.of(new AttemptHandlerRegistration(CLIENT, HttpMiddlewareTemplates.GATE_ID,
                    HttpMiddlewareTemplates.GATE_PRIORITY, new AttemptGateHandlerFactory()))));
        assertTrue(missing.getMessage().contains("next"));
    }

    @Test
    void circuitBreakerFactoryRequiresNext() {
        try (HttpClient client = HttpClient.newHttpClient()) {
            DestinationResources binding = resources(client);
            IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> PipelineComposer.compose(ENDPOINT, binding, List.of(),
                    List.of(new LogicalAttemptAdapterRegistration(CLIENT, HttpMiddlewareTemplates.ADAPTER_ID,
                        new OnceAdapterFactory())),
                    List.of(new AttemptHandlerRegistration(CLIENT, HttpMiddlewareTemplates.BREAKER_ID,
                        HttpMiddlewareTemplates.BREAKER_PRIORITY, new CircuitBreakerHandlerFactory()))));
            assertTrue(missing.getMessage().contains("next"));
            assertEquals("none", binding.breakerDiagnostics().get());
        }
    }

    @Test
    void circuitBreakerFactoryAllocatesIndependentlyPerCreate() {
        try (HttpClient client = HttpClient.newHttpClient()) {
            DestinationResources firstBinding = resources(client);
            DestinationResources secondBinding = resources(client);
            CircuitBreakerHandlerFactory factory = new CircuitBreakerHandlerFactory();
            AttemptDispatch failing = new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    return classified(
                        Result.err(InterServiceHttpFailure.unavailable(call.destination().id(), "http_error", 503)),
                        AttemptOutcome.BreakerClass.FAILURE,
                        AttemptOutcome.RetryClass.RETRYABLE);
                }
            };
            HttpDestination other = HttpDestination.of(
                new DestinationId("iam"), URI.create("https://iam.test"), "urn:sharewise:api:iam", false);
            AttemptDispatch first = factory.create(ENDPOINT, firstBinding, Optional.of(failing));
            AttemptDispatch second = factory.create(other, secondBinding, Optional.of(failing));
            assertNotSame(firstBinding.breakerDiagnostics(), secondBinding.breakerDiagnostics());
            PreparedCall<String> firstCall = prepared(ENDPOINT, InterServiceCall.get("/v1/echo"));
            PreparedCall<String> secondCall = prepared(other, InterServiceCall.get("/v1/echo"));
            for (int i = 0; i < 4; i++) {
                first.attempt(firstCall);
            }
            assertEquals(CircuitBreaker.State.OPEN.toString(), firstBinding.breakerDiagnostics().get());
            assertEquals(CircuitBreaker.State.CLOSED.toString(), secondBinding.breakerDiagnostics().get());
            second.attempt(secondCall);
            assertEquals(CircuitBreaker.State.OPEN.toString(), firstBinding.breakerDiagnostics().get());
            assertEquals(CircuitBreaker.State.CLOSED.toString(), secondBinding.breakerDiagnostics().get());
        }
    }

    @Test
    void preparedAttemptRejectsPresentNext() {
        try (HttpClient client = HttpClient.newHttpClient()) {
            IllegalStateException terminal = assertThrows(IllegalStateException.class,
                () -> PipelineComposer.compose(ENDPOINT, resources(client), List.of(),
                    List.of(new LogicalAttemptAdapterRegistration(CLIENT, HttpMiddlewareTemplates.ADAPTER_ID,
                        new OnceAdapterFactory())),
                    List.of(
                        new AttemptHandlerRegistration(CLIENT, HttpMiddlewareTemplates.PREPARED_ID,
                            HttpMiddlewareTemplates.PREPARED_PRIORITY, new PreparedAttemptHandlerFactory()),
                        recordingAttempt("inner", 300, new ArrayList<>()))));
            assertTrue(terminal.getMessage().contains("terminal"));
        }
    }

    @Test
    void shuffledLogicalPrioritiesProduceTheSameInvocationOrder() {
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        LogicalDispatch outerFirst = PipelineComposer.compose(ENDPOINT, BINDING,
            List.of(recordingLogical("outer", 0, first), recordingLogical("inner", 50, first)),
            List.of(adapter()),
            List.of(recordingAttempt("prepared", 200, first)));
        LogicalDispatch outerSecond = PipelineComposer.compose(ENDPOINT, BINDING,
            List.of(recordingLogical("inner", 50, second), recordingLogical("outer", 0, second)),
            List.of(adapter()),
            List.of(recordingAttempt("prepared", 200, second)));
        assertEquals("ok", dispatch(outerFirst));
        assertEquals("ok", dispatch(outerSecond));
        assertEquals(List.of("outer", "inner", "prepared"), first);
        assertEquals(List.of("outer", "inner", "prepared"), second);
    }

    @Test
    void duplicateLogicalPriorityIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING,
                List.of(recordingLogical("a", 0, new ArrayList<>()), recordingLogical("b", 0, new ArrayList<>())),
                List.of(adapter()),
                List.of(recordingAttempt("prepared", 200, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("priority"));
    }

    @Test
    void retryAdapterWithoutBreakerRetriesClassifiedFailure() {
        AtomicInteger attempts = new AtomicInteger();
        AttemptHandlerFactory inner = (destination, binding, next) -> new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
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
    void sameIdAndPriorityAreValidAcrossCategories() {
        List<String> trace = new ArrayList<>();
        LogicalDispatch pipeline = PipelineComposer.compose(ENDPOINT, BINDING,
            List.of(recordingLogical("gate", 0, trace)),
            List.of(adapter()),
            List.of(recordingAttempt("gate", 0, trace), recordingAttempt("prepared", 200, trace)));
        assertEquals("ok", dispatch(pipeline));
        assertEquals(List.of("gate", "gate", "prepared"), trace);
    }

    @Test
    void sameIdsOnDifferentClientsAreIndependent() {
        InterServiceClientName other = InterServiceClientName.of("other");
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        LogicalDispatch one = PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(adapter(CLIENT)),
            List.of(recordingAttempt(CLIENT, "gate", 0, first), recordingAttempt(CLIENT, "prepared", 200, first)));
        LogicalDispatch two = PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(adapter(other)),
            List.of(recordingAttempt(other, "gate", 0, second), recordingAttempt(other, "prepared", 200, second)));
        assertEquals("ok", dispatch(one));
        assertEquals("ok", dispatch(two));
        assertEquals(List.of("gate", "prepared"), first);
        assertEquals(List.of("gate", "prepared"), second);
    }

    @Test
    void mixedClientNamesAreRejected() {
        InterServiceClientName other = InterServiceClientName.of("other");
        IllegalStateException mixed = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
                List.of(adapter(CLIENT)),
                List.of(recordingAttempt(other, "prepared", 200, new ArrayList<>()))));
        assertTrue(mixed.getMessage().contains("client"));
    }

    @Test
    void authorityTemplateStampsTheSuppliedClient() {
        InterServiceClientName iam = InterServiceClientName.of("iam");
        MiddlewareRegistrations registrations = HttpMiddlewareTemplates.authority(iam);
        assertEquals(iam, registrations.adapter().client());
        assertEquals(HttpMiddlewareTemplates.ADAPTER_ID, registrations.adapter().id());
        for (LogicalHandlerRegistration registration : registrations.logical()) {
            assertEquals(iam, registration.client());
        }
        for (AttemptHandlerRegistration registration : registrations.attempts()) {
            assertEquals(iam, registration.client());
        }
    }

    @Test
    void publishedLogicalWrapperForwardsTheSameCallInstance() {
        AtomicReference<InterServiceDispatchCall<?>> seen = new AtomicReference<>();
        LogicalHandlerRegistration wrapper = new LogicalHandlerRegistration(CLIENT, "trace", 50,
            (destination, binding, next) -> new LogicalDispatch() {
                @Override
                public <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call) {
                    seen.set(call);
                    return next.dispatch(call);
                }
            });
        LogicalDispatch pipeline = PipelineComposer.compose(ENDPOINT, BINDING,
            List.of(wrapper), List.of(adapter()),
            List.of(recordingAttempt("prepared", 200, new ArrayList<>())));
        PreparedCall<String> call = prepared(ENDPOINT, InterServiceCall.get("/v1/echo"));
        assertEquals("ok", pipeline.dispatch(call).fold(value -> value, error -> {
            throw new AssertionError(error);
        }));
        assertSame(call, seen.get());
    }

    @Test
    void authorityAdapterChoosesRetryOrOnceFromDestinationPolicy() {
        AtomicInteger retried = new AtomicInteger();
        AtomicInteger once = new AtomicInteger();
        AuthorityAdapterFactory factory = new AuthorityAdapterFactory();
        HttpDestination retrying = ENDPOINT;
        HttpDestination single = new HttpDestination(GROUPS, URI.create("https://groups.test"),
            "urn:sharewise:api:groups", false, DestinationResiliencePolicy.defaults().withMaxRetries(0));
        LogicalDispatch retryPipeline = factory.create(retrying, BINDING, counting(retried));
        LogicalDispatch oncePipeline = factory.create(single, BINDING, counting(once));
        assertEquals("ok", dispatch(retryPipeline, InterServiceCall.get("/v1/echo")));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            dispatchResult(oncePipeline, InterServiceCall.get("/v1/echo"))
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("http_error", unavailable.reason());
        assertEquals(2, retried.get());
        assertEquals(1, once.get());
    }

    @Test
    void duplicateLogicalIdIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, BINDING,
                List.of(recordingLogical("bulkhead", 0, new ArrayList<>()),
                    recordingLogical("bulkhead", 50, new ArrayList<>())),
                List.of(adapter()),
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
        return PipelineComposer.compose(ENDPOINT, BINDING, List.of(),
            List.of(new LogicalAttemptAdapterRegistration(CLIENT, HttpMiddlewareTemplates.ADAPTER_ID,
                new RetryAdapterFactory())),
            List.of(
                new AttemptHandlerRegistration(CLIENT, HttpMiddlewareTemplates.GATE_ID,
                    HttpMiddlewareTemplates.GATE_PRIORITY, new AttemptGateHandlerFactory()),
                new AttemptHandlerRegistration(CLIENT, HttpMiddlewareTemplates.PREPARED_ID,
                    HttpMiddlewareTemplates.PREPARED_PRIORITY, inner)));
    }

    private static AttemptHandlerFactory alwaysRetryableFailure(AtomicInteger attempts) {
        return constantAttempt(attempts, classified(
            Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.RETRYABLE));
    }

    private static AttemptHandlerFactory constantAttempt(AtomicInteger attempts, AttemptOutcome<String> outcome) {
        return (destination, binding, next) -> new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                attempts.incrementAndGet();
                return classified(outcome);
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

    private static LogicalHandlerRegistration recordingLogical(String id, int priority, List<String> trace) {
        return new LogicalHandlerRegistration(CLIENT, id, priority, (destination, binding, next) ->
            new LogicalDispatch() {
                @Override
                public <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call) {
                    trace.add(id);
                    return next.dispatch(call);
                }
            });
    }

    private static AttemptHandlerRegistration recordingAttempt(String id, int priority, List<String> trace) {
        return recordingAttempt(CLIENT, id, priority, trace);
    }

    private static AttemptHandlerRegistration recordingAttempt(
            InterServiceClientName client, String id, int priority, List<String> trace) {
        return new AttemptHandlerRegistration(client, id, priority, (destination, binding, next) ->
            new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    trace.add(id);
                    if (next.isPresent()) {
                        return next.get().attempt(call);
                    }
                    return success();
                }
            });
    }

    private static AttemptDispatch counting(AtomicInteger attempts) {
        return new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                if (attempts.incrementAndGet() == 1) {
                    return classified(
                        Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                        AttemptOutcome.BreakerClass.FAILURE,
                        AttemptOutcome.RetryClass.RETRYABLE);
                }
                return success();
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

    private static LogicalAttemptAdapterRegistration adapter() {
        return adapter(CLIENT);
    }

    private static LogicalAttemptAdapterRegistration adapter(InterServiceClientName client) {
        return new LogicalAttemptAdapterRegistration(client, HttpMiddlewareTemplates.ADAPTER_ID,
            (destination, binding, attempts) -> new OnceHandler(attempts));
    }

    private static DestinationResources resources(HttpClient client) {
        return new DestinationResources(
            CLIENT,
            List.of(),
            new AtomicBoolean(),
            new RequestPreparation(unusedSigner(), ENDPOINT),
            new JdkHttpExchange(client, Duration.ofSeconds(1)),
            new ResponseProcessor(),
            new AtomicReference<>(() -> "none"));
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

    private static AttemptHandlerFactory passthroughFactory() {
        return (destination, binding, next) -> new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                if (next.isPresent()) {
                    return next.get().attempt(call);
                }
                return success();
            }
        };
    }

    private static AttemptHandlerFactory tracing(AttemptHandlerFactory factory, List<String> trace) {
        return (destination, binding, next) -> {
            AttemptDispatch inner = factory.create(destination, binding, next);
            return new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    trace.add("shared");
                    return inner.attempt(call);
                }
            };
        };
    }
}
