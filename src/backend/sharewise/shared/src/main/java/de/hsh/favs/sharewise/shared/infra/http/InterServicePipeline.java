package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Published factory sets for destination dispatch.
 *
 * <p>{@link #AUTHORITY} is the default used by {@link InterServiceHttpClients#create}.
 * {@link #SERVICE_DELIVERY} omits retry and circuit-breaker handlers.
 */
public enum InterServicePipeline {
    AUTHORITY,
    SERVICE_DELIVERY
}
