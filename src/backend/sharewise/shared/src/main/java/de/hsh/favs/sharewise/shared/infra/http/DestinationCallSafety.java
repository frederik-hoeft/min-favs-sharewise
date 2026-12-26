package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Whether a failed call may be retried by the shared HTTP facility.
 *
 * <p>{@link #REPLAY_SAFE} is for read-only verification, including GET and
 * explicitly marked verification POSTs. {@link #UNCERTAIN} covers writes and
 * any call whose effect at the destination is unknown.
 */
public enum DestinationCallSafety {
    REPLAY_SAFE,
    UNCERTAIN
}
