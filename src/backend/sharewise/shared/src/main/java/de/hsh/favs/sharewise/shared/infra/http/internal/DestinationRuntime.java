package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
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
 * <p>Bulkhead, retry, attempt-breaker, request preparation, transport and
 * response processing are fixed at construction. Retry invokes a fresh inner
 * attempt. One logical-call permit is held across retries and backoff.
 * Dispatch logs {@code attempts} as the number of application attempts
 * recorded for that logical call, including classified retries and
 * short-circuits that never reach the wire; it does not count JDK-internal
 * retries.
 */
final class DestinationRuntime {
    private static final Logger LOG = LoggerFactory.getLogger(DestinationRuntime.class);

    private final HttpDestination endpoint;
    private final HttpClient http;
    private final ExecutorService workers;
    private final LogicalDispatch pipeline;
    private final CircuitBreaker breaker;
    private final AtomicBoolean closed = new AtomicBoolean();

    DestinationRuntime(HttpDestination endpoint, SSLContext trust, ServiceAudienceSigner signer,
            List<PreExecutionGuard> guards) {
        this.endpoint = endpoint;
        DestinationResiliencePolicy resilience = endpoint.resilience();
        AtomicInteger workerIndex = new AtomicInteger();
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable, "inter-service-" + endpoint.id().name() + "-" + workerIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        int permits = resilience.bulkhead().permits();
        ThreadPoolExecutor workers = new ThreadPoolExecutor(
            permits,
            permits,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(permits),
            threads,
            new ThreadPoolExecutor.AbortPolicy());
        HttpClient http = null;
        LogicalDispatch pipeline;
        CircuitBreaker breaker;
        try {
            http = HttpClient.newBuilder()
                .connectTimeout(resilience.timeouts().connect())
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .executor(workers)
                .sslContext(trust)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
            breaker = CircuitBreaker.of(endpoint.id().name(), circuitBreakerConfig(resilience));
            Semaphore bulkhead = new Semaphore(resilience.bulkhead().permits(), true);
            RequestPreparation preparation = new RequestPreparation(signer, endpoint);
            JdkHttpExchange transport = new JdkHttpExchange(http, resilience.timeouts().request());
            ResponseProcessor responses = new ResponseProcessor();
            AttemptDispatch preparedAttempt =
                new PreparedAttemptHandler(endpoint, preparation, transport, responses, closed);
            AttemptDispatch attempts = new CircuitBreakerHandler(endpoint.id(), breaker, preparedAttempt);
            LogicalDispatch retry = new RetryHandler(endpoint, attempts, guards);
            pipeline = new BulkheadHandler(endpoint.id(), bulkhead, retry);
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

    void enterHalfOpen() {
        breaker.transitionToHalfOpenState();
    }

    <T> Result<T, InterServiceHttpFailure> dispatch(PreparedCall<T> call) {
        if (closed.get()) {
            return Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), "local"));
        }
        Result<T, InterServiceHttpFailure> result = pipeline.dispatch(call);
        String outcome = outcomeLabel(result);
        if (result.isFailure()) {
            LOG.info("inter-service destination={} outcome={} attempts={} breaker={}",
                endpoint.id().name(), outcome, call.attempts(), breaker.getState());
        } else if (LOG.isDebugEnabled()) {
            LOG.debug("inter-service destination={} outcome={} attempts={} breaker={}",
                endpoint.id().name(), outcome, call.attempts(), breaker.getState());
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
}
