package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Published factory sets for destination dispatch.
 *
 * <p>{@link #AUTHORITY} is the default used by {@link InterServiceHttpClients#create}:
 * bulkhead, retry or once from {@code maxRetries}, attempt gate, circuit breaker,
 * prepared attempt.
 *
 * <p>{@link #SERVICE_DELIVERY} is bulkhead, once adapter, attempt gate and prepared
 * attempt. It omits the retry and circuit-breaker factories; unused retry and
 * breaker policy slices are ignored. Diagnostics report {@code breaker=none}.
 */
public enum InterServicePipeline {
    AUTHORITY,
    SERVICE_DELIVERY
}
