package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Optional;

/** Maps an ordinary upstream status to retry and breaker classification. */
final class HttpStatusOutcome {
    private HttpStatusOutcome() {
    }

    static <T> AttemptOutcome<T> of(DestinationId destination, int status, Optional<String> problemCode) {
        if (status >= 300 && status < 400) {
            return unavailable(destination, "redirect", status, Optional.empty(),
                AttemptOutcome.BreakerClass.FAILURE, AttemptOutcome.RetryClass.NOT_RETRYABLE);
        }
        if (status == 502 || status == 503 || status == 504) {
            return unavailable(destination, "http_error", status, problemCode,
                AttemptOutcome.BreakerClass.FAILURE, AttemptOutcome.RetryClass.RETRYABLE);
        }
        if (status == 401) {
            return unavailable(destination, "unauthorized", status, problemCode,
                AttemptOutcome.BreakerClass.NEUTRAL, AttemptOutcome.RetryClass.NOT_RETRYABLE);
        }
        if (status >= 400 && status < 500) {
            return unavailable(destination, "http_error", status, problemCode,
                AttemptOutcome.BreakerClass.NEUTRAL, AttemptOutcome.RetryClass.NOT_RETRYABLE);
        }
        return unavailable(destination, "http_error", status, problemCode,
            AttemptOutcome.BreakerClass.FAILURE, AttemptOutcome.RetryClass.NOT_RETRYABLE);
    }

    static <T> AttemptOutcome<T> protocol(DestinationId destination, int status) {
        return unavailable(destination, "http_error", status, Optional.empty(),
            AttemptOutcome.BreakerClass.FAILURE, AttemptOutcome.RetryClass.NOT_RETRYABLE);
    }

    private static <T> AttemptOutcome<T> unavailable(
            DestinationId destination, String reason, int status, Optional<String> problemCode,
            AttemptOutcome.BreakerClass breaker, AttemptOutcome.RetryClass retry) {
        InterServiceHttpFailure.Unavailable failure = problemCode.isPresent()
            ? InterServiceHttpFailure.unavailable(destination, reason, status, problemCode.get())
            : InterServiceHttpFailure.unavailable(destination, reason, status);
        return new AttemptOutcome<>(Result.err(failure), breaker, retry, false);
    }
}
