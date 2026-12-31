package de.hsh.favs.sharewise.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLParameters;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the transport-neutral delivery core with fail-closed TLS (Spring Boot SSL bundle reload),
 * fail-closed Service Principal credential requirement, and bounded Micrometer metrics (D1, D8, INV-6).
 */
@Configuration
@EnableConfigurationProperties(MessagingGatewayProperties.class)
public class MessagingGatewayConfiguration {

    @Bean
    StrictGroupFactDecoder strictGroupFactDecoder() {
        return new StrictGroupFactDecoder();
    }

    @Bean
    FinanceProjectionHttpClient financeProjectionHttpClient(
            MessagingGatewayProperties properties,
            SslBundles sslBundles,
            ObjectProvider<ServiceCredentialProvider> credentialProviderBean) {
        ServiceCredentialProvider credentialProvider = resolveCredentialProvider(properties, credentialProviderBean);
        AtomicReference<HttpClient> clientRef = createReloadableHttpClient(properties, sslBundles);
        return new FinanceProjectionHttpClient(
                properties.financeBaseUrl(),
                properties.readTimeout(),
                properties.allowPlaintextTarget(),
                credentialProvider,
                clientRef::get);
    }

    @Bean
    ProjectionDeliveryService projectionDeliveryService(
            StrictGroupFactDecoder decoder,
            FinanceProjectionHttpClient httpClient,
            MeterRegistry meterRegistry) {
        return new ProjectionDeliveryService(decoder, httpClient, meterRegistry);
    }

    static ServiceCredentialProvider resolveCredentialProvider(
            MessagingGatewayProperties properties,
            ObjectProvider<ServiceCredentialProvider> credentialProviderBean) {
        ServiceCredentialProvider configured = credentialProviderBean.getIfUnique();
        if (configured != null) {
            return configured;
        }
        if (Boolean.TRUE.equals(properties.authEnabled())) {
            throw new IllegalStateException(
                    "A ServiceCredentialProvider bean must be configured when "
                            + "sharewise.messaging-gateway.auth-enabled is true.");
        }
        return () -> null;
    }

    static AtomicReference<HttpClient> createReloadableHttpClient(
            MessagingGatewayProperties properties,
            SslBundles sslBundles) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(sslBundles, "sslBundles");

        String bundleName = properties.tls().outboundSslBundle();
        if (bundleName == null) {
            if (!properties.allowPlaintextTarget()) {
                throw new IllegalStateException(
                        "sharewise.messaging-gateway.tls.outbound-ssl-bundle must be configured when "
                                + "sharewise.messaging-gateway.allow-plaintext-target is false.");
            }
            return new AtomicReference<>(buildHttpClient(properties, null));
        }

        SslBundle initialBundle = requireTrustBundle(bundleName, sslBundles.getBundle(bundleName));
        AtomicReference<HttpClient> clientRef = new AtomicReference<>(buildHttpClient(properties, initialBundle));
        sslBundles.addBundleUpdateHandler(bundleName, updatedBundle -> {
            SslBundle validated = requireTrustBundle(bundleName, updatedBundle);
            clientRef.set(buildHttpClient(properties, validated));
        });
        return clientRef;
    }

    private static SslBundle requireTrustBundle(String bundleName, SslBundle bundle) {
        if (bundle.getStores() == null || bundle.getStores().getTrustStore() == null) {
            throw new IllegalStateException(
                    "Outbound SSL bundle '" + bundleName + "' must configure trust store material.");
        }
        return bundle;
    }

    private static HttpClient buildHttpClient(MessagingGatewayProperties properties, SslBundle sslBundle) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.connectTimeout());
        if (sslBundle != null) {
            SSLParameters sslParameters = new SSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
            builder.sslContext(sslBundle.createSslContext());
            builder.sslParameters(sslParameters);
        }
        return builder.build();
    }
}
