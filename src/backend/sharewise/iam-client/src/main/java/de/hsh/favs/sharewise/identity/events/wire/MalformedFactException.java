package de.hsh.favs.sharewise.identity.events.wire;

/**
 * A received message violates the wire contract and can never be processed (P9.3a, D2).
 *
 * <p>Consumers treat it as a permanent failure and dead-letter the message; it is never retried.
 */
public final class MalformedFactException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    public MalformedFactException(String message) {
        super(message);
    }
}
