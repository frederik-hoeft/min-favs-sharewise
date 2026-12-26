package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.http.HttpRequest;
import java.util.Objects;

/**
 * One attempt: sign, exchange, then classify the completed response.
 */
final class PreparedAttemptHandler implements AttemptDispatch {
    private final DestinationEndpoint endpoint;
    private final RequestPreparation preparation;
    private final JdkHttpExchange transport;
    private final ResponseProcessor responses;

    PreparedAttemptHandler(
            DestinationEndpoint endpoint,
            RequestPreparation preparation,
            JdkHttpExchange transport,
            ResponseProcessor responses) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.preparation = Objects.requireNonNull(preparation, "preparation");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.responses = Objects.requireNonNull(responses, "responses");
    }

    @Override
    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
        try {
            String serviceToken;
            try {
                serviceToken = preparation.serviceToken();
            } catch (RuntimeException signing) {
                return new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "signing")),
                    AttemptOutcome.BreakerClass.NEUTRAL,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE,
                    false,
                    signing);
            }
            HttpRequest request = preparation.httpRequest(call, serviceToken);
            JdkHttpExchange.WireResponse wire = transport.send(request);
            try {
                return responses.classify(endpoint.id(), call.contract(), wire);
            } catch (RuntimeException invalid) {
                return new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "http_error", wire.status())),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE,
                    false,
                    invalid);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new AttemptOutcome<>(
                Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "interrupted")),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false,
                interrupted);
        } catch (Exception failure) {
            String kind = JdkHttpExchange.transportKind(failure);
            AttemptOutcome.BreakerClass breakerClass = "timeout".equals(kind) || "tls".equals(kind)
                || "transport".equals(kind)
                ? AttemptOutcome.BreakerClass.FAILURE
                : AttemptOutcome.BreakerClass.NEUTRAL;
            AttemptOutcome.RetryClass retry = ("timeout".equals(kind) || "transport".equals(kind))
                ? AttemptOutcome.RetryClass.RETRYABLE
                : AttemptOutcome.RetryClass.NOT_RETRYABLE;
            return new AttemptOutcome<>(
                Result.err(DestinationHttpFailure.unavailable(endpoint.id(), kind)),
                breakerClass,
                retry,
                false,
                failure);
        }
    }
}
