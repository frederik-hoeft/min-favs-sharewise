package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import java.util.Optional;

/** Attempt wrapper or terminal. The factory enforces whether {@code next} must be present. */
interface AttemptHandlerFactory {
    String id();

    int priority();

    AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next);
}
