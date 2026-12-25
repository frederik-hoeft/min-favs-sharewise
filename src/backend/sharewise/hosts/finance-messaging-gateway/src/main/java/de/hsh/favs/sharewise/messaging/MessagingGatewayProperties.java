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
        Duration connectTimeout,
        Duration readTimeout) {

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);

    public MessagingGatewayProperties {
        if (managementPort <= 0 || managementPort > 65535) {
            throw new IllegalArgumentException("managementPort must be between 1 and 65535: " + managementPort);
        }
        financeBaseUrl = FinanceProjectionHttpClient.validateAndNormalizeBaseUri(financeBaseUrl, allowPlaintextTarget);
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
        if (connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be positive: " + connectTimeout);
        }
        if (readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be positive: " + readTimeout);
        }
    }
}
