package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;

final class OnceAdapterFactory implements LogicalAttemptAdapterFactory {
    static final String ID = "once";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public LogicalDispatch create(HttpDestination destination, AttemptDispatch attempts) {
        return new OnceHandler(attempts);
    }
}
