package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Optional;

/** Attempt wrapper or terminal. The factory enforces whether {@code next} must be present. */
@FunctionalInterface
public interface AttemptHandlerFactory {
    AttemptDispatch create(HttpDestination destination, DestinationBinding binding, Optional<AttemptDispatch> next);
}
