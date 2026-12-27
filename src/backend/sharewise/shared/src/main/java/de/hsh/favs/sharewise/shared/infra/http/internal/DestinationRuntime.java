package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.http.HttpClient;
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

/**
 * Per-destination resources and the composed dispatch pipeline.
 *
 * <p>Bulkhead, retry, attempt-breaker, request preparation, transport and
 * response processing are fixed at construction. Retry invokes a fresh inner
 * attempt. One logical-call permit is held across retries and backoff.
 */
final class DestinationRuntime {
    private final DestinationEndpoint endpoint;
    private final HttpClient http;
    private final ExecutorService workers;
    private final LogicalDispatch pipeline;
    private final AtomicBoolean closed = new AtomicBoolean();

    DestinationRuntime(DestinationEndpoint endpoint, SSLContext trust, ServiceAudienceSigner signer,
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
        try {
            http = HttpClient.newBuilder()
                .connectTimeout(resilience.timeouts().connect())
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .executor(workers)
                .sslContext(trust)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
            CircuitBreakerConfig breakerConfig = CircuitBreakerConfig.custom()
                .failureRateThreshold(resilience.breaker().failureRateThreshold())
                .slidingWindowSize(resilience.breaker().slidingWindowSize())
                .minimumNumberOfCalls(resilience.breaker().minimumCalls())
                .waitDurationInOpenState(resilience.breaker().openWait())
                .permittedNumberOfCallsInHalfOpenState(resilience.breaker().halfOpenCalls())
                .build();
            CircuitBreaker breaker = CircuitBreaker.of(endpoint.id().name(), breakerConfig);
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
    }

    DestinationEndpoint endpoint() {
        return endpoint;
    }

    <T> Result<T, DestinationHttpFailure> dispatch(PreparedCall<T> call) {
        if (closed.get()) {
            return Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "local"));
        }
        return pipeline.dispatch(call);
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
