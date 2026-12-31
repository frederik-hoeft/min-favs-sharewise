package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Read-only view of one outbound call for middleware wrappers.
 *
 * <p>Wrappers observe the public {@link InterServiceCall} (method, path, safety,
 * auth intent and original body DTO). Captured credential material, serialized
 * bytes and the response contract stay unpublished. Wrappers must pass the same
 * instance to {@code next}; replacing the view object is not supported.
 */
public interface InterServiceDispatchCall<T> {
    HttpDestination destination();

    InterServiceCall call();

    int attempts();
}
