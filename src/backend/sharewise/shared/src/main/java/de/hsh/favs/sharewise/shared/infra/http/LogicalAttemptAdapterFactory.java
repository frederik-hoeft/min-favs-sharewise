package de.hsh.favs.sharewise.shared.infra.http;

/** Exactly one adapter turns the attempt chain into a logical call. */
@FunctionalInterface
public interface LogicalAttemptAdapterFactory {
    LogicalDispatch create(HttpDestination destination, DestinationBinding binding, AttemptDispatch attempts);
}
