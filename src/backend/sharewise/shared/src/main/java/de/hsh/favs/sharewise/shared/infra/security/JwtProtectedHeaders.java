package de.hsh.favs.sharewise.shared.infra.security;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jwt.SignedJWT;

/**
 * Untrusted protected-header inspection used only to select a locally configured profile.
 *
 * <p>A returned type never grants trust. Complete verification against that profile is mandatory.
 */
public final class JwtProtectedHeaders {
    private JwtProtectedHeaders() {
    }

    /**
     * Protected JOSE {@code typ} from a compact JWS.
     *
     * @param compact untrusted compact serialization
     * @return the protected type string
     * @throws JwtCredentialException when the token cannot be parsed or has no type
     */
    public static String tokenType(String compact) {
        try {
            SignedJWT parsed = SignedJWT.parse(compact);
            JOSEObjectType type = parsed.getHeader().getType();
            if (type == null) {
                throw new JwtCredentialException();
            }
            return type.getType();
        } catch (JwtCredentialException rejected) {
            throw rejected;
        } catch (Exception invalid) {
            throw new JwtCredentialException();
        }
    }
}
