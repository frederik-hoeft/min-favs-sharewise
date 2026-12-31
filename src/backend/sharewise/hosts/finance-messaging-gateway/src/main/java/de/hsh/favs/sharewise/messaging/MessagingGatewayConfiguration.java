package de.hsh.favs.sharewise.messaging;

import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClients;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import de.hsh.favs.sharewise.shared.infra.security.ReloadingJwtSigner;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the transport-neutral delivery core with the shared inter-service HTTPS client and the
 * gateway's reloading Service JWT signer (D1, D8, INV-6). Missing or invalid trust anchors or
 * signing material fail startup.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MessagingGatewayProperties.class)
public class MessagingGatewayConfiguration {

    static final String PRINCIPAL = "finance-messaging-gateway";
    private static final Duration SIGNER_REFRESH = Duration.ofMinutes(2);

    @Bean
    StrictGroupFactDecoder strictGroupFactDecoder() {
        return new StrictGroupFactDecoder();
    }

    @Bean(destroyMethod = "close")
    InterServiceHttpClient financeProjectionTransport(MessagingGatewayProperties properties) {
        return transport(properties.financeBaseUrl(), properties.transportTrustAnchorFile(), properties.credential(),
                properties.connectTimeout(), properties.requestTimeout(), properties.broker().concurrency());
    }

    @Bean
    FinanceProjectionHttpClient financeProjectionHttpClient(InterServiceHttpClient financeProjectionTransport) {
        return new FinanceProjectionHttpClient(financeProjectionTransport);
    }

    @Bean
    ProjectionDeliveryService projectionDeliveryService(
            StrictGroupFactDecoder decoder,
            FinanceProjectionHttpClient httpClient,
            MeterRegistry meterRegistry) {
        return new ProjectionDeliveryService(decoder, httpClient, meterRegistry);
    }

    /** One attempt per delivery without a breaker: RabbitMQ owns the retries (D3, INV-1). */
    public static InterServiceHttpClient transport(URI financeBaseUrl, Path transportTrustAnchor,
            MessagingGatewayProperties.Credential credential, Duration connectTimeout, Duration requestTimeout,
            int concurrency) {
        Clock clock = Clock.systemUTC();
        PkixTrust trust = new PkixTrust(PkixCertificates.readPem(credential.trustAnchorFile()),
                JwtSignerPolicy.service(PRINCIPAL));
        JwtSignatureService signer = new ReloadingJwtSigner(trust, credential.signingCertificateFile(),
                credential.signingKeyFile(), SIGNER_REFRESH, clock);
        requireCertifiedDeployment(credential);
        DestinationResiliencePolicy limits = DestinationResiliencePolicy.defaults()
                .withConnectTimeout(connectTimeout)
                .withRequestTimeout(requestTimeout)
                // The caller bounds its concurrency. Attempts that outlive a lost broker connection
                // must not take the permits of the deliveries received after reconnecting.
                .withBulkheadPermits(2 * concurrency)
                .withWorkers(Math.max(32, 2 * concurrency));
        HttpDestination finance = new HttpDestination(FinanceProjectionHttpClient.DESTINATION,
                financeBaseUrl, FinanceProjectionHttpClient.AUDIENCE, false, limits);
        return InterServiceHttpClients.create(List.of(finance), new ServiceIdentity(PRINCIPAL, credential.deployment()),
                signer, transportTrustAnchor, clock, List.of(),
                HttpMiddlewareTemplates.delivery(InterServiceClientName.of("finance-projection")));
    }

    /** Otherwise the gateway would become ready although it cannot sign a single request. */
    private static void requireCertifiedDeployment(MessagingGatewayProperties.Credential credential) {
        String certified = PkixCertificates.signerName(
                PkixCertificates.readPem(credential.signingCertificateFile()).getFirst()).deployment();
        if (!certified.equals(credential.deployment())) {
            throw new IllegalStateException("credential.deployment is '" + credential.deployment()
                    + "', but the signing certificate names '" + certified + "'");
        }
    }
}
