package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import java.util.concurrent.Semaphore;

final class BulkheadHandlerFactory implements LogicalHandlerFactory {
    static final String ID = "bulkhead";
    static final int PRIORITY = 0;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public LogicalDispatch create(HttpDestination destination, LogicalDispatch next) {
        Semaphore bulkhead = new Semaphore(destination.resilience().bulkhead().permits(), true);
        return new BulkheadHandler(destination.id(), bulkhead, next);
    }
}
