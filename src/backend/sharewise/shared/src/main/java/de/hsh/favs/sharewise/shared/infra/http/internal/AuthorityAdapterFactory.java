package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterFactory;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;

/** Authority adapter: retry when {@code maxRetries >= 1}, otherwise once. */
final class AuthorityAdapterFactory implements LogicalAttemptAdapterFactory {
    @Override
    public LogicalDispatch create(HttpDestination destination, DestinationBinding binding, AttemptDispatch attempts) {
        if (destination.resilience().retry().maxRetries() >= 1) {
            return new RetryHandler(destination, attempts);
        }
        return new OnceHandler(attempts);
    }
}
