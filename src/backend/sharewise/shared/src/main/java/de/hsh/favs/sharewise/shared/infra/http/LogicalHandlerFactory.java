package de.hsh.favs.sharewise.shared.infra.http;

/** Logical-call wrapper. {@code next} is always the adapter or an inner logical handler. */
@FunctionalInterface
public interface LogicalHandlerFactory {
    LogicalDispatch create(HttpDestination destination, DestinationBinding binding, LogicalDispatch next);
}
