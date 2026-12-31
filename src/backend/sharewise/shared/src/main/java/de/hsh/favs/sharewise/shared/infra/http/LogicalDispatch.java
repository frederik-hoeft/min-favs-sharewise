package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.result.Result;

/** Continuation for one logical outbound call, including retries. */
@FunctionalInterface
public interface LogicalDispatch {
    <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call);
}
