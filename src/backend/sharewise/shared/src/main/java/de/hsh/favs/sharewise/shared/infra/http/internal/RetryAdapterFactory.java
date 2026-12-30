package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterFactory;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;

final class RetryAdapterFactory implements LogicalAttemptAdapterFactory {
    @Override
    public LogicalDispatch create(HttpDestination destination, DestinationBinding binding, AttemptDispatch attempts) {
        return new RetryHandler(destination, attempts);
    }
}
