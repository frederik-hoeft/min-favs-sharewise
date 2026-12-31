package de.hsh.favs.sharewise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.testsupport.execution.Eventually;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** The additional HTTPS listener for internal callers, with files laid out as Kubernetes mounts a Secret. */
class InternalHttpsConfigurationTests {

    private final Instant notBefore = Instant.now().minus(Duration.ofDays(1));
    private final Instant notAfter = Instant.now().plus(Duration.ofDays(7));
    private final CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);

    @TempDir
    private Path mount;

    @BeforeEach
    void mountSecret() throws Exception {
        issueLeaf();
        Files.createSymbolicLink(mount.resolve("tls.crt"), Path.of("..data", "tls.crt"));
        Files.createSymbolicLink(mount.resolve("tls.key"), Path.of("..data", "tls.key"));
    }

    @Test
    void servesBothPortsWithTheSameHeaderLimit() throws Exception {
        try (ConfigurableApplicationContext context = start(tls()); HttpClient client = client()) {
            List<Connector> connectors = connectors(context);
            assertThat(connectors).hasSize(2);
            URI plain = URI.create("http://localhost:" + connectors.get(0).getLocalPort() + "/");
            URI internal = URI.create("https://localhost:" + connectors.get(1).getLocalPort() + "/");
            for (URI target : List.of(plain, internal)) {
                assertThat(get(client, target, 40 * 1024).body()).isEqualTo(target.getScheme());
                assertThat(get(client, target, 60 * 1024).statusCode()).isEqualTo(400);
            }
        }
    }

    @Test
    void presentsARenewedCertificateWithoutARestart() throws Exception {
        try (ConfigurableApplicationContext context = start(tls())) {
            URI internal = URI.create("https://localhost:" + connectors(context).get(1).getLocalPort() + "/");
            X509Certificate first = served(internal);
            issueLeaf();
            Eventually.await("the renewed certificate", () -> !served(internal).equals(first));
        }
    }

    @Test
    void addsNoListenerByDefault() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(connectors(context)).hasSize(1);
        }
    }

    @Test
    void refusesToStartWithoutAServerCertificate() {
        assertThatThrownBy(() -> start("--sharewise.internal-https.port=0"))
            .hasStackTraceContaining("sharewise.internal-https.ssl-bundle is required");
        assertThatThrownBy(() -> start("--sharewise.internal-https.port=0",
            "--sharewise.internal-https.ssl-bundle=transport",
            "--spring.ssl.bundle.pem.transport.truststore.certificate=" + mount.resolve("tls.crt")))
            .hasStackTraceContaining("has no server certificate with a private key");
    }

    private String[] tls() {
        return new String[] {"--sharewise.internal-https.port=0", "--sharewise.internal-https.ssl-bundle=transport",
            "--spring.ssl.bundle.pem.transport.keystore.certificate=" + mount.resolve("tls.crt"),
            "--spring.ssl.bundle.pem.transport.keystore.private-key=" + mount.resolve("tls.key"),
            "--spring.ssl.bundle.pem.transport.reload-on-update=true",
            "--spring.ssl.bundle.watch.file.quiet-period=100ms"};
    }

    private static ConfigurableApplicationContext start(String... arguments) {
        List<String> all = new ArrayList<>(Arrays.asList(arguments));
        all.add("--server.port=0");
        all.add("--spring.config.location=classpath:sharewise-http-headers.properties");
        return new SpringApplicationBuilder(Host.class).web(WebApplicationType.SERVLET)
            .run(all.toArray(String[]::new));
    }

    private static List<Connector> connectors(ConfigurableApplicationContext context) {
        TomcatWebServer server =
            (TomcatWebServer) ((ServletWebServerApplicationContext) context).getWebServer();
        return List.of(server.getTomcat().getService().findConnectors());
    }

    /** Replaces both files at once, as the kubelet does by switching the {@code ..data} link. */
    private void issueLeaf() throws Exception {
        CredentialCertificates.Issued leaf = CredentialCertificates.dnsServer(ca, "localhost", notBefore, notAfter);
        Path version = Files.createDirectory(mount.resolve(".." + UUID.randomUUID()));
        Files.writeString(version.resolve("tls.crt"), leaf.certificatePem());
        Files.writeString(version.resolve("tls.key"), leaf.privateKeyPem());
        Path link = Files.createSymbolicLink(mount.resolve("..data_tmp"), version.getFileName());
        Files.move(link, mount.resolve("..data"), StandardCopyOption.ATOMIC_MOVE);
    }

    /** A new client for each call, because an open connection keeps its certificate. */
    private X509Certificate served(URI target) {
        try (HttpClient client = client()) {
            return (X509Certificate) get(client, target, 1).sslSession().orElseThrow().getPeerCertificates()[0];
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static HttpResponse<String> get(HttpClient client, URI target, int headerBytes) throws Exception {
        return client.send(HttpRequest.newBuilder(target).header("X-Probe", "a".repeat(headerBytes))
            .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpClient client() throws Exception {
        Path anchor = CredentialCertificates.writePem(mount, "ca-" + UUID.randomUUID() + ".pem", ca.pem());
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("ca", PkixCertificates.readPem(anchor).getFirst());
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, trust.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_1_1).build();
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InternalHttpsConfiguration.class)
    @ImportAutoConfiguration({SslAutoConfiguration.class, TomcatServletWebServerAutoConfiguration.class})
    static class Host {
        @Bean
        ServletRegistrationBean<HttpServlet> scheme() {
            return new ServletRegistrationBean<>(new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    response.getWriter().write(request.getScheme());
                }
            }, "/");
        }
    }
}
