package de.hsh.favs.sharewise.identity.internal;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.claims.AdmittedCredentialMaterial;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Direct IAM compact credentials come from this operation's admission, never from a mediator. */
@Component
final class OperationDirectUserCredentialSource implements DirectUserCredentialSource {
    private final ObjectProvider<IdentityContext> identity;
    private final ObjectProvider<AuthorizationContext> authorization;
    private final ObjectProvider<AdmittedCredentialMaterial> material;
    private final IamCredentialVerifier verifier;

    OperationDirectUserCredentialSource(ObjectProvider<IdentityContext> identity,
            ObjectProvider<AuthorizationContext> authorization,
            ObjectProvider<AdmittedCredentialMaterial> material,
            IamCredentialVerifier verifier) {
        this.identity = identity;
        this.authorization = authorization;
        this.material = material;
        this.verifier = verifier;
    }

    @Override
    public Optional<OpaqueCredential> directIamCredential() {
        IdentityContext caller = identity.getIfAvailable();
        if (caller == null || !caller.isAuthenticated() || caller.mediator().isPresent()) {
            return Optional.empty();
        }
        AuthorizationContext evidence = authorization.getIfAvailable();
        AdmittedCredentialMaterial tokens = material.getIfAvailable();
        if (evidence == null || tokens == null) {
            return Optional.empty();
        }
        de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile profile = verifier.requireCodec().profile();
        for (AuthorizationCredential credential : evidence.credentialsFrom(profile.issuer(), profile.name())) {
            if (credential.origin().mediator().isEmpty()) {
                return tokens.find(credential.origin());
            }
        }
        return Optional.empty();
    }
}
