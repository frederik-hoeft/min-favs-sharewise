package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.CompletedHttpResponse;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Optional;

/**
 * Ordered response pipeline: wire protocol, 2xx caller contract, 3xx redirect,
 * problem decode, denial, then remaining status classification. The order is
 * fixed at this composition, not discovered by DI.
 */
final class ResponseProcessor {
    <T> AttemptOutcome<T> classify(
            DestinationId destination, ResponseContract<T> contract, JdkHttpExchange.WireResponse wire) {
        int status = wire.status();
        if (WireMetadata.protocolViolation(wire)) {
            return HttpStatusOutcome.protocol(destination, status);
        }
        if (status >= 200 && status < 300) {
            CompletedHttpResponse response = new CompletedHttpResponse(
                status, WireMetadata.contentType(wire.contentType()), wire.body());
            Result<T, String> parsed = contract.readSuccess(response);
            return switch (parsed) {
                case Result.Ok<T, String>(T value) -> new AttemptOutcome<>(
                    Result.ok(value), AttemptOutcome.BreakerClass.SUCCESS,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
                case Result.Err<T, String>(String reason) -> new AttemptOutcome<>(
                    Result.err(InterServiceHttpFailure.unavailable(destination, reason, status)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
            };
        }
        if (status >= 300 && status < 400) {
            return HttpStatusOutcome.of(destination, status, Optional.empty());
        }
        ProblemDecoder.ProblemDocument problem = ProblemDecoder.read(wire);
        if (problem instanceof ProblemDecoder.ProblemDocument.Malformed) {
            return HttpStatusOutcome.protocol(destination, status);
        }
        Optional<String> problemCode = problem instanceof ProblemDecoder.ProblemDocument.Valid valid
            ? valid.code()
            : Optional.empty();
        Optional<InterServiceHttpFailure.Denied> denied = contract.denial(destination, status, problemCode);
        if (denied.isPresent()) {
            return new AttemptOutcome<>(
                Result.err(denied.get()), AttemptOutcome.BreakerClass.SUCCESS,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
        }
        return HttpStatusOutcome.of(destination, status, problemCode);
    }
}
