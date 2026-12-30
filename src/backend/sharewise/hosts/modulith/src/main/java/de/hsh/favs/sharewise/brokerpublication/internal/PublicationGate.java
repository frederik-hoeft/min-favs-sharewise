package de.hsh.favs.sharewise.brokerpublication.internal;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Whether facts may be sent to the broker right now (P9.3a, D1/D5).
 *
 * <p>A closed gate never drops a fact: the externalizer stays registered, so every committed
 * fact keeps its registry obligation, and the transport fails the attempt without sending. The
 * externalized resubmitter delivers the backlog once the gate is open.
 */
public final class PublicationGate {

    private final AtomicBoolean open;

    PublicationGate(boolean open) {
        this.open = new AtomicBoolean(open);
    }

    public boolean isOpen() {
        return open.get();
    }

    public void open() {
        open.set(true);
    }

    public void close() {
        open.set(false);
    }
}
