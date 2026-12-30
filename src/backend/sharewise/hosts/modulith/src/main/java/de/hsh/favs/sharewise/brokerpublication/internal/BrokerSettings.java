package de.hsh.favs.sharewise.brokerpublication.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Broker connection and publication settings (P9.3a, D1/D4).
 *
 * @param enabled whether this deployment publishes to a broker at all; when false no externalizer
 *     is registered and facts are delivered in-process only
 * @param publicationEnabled the initial state of the publication gate; deployments open it once
 *     the broker owns the complete topology (D5: imported definitions or {@code broker.py check})
 * @param iamPublisher credentials of the {@code iam-publisher} identity
 * @param groupsPublisher credentials of the {@code groups-publisher} identity
 */
@ConfigurationProperties(prefix = "sharewise.messaging.broker")
public record BrokerSettings(boolean enabled, String host, Integer port, String virtualHost,
        boolean publicationEnabled, Duration confirmTimeout, Duration connectionTimeout,
        Credentials iamPublisher, Credentials groupsPublisher) {

    public BrokerSettings {
        host = host == null ? "rabbitmq" : host;
        port = port == null ? 5672 : port;
        virtualHost = virtualHost == null ? "sharewise" : virtualHost;
        confirmTimeout = confirmTimeout == null ? Duration.ofSeconds(10) : confirmTimeout;
        connectionTimeout = connectionTimeout == null ? Duration.ofSeconds(5) : connectionTimeout;
        if (confirmTimeout.isNegative() || confirmTimeout.isZero() || connectionTimeout.isNegative()
                || connectionTimeout.isZero() || port < 1) {
            throw new IllegalArgumentException("Invalid broker settings");
        }
    }

    /** Requires both producer identities; called only when the broker is enabled. */
    void requireCredentials() {
        if (iamPublisher == null || !iamPublisher.isComplete() || groupsPublisher == null
                || !groupsPublisher.isComplete()) {
            throw new IllegalStateException("sharewise.messaging.broker requires iam-publisher and "
                + "groups-publisher credentials");
        }
    }

    /** A broker user name and password. */
    public record Credentials(String username, String password) {

        boolean isComplete() {
            return username != null && !username.isBlank() && password != null && !password.isBlank();
        }

        @Override
        public String toString() {
            return "Credentials[username=" + username + "]";
        }
    }
}
