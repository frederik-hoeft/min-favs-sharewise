package de.hsh.favs.sharewise.shared.infra.http;

/** Per-call authentication intent. Destination capability cannot silently drop IAM proof. */
public enum InterServiceCallAuth {
    SERVICE_ONLY,
    DELEGATED
}
