package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;

/** Exactly one adapter turns the attempt chain into a logical call. */
interface LogicalAttemptAdapterFactory {
    String id();

    LogicalDispatch create(HttpDestination destination, AttemptDispatch attempts);
}
