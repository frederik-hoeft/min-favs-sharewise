package de.hsh.favs.sharewise.messaging;

import java.util.Objects;

/**
 * Typed outcome of a single HTTP projection attempt from {@link FinanceProjectionHttpClient}.
 */
public sealed interface ProjectionAttemptResult
        permits ProjectionAttemptResult.Succeeded,
                ProjectionAttemptResult.HttpRejected,
                ProjectionAttemptResult.InvalidSuccessResponse,
                ProjectionAttemptResult.TransportFailure {

    record Succeeded(int httpStatus, String outcome) implements ProjectionAttemptResult {
        public Succeeded {
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    record HttpRejected(int httpStatus, String problemCode) implements ProjectionAttemptResult {
    }

    record InvalidSuccessResponse(int httpStatus, String reason) implements ProjectionAttemptResult {
        public InvalidSuccessResponse {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record TransportFailure(String reason) implements ProjectionAttemptResult {
        public TransportFailure {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
