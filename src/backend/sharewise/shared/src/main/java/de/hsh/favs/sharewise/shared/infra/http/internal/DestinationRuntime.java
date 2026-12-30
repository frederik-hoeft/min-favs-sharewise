package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Per-destination resources and the composed dispatch pipeline.
 *
 * <p>Resolved registrations are composed at construction. Dispatch logs
 * {@code attempts} as the number of application attempts recorded for that
 * logical call, including classified retries and short-circuits that never
 * reach the wire; it does not count JDK-internal retries.
 */
final class DestinationRuntime {
    private static final Logger LOG = LoggerFactory.getLogger(DestinationRuntime.class);

    private final HttpDestination endpoint;
    private final InterServiceClientName client;
    private final HttpClient http;
    private final ThreadPoolExecutor workers;
    private final LogicalDispatch pipeline;
    private final Supplier<String> breakerDiagnostics;
    private final AtomicBoolean closed = new AtomicBoolean();

    DestinationRuntime(HttpDestination endpoint, SSLContext trust, ServiceAudienceSigner signer,
            List<PreExecutionGuard> guards, MiddlewareRegistrations registrations) {
        this.endpoint = endpoint;
        Objects.requireNonNull(registrations, "registrations");
        this.client = registrations.adapter().client();
        DestinationResiliencePolicy resilience = endpoint.resilience();
        AtomicInteger workerIndex = new AtomicInteger();
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable,
                "inter-service-" + client.value() + "-" + endpoint.id().name() + "-" + workerIndex.incrementAndGet());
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
        Supplier<String> breakerDiagnostics;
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
            AtomicReference<Supplier<String>> diagnostics = new AtomicReference<>(() -> "none");
            DestinationResources resources = new DestinationResources(
                registrations.adapter().client(), guards, closed, preparation, transport, responses, diagnostics);
            pipeline = PipelineComposer.compose(endpoint, resources, registrations);
            breakerDiagnostics = resources.breakerDiagnostics();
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
        this.breakerDiagnostics = breakerDiagnostics;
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
            LOG.info("inter-service client={} destination={} outcome={} attempts={} breaker={}",
                client.value(), endpoint.id().name(), outcome, call.attempts(), breakerLabel());
        } else if (LOG.isDebugEnabled()) {
            LOG.debug("inter-service client={} destination={} outcome={} attempts={} breaker={}",
                client.value(), endpoint.id().name(), outcome, call.attempts(), breakerLabel());
        }
        return result;
    }

    int workerPoolSize() {
        return workers.getMaximumPoolSize();
    }

    int workerQueueRemainingCapacity() {
        return workers.getQueue().remainingCapacity();
    }

    boolean workerPoolShutdown() {
        return workers.isShutdown();
    }

    boolean closed() {
        return closed.get();
    }

    String breakerDiagnosticsLabel() {
        return breakerDiagnostics.get();
    }

    private String breakerLabel() {
        return breakerDiagnostics.get();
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
