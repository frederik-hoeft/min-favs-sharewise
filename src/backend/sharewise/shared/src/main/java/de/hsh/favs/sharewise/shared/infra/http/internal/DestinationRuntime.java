package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.InterServicePipeline;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Per-destination resources and the composed dispatch pipeline.
 *
 * <p>The authority factory set is composed at construction. Dispatch logs
 * {@code attempts} as the number of application attempts recorded for that
 * logical call, including classified retries and short-circuits that never
 * reach the wire; it does not count JDK-internal retries.
 */
final class DestinationRuntime {
    private static final Logger LOG = LoggerFactory.getLogger(DestinationRuntime.class);

    private final HttpDestination endpoint;
    private final HttpClient http;
    private final ExecutorService workers;
    private final LogicalDispatch pipeline;
    private final Optional<CircuitBreaker> breaker;
    private final AtomicBoolean closed = new AtomicBoolean();

    DestinationRuntime(HttpDestination endpoint, SSLContext trust, ServiceAudienceSigner signer,
            List<PreExecutionGuard> guards) {
        this(endpoint, trust, signer, guards, InterServicePipeline.AUTHORITY);
    }

    DestinationRuntime(HttpDestination endpoint, SSLContext trust, ServiceAudienceSigner signer,
            List<PreExecutionGuard> guards, InterServicePipeline factorySet) {
        Objects.requireNonNull(factorySet, "factorySet");
        this.endpoint = endpoint;
        DestinationResiliencePolicy resilience = endpoint.resilience();
        AtomicInteger workerIndex = new AtomicInteger();
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable, "inter-service-" + endpoint.id().name() + "-" + workerIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        int poolSize = resilience.workers();
        ThreadPoolExecutor workers = new ThreadPoolExecutor(
            poolSize,
            poolSize,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(poolSize),
            threads,
            new ThreadPoolExecutor.AbortPolicy());
        HttpClient http = null;
        LogicalDispatch pipeline;
        Optional<CircuitBreaker> breaker;
        try {
            http = HttpClient.newBuilder()
                .connectTimeout(resilience.timeouts().connect())
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .executor(workers)
                .sslContext(trust)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
            RequestPreparation preparation = new RequestPreparation(signer, endpoint);
            JdkHttpExchange transport = new JdkHttpExchange(http, resilience.timeouts().request());
            ResponseProcessor responses = new ResponseProcessor();
            AtomicReference<CircuitBreaker> createdBreaker = new AtomicReference<>();
            ArrayList<AttemptHandlerFactory> attempts = new ArrayList<>();
            attempts.add(new AttemptGateHandlerFactory(guards));
            if (factorySet == InterServicePipeline.AUTHORITY) {
                attempts.add(new CircuitBreakerHandlerFactory(createdBreaker::set));
            }
            attempts.add(new PreparedAttemptHandlerFactory(preparation, transport, responses, closed));
            pipeline = PipelineComposer.compose(
                endpoint,
                List.of(new BulkheadHandlerFactory()),
                adapterFactory(endpoint, factorySet),
                List.copyOf(attempts));
            breaker = Optional.ofNullable(createdBreaker.get());
        } catch (RuntimeException | Error failure) {
            if (http != null) {
                try {
                    http.close();
                } finally {
                    workers.shutdownNow();
                }
            } else {
                workers.shutdownNow();
            }
            throw failure;
        }
        this.workers = workers;
        this.http = http;
        this.pipeline = pipeline;
        this.breaker = breaker;
    }

    HttpDestination endpoint() {
        return endpoint;
    }

    <T> Result<T, InterServiceHttpFailure> dispatch(PreparedCall<T> call) {
        if (closed.get()) {
            return Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), "local"));
        }
        Result<T, InterServiceHttpFailure> result = pipeline.dispatch(call);
        String outcome = outcomeLabel(result);
        if (result.isFailure()) {
            LOG.info("inter-service destination={} outcome={} attempts={} breaker={}",
                endpoint.id().name(), outcome, call.attempts(), breakerLabel());
        } else if (LOG.isDebugEnabled()) {
            LOG.debug("inter-service destination={} outcome={} attempts={} breaker={}",
                endpoint.id().name(), outcome, call.attempts(), breakerLabel());
        }
        return result;
    }

    static CircuitBreakerConfig circuitBreakerConfig(DestinationResiliencePolicy resilience) {
        DestinationResiliencePolicy.CircuitBreakerPolicy breaker = resilience.breaker();
        return CircuitBreakerConfig.custom()
            .failureRateThreshold(breaker.failureRateThreshold())
            .slidingWindowSize(breaker.slidingWindowSize())
            .minimumNumberOfCalls(breaker.minimumCalls())
            .waitDurationInOpenState(breaker.openWait())
            .permittedNumberOfCallsInHalfOpenState(breaker.halfOpenCalls())
            .slowCallRateThreshold(100.0f)
            .slowCallDurationThreshold(Duration.ofHours(24))
            .build();
    }

    private String breakerLabel() {
        return breaker.map(CircuitBreaker::getState).map(Object::toString).orElse("none");
    }

    private static String outcomeLabel(Result<?, InterServiceHttpFailure> result) {
        return result.fold(
            value -> "ok",
            failure -> switch (failure) {
                case InterServiceHttpFailure.Denied ignored -> "denied";
                case InterServiceHttpFailure.Unavailable unavailable -> unavailable.reason();
            });
    }

    void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            http.close();
        } finally {
            workers.shutdownNow();
        }
    }

    private static LogicalAttemptAdapterFactory adapterFactory(
            HttpDestination destination, InterServicePipeline factorySet) {
        if (factorySet == InterServicePipeline.SERVICE_DELIVERY
                || destination.resilience().retry().maxRetries() < 1) {
            return new OnceAdapterFactory();
        }
        return new RetryAdapterFactory();
    }
}
