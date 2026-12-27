package de.hsh.favs.sharewise.testsupport.remote;

import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.transactions.ActiveTransactionPreExecutionGuard;
import de.hsh.favs.sharewise.testsupport.http.CountingInterServiceHttpClient;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

/**
 * One remote destination's HTTPS client wiring for a single E2E scenario.
 *
 * <p>Bind after the peer servlet starts, then register this instance as a
 * Spring singleton so the consumer context can open the client.
 */
public final class RemoteDestinationBinding {
    private final ServiceIdentity identity;
    private final DestinationId destination;
    private final String audience;
    private final AtomicInteger dispatches = new AtomicInteger();
    private URI base;
    private Path transportTrust;
    private CredentialCertificates.Issued leaf;
    private CredentialCertificates.Authority credentialCa;

    public RemoteDestinationBinding(ServiceIdentity identity, DestinationId destination, String audience) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.destination = Objects.requireNonNull(destination, "destination");
        this.audience = Objects.requireNonNull(audience, "audience");
    }

    public void bind(URI base, Path transportTrust, CredentialCertificates.Issued leaf,
            CredentialCertificates.Authority credentialCa) {
        this.base = Objects.requireNonNull(base, "base");
        this.transportTrust = Objects.requireNonNull(transportTrust, "transportTrust");
        this.leaf = Objects.requireNonNull(leaf, "leaf");
        this.credentialCa = Objects.requireNonNull(credentialCa, "credentialCa");
        dispatches.set(0);
    }

    public void bind(IntegrationTestContext servlet, Path transportTrust, CredentialCertificates.Issued leaf,
            CredentialCertificates.Authority credentialCa) {
        int port = ((ServletWebServerApplicationContext) servlet.context()).getWebServer().getPort();
        bind(URI.create("https://localhost:" + port), transportTrust, leaf, credentialCa);
    }

    public URI base() {
        return base;
    }

    public int dispatches() {
        return dispatches.get();
    }

    public void resetDispatches() {
        dispatches.set(0);
    }

    public InterServiceHttpClient openClient(ObjectProvider<DirectUserCredentialSource> userCredentials) {
        InterServiceHttpClient delegate = DestinationHttpClients.create(
                List.of(DestinationEndpoint.of(destination, base, audience, true)),
                identity,
                leaf.signer(credentialCa.trust(JwtSignerPolicy.service(identity.principal())), Clock.systemUTC()),
                transportTrust,
                userCredentials,
                Clock.systemUTC(),
                List.of(new ActiveTransactionPreExecutionGuard()));
        return new CountingInterServiceHttpClient(delegate, dispatches);
    }
}
