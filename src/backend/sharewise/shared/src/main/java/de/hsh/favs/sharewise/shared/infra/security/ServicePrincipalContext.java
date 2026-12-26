package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Optional;

/**
 * Admitted Service Principal for the current application operation.
 *
 * <p>Empty when the caller is an anonymous or direct IAM user. Present for
 * service-only and delegated admission. Presence is not a business permission.
 */
public interface ServicePrincipalContext {

    /** Independently authenticated logical service and certified deployment, if any. */
    Optional<ServiceIdentity> service();

    /** Returns the admitted service identity or fails when none is present. */
    default ServiceIdentity requireService() {
        return service().orElseThrow(() -> new IllegalStateException("No admitted Service Principal"));
    }
}
