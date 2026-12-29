package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;

/** Logical-call wrapper. {@code next} is always the adapter or an inner logical handler. */
interface LogicalHandlerFactory {
    String id();

    int priority();

    LogicalDispatch create(HttpDestination destination, LogicalDispatch next);
}
