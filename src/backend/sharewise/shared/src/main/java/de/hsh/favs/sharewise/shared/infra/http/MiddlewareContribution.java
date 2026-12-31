package de.hsh.favs.sharewise.shared.infra.http;

import java.util.List;
import java.util.Objects;

/**
 * Explicit registration bundle. Spring does not flatten a {@code List}-valued
 * bean into individual registration beans.
 */
public record MiddlewareContribution(
    List<LogicalHandlerRegistration> logical,
    List<LogicalAttemptAdapterRegistration> adapters,
    List<AttemptHandlerRegistration> attempts
) {
    public MiddlewareContribution {
        logical = List.copyOf(Objects.requireNonNull(logical, "logical"));
        adapters = List.copyOf(Objects.requireNonNull(adapters, "adapters"));
        attempts = List.copyOf(Objects.requireNonNull(attempts, "attempts"));
    }
}
