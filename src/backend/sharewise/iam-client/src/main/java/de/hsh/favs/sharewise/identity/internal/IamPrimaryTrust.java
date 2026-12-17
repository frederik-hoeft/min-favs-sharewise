package de.hsh.favs.sharewise.identity.internal;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtEcKey;
import java.util.List;
import java.util.Objects;

/** Immutable profile and public trust shared by the verifier and an explicitly selected authority. */
public record IamPrimaryTrust(JwtCredentialProfile profile, List<JwtEcKey> keys) {
    public IamPrimaryTrust {
        Objects.requireNonNull(profile);
        keys = List.copyOf(keys);
    }
}
