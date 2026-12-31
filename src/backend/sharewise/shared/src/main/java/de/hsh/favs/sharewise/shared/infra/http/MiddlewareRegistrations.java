package de.hsh.favs.sharewise.shared.infra.http;

import java.util.List;
import java.util.Objects;

/** Resolved middleware registrations for one named client. */
public record MiddlewareRegistrations(
    List<LogicalHandlerRegistration> logical,
    LogicalAttemptAdapterRegistration adapter,
    List<AttemptHandlerRegistration> attempts
) {
    public MiddlewareRegistrations {
        logical = List.copyOf(Objects.requireNonNull(logical, "logical"));
        Objects.requireNonNull(adapter, "adapter");
        attempts = List.copyOf(Objects.requireNonNull(attempts, "attempts"));
    }
}
