package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerFactory;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import java.util.Optional;

final class AttemptGateHandlerFactory implements AttemptHandlerFactory {
    @Override
    public AttemptDispatch create(HttpDestination destination, DestinationBinding binding,
            Optional<AttemptDispatch> next) {
        return new AttemptGateHandler(destination.id(), binding.guards(),
            next.orElseThrow(() -> new IllegalStateException("Attempt gate requires next")));
    }
}
