package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Opaque local rejection from a {@link PreExecutionGuard}.
 *
 * <p>{@link #code()} is a stable diagnostic. {@link #toException()} is owned by
 * the guard's infrastructure; the HTTP client throws it and does not map it to
 * an {@link InterServiceHttpFailure}.
 */
public interface GuardRejection {
    String code();

    RuntimeException toException();
}
