package de.hsh.favs.sharewise;

import java.util.Map;
import org.apache.catalina.connector.Connector;
import org.apache.commons.logging.LogFactory;
import org.apache.coyote.http11.Http11NioProtocol;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.tomcat.SslConnectorCustomizer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.Ssl;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Serves the application on a second, verified HTTPS port for other workloads, next to the
 * plaintext port that only the ingress may reach. Both ports lead to the same security chain;
 * network policy decides who can connect to which.
 *
 * <p>A renewed certificate is used for new connections without a restart if the bundle enables
 * {@code reload-on-update}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("sharewise.internal-https.port")
@EnableConfigurationProperties(InternalHttpsProperties.class)
class InternalHttpsConfiguration {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> internalHttpsListener(
            InternalHttpsProperties properties, SslBundles bundles, ServerProperties server) {
        return factory -> {
            Http11NioProtocol protocol = new Http11NioProtocol();
            // Spring Boot applies the server.* settings to its own connector only.
            protocol.setMaxHttpRequestHeaderSize((int) server.getMaxHttpRequestHeaderSize().toBytes());
            Connector connector = new Connector(protocol);
            connector.setPort(properties.port());
            SslConnectorCustomizer tls = new SslConnectorCustomizer(
                LogFactory.getLog(InternalHttpsConfiguration.class), connector, Ssl.ClientAuth.NONE);
            tls.customize(withPrivateKey(properties, bundles.getBundle(properties.sslBundle())), Map.of());
            bundles.addBundleUpdateHandler(properties.sslBundle(),
                renewed -> tls.update(null, withPrivateKey(properties, renewed)));
            factory.addAdditionalConnectors(connector);
        };
    }

    private static SslBundle withPrivateKey(InternalHttpsProperties properties, SslBundle bundle) {
        if (bundle.getStores() == null || bundle.getStores().getKeyStore() == null) {
            throw new IllegalStateException(
                "SSL bundle '" + properties.sslBundle() + "' has no server certificate with a private key");
        }
        return bundle;
    }
}
