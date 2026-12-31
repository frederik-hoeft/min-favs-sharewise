package de.hsh.favs.sharewise.shared.infra.http;

/** Continuation for one network attempt, including breaker permission. */
@FunctionalInterface
public interface AttemptDispatch {
    <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call);
}
