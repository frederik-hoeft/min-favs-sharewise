package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import java.util.List;
import java.util.Optional;

final class AttemptGateHandlerFactory implements AttemptHandlerFactory {
    static final String ID = "gate";
    static final int PRIORITY = 0;

    private final List<PreExecutionGuard> guards;

    AttemptGateHandlerFactory(List<PreExecutionGuard> guards) {
        this.guards = List.copyOf(guards);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
        return new AttemptGateHandler(destination.id(), guards,
            next.orElseThrow(() -> new IllegalStateException("Attempt gate requires next")));
    }
}
