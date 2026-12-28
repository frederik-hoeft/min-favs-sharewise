package de.hsh.favs.sharewise.shared.infra.http.internal;

/**
 * Continuation for one network attempt, including breaker permission.
 */
@FunctionalInterface
interface AttemptDispatch {
    <T> AttemptOutcome<T> attempt(PreparedCall<T> call);
}
