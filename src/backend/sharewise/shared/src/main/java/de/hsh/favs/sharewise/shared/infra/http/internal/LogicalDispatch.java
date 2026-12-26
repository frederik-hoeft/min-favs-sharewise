package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.result.Result;

/**
 * Continuation for one logical outbound call, including retries.
 */
@FunctionalInterface
interface LogicalDispatch {
    <T> Result<T, DestinationHttpFailure> dispatch(PreparedCall<T> call);
}
