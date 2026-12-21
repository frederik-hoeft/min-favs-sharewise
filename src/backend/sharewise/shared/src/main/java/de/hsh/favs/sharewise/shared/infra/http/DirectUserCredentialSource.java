package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.util.Optional;

/**
 * Optional operation-local source of a directly presented IAM compact credential.
 *
 * <p>Empty when the caller is anonymous, service-only, or already mediated.
 * Shared HTTP never re-signs or re-delegates a user token.
 */
public interface DirectUserCredentialSource {
    Optional<OpaqueCredential> directIamCredential();
}
