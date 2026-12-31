package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerFactory;
import java.util.concurrent.Semaphore;

final class BulkheadHandlerFactory implements LogicalHandlerFactory {
    @Override
    public LogicalDispatch create(HttpDestination destination, DestinationBinding binding, LogicalDispatch next) {
        Semaphore bulkhead = new Semaphore(destination.resilience().bulkhead().permits(), true);
        return new BulkheadHandler(destination.id(), bulkhead, next);
    }
}
