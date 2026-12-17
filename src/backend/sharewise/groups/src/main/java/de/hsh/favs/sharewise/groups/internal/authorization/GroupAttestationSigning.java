package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import java.util.Objects;
import java.util.Optional;

/** Private signing capability, only available to the Groups authority. */
record GroupAttestationSigning(Optional<JwtCredentialCodec> codec) {
    GroupAttestationSigning { Objects.requireNonNull(codec); }
}
