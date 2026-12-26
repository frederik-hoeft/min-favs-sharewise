package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Whether a failed call may be retried inside the remaining deadline.
 *
 * <p>{@link #REPLAY_SAFE} is for read-only verification. {@link #UNCERTAIN}
 * covers writes and any call whose effect at the destination is unknown.
 */
public enum DestinationCallSafety {
    REPLAY_SAFE,
    UNCERTAIN
}
