package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;
import java.util.Optional;

/**
 * Typed outbound HTTP outcome that is not a successful mapped body.
 *
 * <p>The shared client reports {@link Unavailable} with the wire status and a
 * validated problem {@code code} when present. Typed authority adapters
 * construct {@link Denied} after they have established an authoritative user
 * or membership decision. Neither value includes compact credentials or
 * signing material.
 *
 * <p>{@link Unavailable#reason()} is a stable, non-sensitive diagnostic code
 * for logs and tests. Shared HTTP uses short snake_case values such as
 * {@code timeout}, {@code tls}, {@code transport}, {@code local},
 * {@code http_error}, {@code redirect}, {@code unauthorized}, {@code bulkhead},
 * {@code circuit_open}, {@code signing}, {@code preparation},
 * {@code interrupted}, {@code retarget}, {@code delegation_forbidden} and
 * {@code delegation_missing}. A {@link ResponseContract#readSuccess} error
 * becomes that reason unchanged. Reasons never include credentials, bodies,
 * identities or exception messages.
 */
public sealed interface InterServiceHttpFailure {

    DestinationId destination();

    static Denied denied(DestinationId destination, int status) {
        return new Denied(destination, status, Optional.empty());
    }

    static Denied denied(DestinationId destination, int status, String problemCode) {
        return new Denied(destination, status, Optional.of(problemCode));
    }

    static Unavailable unavailable(DestinationId destination, String reason) {
        return new Unavailable(destination, reason, Optional.empty(), Optional.empty());
    }

    static Unavailable unavailable(DestinationId destination, String reason, int status) {
        return new Unavailable(destination, reason, Optional.of(status), Optional.empty());
    }

    static Unavailable unavailable(DestinationId destination, String reason, int status, String problemCode) {
        return new Unavailable(destination, reason, Optional.of(status), Optional.of(problemCode));
    }

    record Denied(DestinationId destination, int status, Optional<String> problemCode)
            implements InterServiceHttpFailure {
        public Denied {
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(problemCode, "problemCode");
            if (status < 400 || status > 499) {
                throw new IllegalArgumentException("Denied requires an HTTP 4xx status");
            }
        }
    }

    record Unavailable(DestinationId destination, String reason, Optional<Integer> status,
            Optional<String> problemCode) implements InterServiceHttpFailure {
        public Unavailable {
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(problemCode, "problemCode");
            if (reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
        }
    }
}
