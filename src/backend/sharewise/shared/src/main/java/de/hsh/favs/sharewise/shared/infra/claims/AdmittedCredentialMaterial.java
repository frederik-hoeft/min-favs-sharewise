package de.hsh.favs.sharewise.shared.infra.claims;

import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.util.Optional;

/**
 * Read-only dictionary of original compact credentials from this operation's admission.
 *
 * <p>Material is populated only from successfully admitted HTTP-presented credentials.
 * Lookup uses the admitted origin (including mediator provenance) or the issuer-qualified
 * credential reference. Ambiguous keys fail closed. Absence means that credential has
 * no retained bearer, not that admission failed.
 */
public interface AdmittedCredentialMaterial {

    /**
     * Original compact credential for an exact admitted origin.
     *
     * @param origin finalized provenance from this operation's evidence
     * @return the unique retained bearer, or empty when that origin has no material
     * @throws IllegalStateException when more than one bearer matches the origin
     */
    Optional<OpaqueCredential> find(ClaimOrigin origin);

    /**
     * Original compact credential for an issuer-qualified credential id.
     *
     * @param reference issuer, profile and credential id from admitted evidence
     * @return the unique retained bearer, or empty when that reference has no material
     * @throws IllegalStateException when more than one bearer matches the reference
     */
    Optional<OpaqueCredential> find(CredentialReference reference);
}
