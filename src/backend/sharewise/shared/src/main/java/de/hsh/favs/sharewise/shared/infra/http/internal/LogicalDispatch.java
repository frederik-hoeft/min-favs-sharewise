package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.result.Result;

/**
 * Continuation for one logical outbound call, including retries.
 */
@FunctionalInterface
interface LogicalDispatch {
    <T> Result<T, InterServiceHttpFailure> dispatch(PreparedCall<T> call);
}
