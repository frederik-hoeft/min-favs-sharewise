package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import java.net.URI;
import java.util.List;

/** Test-only compositions of {@link InterServiceHttpClients}. */
final class InterServiceDispatchFixtures {
    private InterServiceDispatchFixtures() {
    }

    static InterServiceHttpClient retryWithoutBreaker(InterServiceHttpsFixture https) {
        HttpDestination endpoint = new HttpDestination(
            InterServiceHttpsFixture.GROUPS,
            URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups",
            false,
            InterServiceHttpsFixture.testResilience());
        return https.register(InterServiceHttpClients.create(
            List.of(endpoint),
            InterServiceHttpsFixture.FINANCE,
            https.serviceLeaf.signing(
                https.credentialCa.trust(JwtSignerPolicy.service(InterServiceHttpsFixture.FINANCE.principal())),
                InterServiceHttpsFixture.CLOCK),
            https.trustFile,
            InterServiceHttpsFixture.CLOCK,
            List.of(),
            HttpMiddlewareTemplateSupport.retryWithoutBreaker(HttpMiddlewareTemplates.STANDALONE)));
    }
}
