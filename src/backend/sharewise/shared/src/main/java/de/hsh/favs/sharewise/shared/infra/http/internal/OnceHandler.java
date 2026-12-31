package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;

/** Single invocation of the attempt chain. */
final class OnceHandler implements LogicalDispatch {
    private final AttemptDispatch attempts;

    OnceHandler(AttemptDispatch attempts) {
        this.attempts = Objects.requireNonNull(attempts, "attempts");
    }

    @Override
    public <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call) {
        return attempts.attempt(call).result();
    }
}
