package de.hsh.favs.sharewise.identity.internal;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import java.util.Objects;

/** Immutable profile and public Credential Signing CA trust shared by verifier and authority. */
public record IamPrimaryTrust(JwtCredentialProfile profile, PkixTrust trust) {
    public IamPrimaryTrust {
        Objects.requireNonNull(profile);
        Objects.requireNonNull(trust);
    }
}
