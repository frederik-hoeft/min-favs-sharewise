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
import java.util.Optional;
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
            RequestPreparation preparation = new RequestPreparation(signer, endpoint);
            JdkHttpExchange transport = new JdkHttpExchange(http, resilience.timeouts().request());
            ResponseProcessor responses = new ResponseProcessor();
            pipeline = PipelineComposer.compose(
                endpoint,
                List.of(new BulkheadHandlerFactory()),
                adapterFactory(endpoint),
                List.of(
                    new AttemptGateHandlerFactory(guards),
                    new CircuitBreakerHandlerFactory(breaker),
                    new PreparedAttemptHandlerFactory(preparation, transport, responses, closed)));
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

    private static LogicalAttemptAdapterFactory adapterFactory(HttpDestination destination) {
        if (destination.resilience().retry().maxRetries() >= 1) {
            return new RetryAdapterFactory();
        }
        return new OnceAdapterFactory();
    }

    private static final class BulkheadHandlerFactory implements LogicalHandlerFactory {
        @Override
        public String id() {
            return "bulkhead";
        }

        @Override
        public int priority() {
            return 0;
        }

        @Override
        public LogicalDispatch create(HttpDestination destination, LogicalDispatch next) {
            Semaphore bulkhead = new Semaphore(destination.resilience().bulkhead().permits(), true);
            return new BulkheadHandler(destination.id(), bulkhead, next);
        }
    }

    private static final class RetryAdapterFactory implements LogicalAttemptAdapterFactory {
        @Override
        public String id() {
            return "retry";
        }

        @Override
        public LogicalDispatch create(HttpDestination destination, AttemptDispatch attempts) {
            return new RetryHandler(destination, attempts);
        }
    }

    private static final class OnceAdapterFactory implements LogicalAttemptAdapterFactory {
        @Override
        public String id() {
            return "once";
        }

        @Override
        public LogicalDispatch create(HttpDestination destination, AttemptDispatch attempts) {
            return new OnceHandler(attempts);
        }
    }

    private static final class AttemptGateHandlerFactory implements AttemptHandlerFactory {
        private final List<PreExecutionGuard> guards;

        private AttemptGateHandlerFactory(List<PreExecutionGuard> guards) {
            this.guards = List.copyOf(guards);
        }

        @Override
        public String id() {
            return "gate";
        }

        @Override
        public int priority() {
            return 0;
        }

        @Override
        public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
            return new AttemptGateHandler(destination.id(), guards,
                next.orElseThrow(() -> new IllegalStateException("Attempt gate requires next")));
        }
    }

    private static final class CircuitBreakerHandlerFactory implements AttemptHandlerFactory {
        private final CircuitBreaker breaker;

        private CircuitBreakerHandlerFactory(CircuitBreaker breaker) {
            this.breaker = breaker;
        }

        @Override
        public String id() {
            return "breaker";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
            return new CircuitBreakerHandler(destination.id(), breaker,
                next.orElseThrow(() -> new IllegalStateException("Circuit breaker requires next")));
        }
    }

    private static final class PreparedAttemptHandlerFactory implements AttemptHandlerFactory {
        private final RequestPreparation preparation;
        private final JdkHttpExchange transport;
        private final ResponseProcessor responses;
        private final AtomicBoolean closed;

        private PreparedAttemptHandlerFactory(
                RequestPreparation preparation,
                JdkHttpExchange transport,
                ResponseProcessor responses,
                AtomicBoolean closed) {
            this.preparation = preparation;
            this.transport = transport;
            this.responses = responses;
            this.closed = closed;
        }

        @Override
        public String id() {
            return "prepared";
        }

        @Override
        public int priority() {
            return 200;
        }

        @Override
        public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
            if (next.isPresent()) {
                throw new IllegalStateException("Prepared attempt is terminal");
            }
            return new PreparedAttemptHandler(destination, preparation, transport, responses, closed);
        }
    }
}
