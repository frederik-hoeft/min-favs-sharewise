package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerFactory;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import java.util.Optional;

final class PreparedAttemptHandlerFactory implements AttemptHandlerFactory {
    @Override
    public AttemptDispatch create(HttpDestination destination, DestinationBinding binding,
            Optional<AttemptDispatch> next) {
        if (next.isPresent()) {
            throw new IllegalStateException("Prepared attempt is terminal");
        }
        if (!(binding instanceof DestinationResources resources)) {
            throw new IllegalStateException("Prepared attempt requires destination resources");
        }
        return new PreparedAttemptHandler(destination, resources.preparation(), resources.transport(),
            resources.responses(), resources.closedFlag());
    }
}
