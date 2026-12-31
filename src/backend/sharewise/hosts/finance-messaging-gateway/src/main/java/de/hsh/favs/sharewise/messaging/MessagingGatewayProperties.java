package de.hsh.favs.sharewise.messaging;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Immutable configuration bound from {@code sharewise.messaging-gateway.*}.
 * Contains no partition map, shard URLs or circuit breaker settings (D3, INV-1).
 */
@ConfigurationProperties("sharewise.messaging-gateway")
public record MessagingGatewayProperties(
        int managementPort,
        URI financeBaseUrl,
        boolean allowPlaintextTarget,
        Boolean authEnabled,
        Duration connectTimeout,
        Duration readTimeout,
        TlsConfig tls) {

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);

    public MessagingGatewayProperties {
        if (managementPort <= 0 || managementPort > 65535) {
            throw new IllegalArgumentException("managementPort must be between 1 and 65535: " + managementPort);
        }
        financeBaseUrl = FinanceProjectionHttpClient.validateAndNormalizeBaseUri(financeBaseUrl, allowPlaintextTarget);
        authEnabled = authEnabled == null ? Boolean.TRUE : authEnabled;
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
        if (connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be positive: " + connectTimeout);
        }
        if (readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be positive: " + readTimeout);
        }
        tls = tls == null ? TlsConfig.empty() : tls;
    }

    /**
     * Spring Boot SSL bundle name for outbound HTTPS to the Finance projection target (D8).
     * When {@code allowPlaintextTarget} is {@code false}, {@code outboundSslBundle} is required
     * and must resolve to a bundle containing trust anchors.
     */
    public record TlsConfig(String outboundSslBundle) {

        public TlsConfig {
            outboundSslBundle = outboundSslBundle == null || outboundSslBundle.isBlank()
                    ? null
                    : outboundSslBundle.trim();
        }

        public static TlsConfig empty() {
            return new TlsConfig(null);
        }
    }
}
