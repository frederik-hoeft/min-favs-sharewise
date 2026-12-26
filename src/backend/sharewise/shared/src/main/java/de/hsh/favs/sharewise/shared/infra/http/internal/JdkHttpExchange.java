package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * One cancellable JDK HTTPS exchange with a bounded body.
 *
 * <p>The request timeout covers connect remainder, headers and complete body
 * consumption. Overflow cancels the subscription instead of draining.
 */
final class JdkHttpExchange {
    static final int MAX_BODY_BYTES = 8_192;

    private JdkHttpExchange() {
    }

    static WireResponse send(HttpClient client, PreparedCall<?> call, String serviceToken, Duration requestTimeout)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(call.target())
            .timeout(requestTimeout)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
            .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (call.body().isPresent()) {
            builder.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            builder.method(call.call().method().name(), HttpRequest.BodyPublishers.ofByteArray(call.body().get()));
        } else {
            builder.method(call.call().method().name(), HttpRequest.BodyPublishers.noBody());
        }
        if (call.call().auth() == DestinationCallAuth.DELEGATED) {
            builder.header(DelegatedAuthorizationTransport.HEADER, "Bearer " + call.delegatedIam().orElseThrow().compact());
        }
        HttpRequest request = builder.build();
        CompletableFuture<HttpResponse<Body>> future = client.sendAsync(request, new BoundedBodyHandler());
        try {
            HttpResponse<Body> response = future.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            Body body = response.body();
            byte[] bytes = body == null ? null : body.bytes();
            return new WireResponse(response.statusCode(), bytes, body != null && body.overflow(),
                response.headers().firstValue("Content-Type"));
        } catch (TimeoutException timeout) {
            future.cancel(true);
            throw timeout;
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            throw interrupted;
        } catch (CompletionException | ExecutionException failure) {
            throw unwrap(failure);
        } catch (CancellationException cancelled) {
            throw cancelled;
        }
    }

    static Exception unwrap(Exception failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        if (cause instanceof Exception exception) {
            return exception;
        }
        return failure;
    }

    static String transportKind(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof SSLException) {
                return "tls";
            }
            if (current instanceof HttpTimeoutException || current instanceof TimeoutException) {
                return "timeout";
            }
            current = current.getCause();
        }
        return "transport";
    }

    record WireResponse(int status, byte[] body, boolean overflow, Optional<String> contentType) {
    }

    record Body(byte[] bytes, boolean overflow) {
    }

    private static final class BoundedBodyHandler implements HttpResponse.BodyHandler<Body> {
        @Override
        public HttpResponse.BodySubscriber<Body> apply(HttpResponse.ResponseInfo responseInfo) {
            return new BoundedSubscriber();
        }
    }

    private static final class BoundedSubscriber implements HttpResponse.BodySubscriber<Body> {
        private final CompletableFuture<Body> future = new CompletableFuture<>();
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        private boolean overflow;

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (overflow) {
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
