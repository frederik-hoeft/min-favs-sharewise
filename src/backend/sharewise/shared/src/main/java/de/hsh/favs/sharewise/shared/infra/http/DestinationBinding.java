package de.hsh.favs.sharewise.shared.infra.http;

import java.util.List;

/**
 * Wrapper-safe per-destination collaborators supplied at handler creation.
 *
 * <p>Transport, request preparation, signer material and diagnostic sinks are
 * not part of this view; unpublished factories receive those internally.
 */
public interface DestinationBinding {
    InterServiceClientName client();

    List<PreExecutionGuard> guards();

    boolean closed();
}
