package de.hsh.favs.sharewise.messaging;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Immutable configuration bound from {@code sharewise.messaging-gateway.*}.
 * Contains no partition map, shard URLs or circuit breaker settings (D3, INV-1).
 *
 * @param financeBaseUrl HTTPS origin of the Finance projection target, without a path
 * @param transportTrustAnchorFile PEM file with the CA that issued the target's TLS certificate
 * @param requestTimeout limit of one HTTP attempt, from connecting to the complete response body.
 *     The default exceeds P9.6a's connect and read limits (2 s and 10 s), so its classified
 *     {@code 504} arrives before this gateway gives up.
 */
@ConfigurationProperties("sharewise.messaging-gateway")
public record MessagingGatewayProperties(
        int managementPort,
        URI financeBaseUrl,
        Path transportTrustAnchorFile,
        Duration connectTimeout,
        Duration requestTimeout,
        Credential credential,
        Broker broker) {

    /** Leaves a margin within {@code spring.lifecycle.timeout-per-shutdown-phase} (30 s). */
    private static final Duration LONGEST_DELIVERY = Duration.ofSeconds(28);

    public MessagingGatewayProperties {
        if (managementPort <= 0 || managementPort > 65535) {
            throw new IllegalArgumentException("managementPort must be between 1 and 65535: " + managementPort);
        }
        requireHttpsOrigin(financeBaseUrl);
        require(transportTrustAnchorFile, "transportTrustAnchorFile");
        connectTimeout = positive(connectTimeout, Duration.ofSeconds(2), "connectTimeout");
        requestTimeout = positive(requestTimeout, Duration.ofSeconds(13), "requestTimeout");
        require(credential, "credential");
        require(broker, "broker");
        if (requestTimeout.plus(broker.confirmTimeout()).compareTo(LONGEST_DELIVERY) > 0) {
            throw new IllegalArgumentException("requestTimeout and broker.confirmTimeout must not exceed "
                    + LONGEST_DELIVERY + " together, so that a shutdown can finish deliveries in progress");
        }
    }

    /** One HTTP attempt followed by one dead-letter transfer. */
    Duration longestDelivery() {
        return requestTimeout.plus(broker.confirmTimeout());
    }

    /**
     * Signing material of the Service Principal {@code finance-messaging-gateway}.
     *
     * @param deployment certified deployment name, the last segment of the signer's certificate name
     */
    public record Credential(
            String deployment,
            Path trustAnchorFile,
            Path signingCertificateFile,
            Path signingKeyFile) {

        public Credential {
            deployment = deployment == null ? "finance-messaging-gateway-main" : deployment;
            require(trustAnchorFile, "credential.trustAnchorFile");
            require(signingCertificateFile, "credential.signingCertificateFile");
            require(signingKeyFile, "credential.signingKeyFile");
        }
    }

    /**
     * Broker coordinates, the {@code finance-messaging-gateway} broker identity and delivery limits.
     *
     * @param sslBundle Spring Boot SSL bundle with the broker's CA; selects AMQPS
     * @param allowPlaintext permits AMQP without TLS, for local use only
     * @param concurrency deliveries processed at the same time, each on its own channel
     * @param confirmTimeout limit of one dead-letter transfer, including its publisher channel
     */
    public record Broker(
            String host,
            Integer port,
            String virtualHost,
            String username,
            String password,
            String sslBundle,
            boolean allowPlaintext,
            Integer concurrency,
            Duration connectionTimeout,
            Duration confirmTimeout) {

        public Broker {
            require(host, "broker.host");
            sslBundle = sslBundle == null || sslBundle.isBlank() ? null : sslBundle;
            if ((sslBundle == null) != allowPlaintext) {
                throw new IllegalArgumentException(
                        "Exactly one of broker.sslBundle and broker.allowPlaintext must be configured");
            }
            port = port == null ? (sslBundle == null ? 5672 : 5671) : port;
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("broker.port must be between 1 and 65535: " + port);
            }
            virtualHost = virtualHost == null ? "sharewise" : virtualHost;
            require(username, "broker.username");
            require(password, "broker.password");
            concurrency = bounded(concurrency, 8, 64, "broker.concurrency");
            connectionTimeout = brokerLimit(connectionTimeout, Duration.ofSeconds(5), "broker.connectionTimeout");
            confirmTimeout = brokerLimit(confirmTimeout, Duration.ofSeconds(10), "broker.confirmTimeout");
        }

        /** Omits the password. */
        @Override
        public String toString() {
            return "Broker[host=" + host + ", port=" + port + ", virtualHost=" + virtualHost
                    + ", username=" + username + ", sslBundle=" + sslBundle + "]";
        }
    }

    private static void requireHttpsOrigin(URI uri) {
        require(uri, "financeBaseUrl");
        String path = uri.getRawPath();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(path == null || path.isEmpty() || "/".equals(path))) {
            throw new IllegalArgumentException("financeBaseUrl must be an https origin without user info or path");
        }
    }

    private static void require(Object value, String name) {
        if (value == null || value.toString().isBlank()) {
            throw new IllegalArgumentException("sharewise.messaging-gateway " + name + " is required");
        }
    }

    private static Duration positive(Duration value, Duration fallback, String name) {
        Duration effective = value == null ? fallback : value;
        if (effective.isZero() || effective.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive: " + effective);
        }
        return effective;
    }

    /** The RabbitMQ client takes milliseconds and treats zero as unlimited. */
    private static Duration brokerLimit(Duration value, Duration fallback, String name) {
        Duration effective = value == null ? fallback : value;
        if (effective.toMillis() < 1 || effective.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException(name + " must be between 1 ms and 1 minute: " + effective);
        }
        return effective;
    }

    private static int bounded(Integer value, int fallback, int maximum, String name) {
        int effective = value == null ? fallback : value;
        if (effective < 1 || effective > maximum) {
            throw new IllegalArgumentException(name + " must be between 1 and " + maximum + ": " + effective);
        }
        return effective;
    }
}
