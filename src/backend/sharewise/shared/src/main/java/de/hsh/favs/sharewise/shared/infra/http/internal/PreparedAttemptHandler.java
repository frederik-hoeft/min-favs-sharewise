package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.http.HttpRequest;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One attempt: sign, exchange, then classify the completed response.
 */
final class PreparedAttemptHandler implements AttemptDispatch {
    private final HttpDestination endpoint;
    private final RequestPreparation preparation;
    private final JdkHttpExchange transport;
    private final ResponseProcessor responses;
    private final AtomicBoolean closed;

    PreparedAttemptHandler(
            HttpDestination endpoint,
            RequestPreparation preparation,
            JdkHttpExchange transport,
            ResponseProcessor responses,
            AtomicBoolean closed) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.preparation = Objects.requireNonNull(preparation, "preparation");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.responses = Objects.requireNonNull(responses, "responses");
        this.closed = Objects.requireNonNull(closed, "closed");
    }

    @Override
    public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
        PreparedCall<T> prepared = PreparedCall.require(call);
        if (closed.get()) {
            return local("local", null);
        }
        String serviceToken;
        try {
            serviceToken = preparation.serviceToken();
        } catch (RuntimeException signing) {
            return local("signing", signing);
        }
        if (closed.get()) {
            return local("local", null);
        }
        HttpRequest request;
        try {
            request = preparation.httpRequest(prepared, serviceToken);
        } catch (RuntimeException preparationFailure) {
            return local("preparation", preparationFailure);
        }
        if (closed.get()) {
            return local("local", null);
        }
        JdkHttpExchange.WireResponse wire;
        try {
            wire = transport.send(request);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return local("interrupted", interrupted);
        } catch (Exception failure) {
            if (closed.get()) {
                return local("local", failure);
            }
            JdkHttpExchange.Failure kind = JdkHttpExchange.Failure.classify(failure);
            return new AttemptOutcome<>(
                Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), kind.reason())),
                kind.breaker(),
                kind.retry(),
                false,
                failure);
        }
        try {
            return responses.classify(endpoint.id(), prepared.contract(), wire);
        } catch (RuntimeException invalid) {
            return new AttemptOutcome<>(
                Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), "http_error", wire.status())),
                AttemptOutcome.BreakerClass.FAILURE,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false,
                invalid);
        }
    }

    private <T> AttemptOutcome<T> local(String reason, Throwable cause) {
        return new AttemptOutcome<>(
            Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), reason)),
            AttemptOutcome.BreakerClass.NEUTRAL,
            AttemptOutcome.RetryClass.NOT_RETRYABLE,
            false,
            cause);
    }
}
