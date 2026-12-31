package de.hsh.favs.sharewise;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Additional HTTPS listener for internal callers, bound from {@code sharewise.internal-https.*}.
 *
 * @param port port of the listener; it is absent unless this is set
 * @param sslBundle Spring Boot SSL bundle with the server certificate and its private key
 */
@ConfigurationProperties("sharewise.internal-https")
record InternalHttpsProperties(int port, String sslBundle) {

    InternalHttpsProperties {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("sharewise.internal-https.port must be between 0 and 65535: " + port);
        }
        if (sslBundle == null || sslBundle.isBlank()) {
            throw new IllegalArgumentException("sharewise.internal-https.ssl-bundle is required with a port");
        }
    }
}
