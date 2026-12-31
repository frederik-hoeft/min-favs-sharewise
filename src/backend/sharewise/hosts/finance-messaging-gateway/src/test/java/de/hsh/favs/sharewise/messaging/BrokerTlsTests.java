package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;

/** AMQPS verifies the broker's certificate chain and host name before any AMQP byte is sent (D7). */
class BrokerTlsTests {

    private static final String SENT = "AMQP";

    @TempDir
    Path directory;

    @Test
    void speaksAmqpOnlyToATrustedBrokerWithTheConfiguredName() throws Exception {
        HttpsTestMaterial trusted = material("trusted", "localhost");

        assertThat(firstBytes(trusted, trusted)).isEqualTo(SENT);
        assertThatThrownBy(() -> firstBytes(material("other-name", "broker.invalid"), null))
                .hasRootCauseInstanceOf(SSLException.class);
        assertThatThrownBy(() -> firstBytes(material("other-ca", "localhost"), trusted))
                .hasRootCauseInstanceOf(SSLException.class);
    }

    private HttpsTestMaterial material(String name, String hostname) throws Exception {
        return HttpsTestMaterial.provision(Files.createDirectory(directory.resolve(name)), hostname);
    }

    /** What a broker presenting {@code server} receives from a gateway trusting {@code trust}'s CA. */
    private static String firstBytes(HttpsTestMaterial server, HttpsTestMaterial trust) throws Exception {
        HttpsTestMaterial anchor = trust == null ? server : trust;
        try (SSLServerSocket listener = (SSLServerSocket) MockFinance.serverContext(server).getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName("localhost"));
             ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            CompletableFuture<String> received = CompletableFuture.supplyAsync(() -> {
                try (SSLSocket socket = (SSLSocket) listener.accept()) {
                    return new String(socket.getInputStream().readNBytes(SENT.length()), StandardCharsets.US_ASCII);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }, threads);
            CachingConnectionFactory factory = connectionFactory(listener.getLocalPort(), anchor, threads);
            try {
                // The server never answers the protocol header, so a verified connection also fails.
                assertThatThrownBy(factory::createConnection).isInstanceOf(RuntimeException.class);
            } finally {
                factory.destroy();
            }
            return received.get(10, TimeUnit.SECONDS);
        }
    }

    private static CachingConnectionFactory connectionFactory(int port, HttpsTestMaterial trust,
            ExecutorService threads) throws Exception {
        DefaultSslBundleRegistry bundles = new DefaultSslBundleRegistry();
        bundles.registerBundle("broker", SslBundle.of(new PemSslStoreBundle(null,
                PemSslStoreDetails.forCertificate(Files.readString(trust.transportAnchor())))));
        MessagingGatewayProperties properties = new MessagingGatewayProperties(8081,
                URI.create("https://localhost"), trust.transportAnchor(), null, null,
                new MessagingGatewayProperties.Credential(null, Path.of("a"), Path.of("b"), Path.of("c")),
                new MessagingGatewayProperties.Broker("localhost", port, null, "user", "password", "broker", false,
                        null, null, null, null));
        return new GroupFactConsumerConfiguration().groupFactConnectionFactory(properties, bundles, threads);
    }
}
