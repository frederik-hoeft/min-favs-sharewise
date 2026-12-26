package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.util.Objects;

/** Exact origin and opaque compact value retained from one successful admission. */
record RetainedCredential(ClaimOrigin origin, OpaqueCredential compact) {
    RetainedCredential {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(compact, "compact");
    }
}
