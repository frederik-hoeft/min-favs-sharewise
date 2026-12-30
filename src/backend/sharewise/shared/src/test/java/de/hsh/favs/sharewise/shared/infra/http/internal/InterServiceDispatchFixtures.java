package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.ObjectProvider;

/** Test-only compositions of {@link DefaultInterServiceHttpClient}. */
final class InterServiceDispatchFixtures {
    private InterServiceDispatchFixtures() {
    }

    static InterServiceHttpClient retryWithoutBreaker(InterServiceHttpsFixture https) {
        List<PreExecutionGuard> guards = List.of();
        ServiceAudienceSigner signer = new ServiceAudienceSigner(
            InterServiceHttpsFixture.FINANCE,
            https.serviceLeaf.signing(
                https.credentialCa.trust(JwtSignerPolicy.service(InterServiceHttpsFixture.FINANCE.principal())),
                InterServiceHttpsFixture.CLOCK),
            InterServiceHttpsFixture.CLOCK);
        SSLContext trust = TlsContexts.fromTrustAnchorPem(https.trustFile);
        HttpDestination endpoint = new HttpDestination(
            InterServiceHttpsFixture.GROUPS,
            URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups",
            false,
            InterServiceHttpsFixture.testResilience());
        ObjectProvider<DirectUserCredentialSource> credentials =
            InterServiceHttpsFixture.provider(() -> Optional::empty);
        return https.register(new DefaultInterServiceHttpClient(
            List.of(endpoint), signer, trust, credentials, guards,
            destination -> new DestinationRuntime(destination, trust, signer, guards,
                new RetryAdapterFactory(), List.of())));
    }
}
