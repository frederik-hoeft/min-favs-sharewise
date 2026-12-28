package de.hsh.favs.sharewise.shared.infra.http.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;

/**
 * One cancellable JDK HTTPS exchange with a bounded body.
 *
 * <p>The configured attempt timeout covers connect remainder, headers and
 * complete body consumption. The request carries that timeout so JDK 25
 * cancels {@code MultiExchange} for connection and header progress even when
 * {@code HttpClient} uses a custom executor. After headers arrive the JDK
 * request timer is cancelled; the caller waits on {@code sendAsync} for the
 * same configured duration so a late body cannot be accepted as success.
 * Timeout and interrupt cancel the body subscription, not only the wrapper
 * future.
 */
class JdkHttpExchange {
    static final int MAX_BODY_BYTES = 8_192;

    private final HttpClient http;
    private final Duration requestTimeout;

    JdkHttpExchange(HttpClient http, Duration requestTimeout) {
        this.http = Objects.requireNonNull(http, "http");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
    }

    WireResponse send(HttpRequest request) throws Exception {
        long timeoutMillis;
        try {
            timeoutMillis = requestTimeout.toMillis();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("requestTimeout exceeds representable milliseconds");
        }
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("requestTimeout must be at least one millisecond");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        BoundedBodyHandler handler = new BoundedBodyHandler();
        HttpRequest timed = HttpRequest.newBuilder(request, (name, value) -> true)
            .timeout(requestTimeout)
            .build();
        CompletableFuture<HttpResponse<Body>> future = exchangeAsync(timed, handler);
        try {
            HttpResponse<Body> response = awaitResponse(future, timeoutMillis);
            Body body = response.body();
            byte[] bytes = body == null ? null : body.bytes();
            List<String> contentTypes = response.headers().allValues("Content-Type");
            Optional<String> contentType = contentTypes.size() == 1
                ? Optional.of(contentTypes.getFirst())
                : Optional.empty();
            return new WireResponse(response.statusCode(), bytes, body != null && body.overflow(),
                contentType, contentTypes.size() > 1);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            handler.abort();
            throw timeout;
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            handler.abort();
            throw interrupted;
        } catch (CompletionException | ExecutionException failure) {
            Exception unwrapped = unwrap(failure);
            if (unwrapped instanceof HttpTimeoutException || unwrapped instanceof TimeoutException) {
                handler.abort();
            }
            throw unwrapped;
        } catch (CancellationException cancelled) {
            handler.abort();
            throw cancelled;
        }
    }

    CompletableFuture<HttpResponse<Body>> exchangeAsync(
            HttpRequest timed, HttpResponse.BodyHandler<Body> handler) {
        return http.sendAsync(timed, handler);
    }

    HttpResponse<Body> awaitResponse(CompletableFuture<HttpResponse<Body>> future, long timeoutMillis)
            throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    static Exception unwrap(Exception failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        if (cause instanceof Exception exception) {
            return exception;
        }
        return failure;
    }

    /**
     * Classifies an exchange exception. TLS, timeout and I/O (including
     * {@code ClosedChannelException}) are upstream dependency faults. Rejected
     * executors, illegal arguments and unknown local errors stay off the breaker.
     * A closed destination is handled as an execution stage, not inferred from
     * {@code IOException("closed")}.
     */
    enum Failure {
        TIMEOUT,
        TLS,
        TRANSPORT,
        LOCAL;

        String reason() {
            return switch (this) {
                case TIMEOUT -> "timeout";
                case TLS -> "tls";
                case TRANSPORT -> "transport";
                case LOCAL -> "local";
            };
        }

        AttemptOutcome.BreakerClass breaker() {
            return this == LOCAL ? AttemptOutcome.BreakerClass.NEUTRAL : AttemptOutcome.BreakerClass.FAILURE;
        }

        AttemptOutcome.RetryClass retry() {
            return this == TIMEOUT || this == TRANSPORT
                ? AttemptOutcome.RetryClass.RETRYABLE
                : AttemptOutcome.RetryClass.NOT_RETRYABLE;
        }

        static Failure classify(Throwable failure) {
            for (Throwable current = failure; current != null; current = current.getCause()) {
                if (current instanceof SSLException) {
                    return TLS;
                }
                if (current instanceof HttpTimeoutException || current instanceof TimeoutException) {
                    return TIMEOUT;
                }
            }
            for (Throwable current = failure; current != null; current = current.getCause()) {
                if (current instanceof RejectedExecutionException
                        || current instanceof IllegalArgumentException) {
                    return LOCAL;
                }
                if (current instanceof IOException) {
                    return TRANSPORT;
                }
            }
            return LOCAL;
        }
    }

    record WireResponse(int status, byte[] body, boolean overflow, Optional<String> contentType,
            boolean ambiguousContentType) {
        WireResponse(int status, byte[] body, boolean overflow, Optional<String> contentType) {
            this(status, body, overflow, contentType, false);
        }
    }

    record Body(byte[] bytes, boolean overflow) {
    }

    private static final class BoundedBodyHandler implements HttpResponse.BodyHandler<Body> {
        private final BoundedSubscriber subscriber = new BoundedSubscriber();

        @Override
        public HttpResponse.BodySubscriber<Body> apply(HttpResponse.ResponseInfo responseInfo) {
            return subscriber;
        }

        void abort() {
            subscriber.abort();
        }
    }

    static final class BoundedSubscriber implements HttpResponse.BodySubscriber<Body> {
        private final CompletableFuture<Body> future = new CompletableFuture<>();
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private volatile Flow.Subscription subscription;
        private volatile boolean aborted;
        private boolean overflow;

        void abort() {
            aborted = true;
            future.cancel(true);
            Flow.Subscription current = subscription;
            if (current != null) {
                current.cancel();
            }
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (aborted || future.isCancelled()) {
                subscription.cancel();
                return;
            }
            subscription.request(1);
            if (aborted || future.isCancelled()) {
                subscription.cancel();
            }
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (overflow || aborted || future.isCancelled()) {
                return;
            }
            for (ByteBuffer item : items) {
                int remaining = item.remaining();
                if (buffer.size() + remaining > MAX_BODY_BYTES) {
                    overflow = true;
                    future.complete(new Body(null, true));
                    subscription.cancel();
                    return;
                }
                byte[] chunk = new byte[remaining];
                item.get(chunk);
                buffer.write(chunk, 0, remaining);
            }
            if (aborted || future.isCancelled()) {
                return;
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            if (overflow) {
                future.complete(new Body(null, true));
                return;
            }
            future.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            if (!future.isDone()) {
                future.complete(new Body(buffer.toByteArray(), false));
            }
        }

        @Override
        public CompletableFuture<Body> getBody() {
            return future;
        }
    }
}
