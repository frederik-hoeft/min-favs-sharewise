package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.http.internal.DefaultDestinationHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.internal.ServiceAudienceSigner;
import de.hsh.favs.sharewise.shared.infra.http.internal.TlsContexts;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Host composition entry for destination-scoped authenticated HTTP.
 *
 * <p>Calling hosts register a {@link DestinationHttpClient} bean from this factory.
 * Verification-only classpaths omit it. Do not import the {@code internal} package.
 */
public final class DestinationHttpClients {
    private DestinationHttpClients() {
    }

    public static DestinationHttpClient create(
        List<DestinationEndpoint> endpoints,
        ServiceIdentity identity,
        JwtSignatureService signatures,
        Path transportTrustAnchor,
        ObjectProvider<DirectUserCredentialSource> userCredentials,
        Clock clock
    ) {
        return new DefaultDestinationHttpClient(
            endpoints,
            new ServiceAudienceSigner(identity, signatures, clock),
            TlsContexts.fromTrustAnchorPem(transportTrustAnchor),
            userCredentials,
            clock);
    }
}
