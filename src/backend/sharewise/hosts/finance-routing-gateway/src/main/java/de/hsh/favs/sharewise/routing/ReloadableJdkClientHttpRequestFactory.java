package de.hsh.favs.sharewise.routing;

import de.hsh.favs.sharewise.routing.RoutingProperties.ResilienceConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLParameters;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/**
 * {@link ClientHttpRequestFactory} backed by the JDK {@link HttpClient} with HTTP/1.1, no redirects,
 * bounded timeouts, strict HTTPS hostname verification and atomic SSL bundle reload support (D5, D7).
 */
public final class ReloadableJdkClientHttpRequestFactory implements ClientHttpRequestFactory {

    private final AtomicReference<JdkClientHttpRequestFactory> delegate;
    private final ResilienceConfig resilience;

    private ReloadableJdkClientHttpRequestFactory(
            JdkClientHttpRequestFactory initial,
            ResilienceConfig resilience) {
        this.delegate = new AtomicReference<>(initial);
        this.resilience = resilience;
    }

    public static ReloadableJdkClientHttpRequestFactory create(
            RoutingProperties properties,
            SslBundles sslBundles) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(sslBundles, "sslBundles");

        ResilienceConfig resilience = properties.resilience();
        String bundleName = properties.tls().outboundSslBundle();
        if (bundleName == null) {
            if (!properties.allowPlaintextUpstreams()) {
                throw new IllegalStateException(
                        "sharewise.routing.tls.outbound-ssl-bundle must be configured when "
                                + "sharewise.routing.allow-plaintext-upstreams is false.");
            }
            return new ReloadableJdkClientHttpRequestFactory(buildFactory(resilience, null), resilience);
        }

        SslBundle initialBundle = requireTrustBundle(bundleName, sslBundles.getBundle(bundleName));
        ReloadableJdkClientHttpRequestFactory holder = new ReloadableJdkClientHttpRequestFactory(
                buildFactory(resilience, initialBundle), resilience);
        sslBundles.addBundleUpdateHandler(bundleName, updatedBundle -> {
            SslBundle validated = requireTrustBundle(bundleName, updatedBundle);
            holder.delegate.set(buildFactory(resilience, validated));
        });
        return holder;
    }

    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
        return delegate.get().createRequest(uri, httpMethod);
    }

    private static SslBundle requireTrustBundle(String bundleName, SslBundle bundle) {
        if (bundle.getStores() == null || bundle.getStores().getTrustStore() == null) {
            throw new IllegalStateException(
                    "Outbound SSL bundle '" + bundleName + "' must configure trust store material.");
        }
        return bundle;
    }

    private static JdkClientHttpRequestFactory buildFactory(ResilienceConfig resilience, SslBundle sslBundle) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(resilience.connectTimeout());
        if (sslBundle != null) {
            SSLParameters sslParameters = new SSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
            builder.sslContext(sslBundle.createSslContext());
            builder.sslParameters(sslParameters);
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(builder.build());
        factory.setReadTimeout(resilience.readTimeout());
        return factory;
    }
}
