package de.hsh.favs.sharewise.testsupport.security;

import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import java.io.OutputStream;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * Transport CA, localhost TLS leaf and PKCS12 keystore for one HTTPS test server.
 */
public final class HttpsTestMaterial {
    public static final String KEYSTORE_PASSWORD = "test";

    private final Path keystore;
    private final Path transportAnchor;
    private final Instant notBefore;
    private final Instant notAfter;

    private HttpsTestMaterial(Path keystore, Path transportAnchor, Instant notBefore, Instant notAfter) {
        this.keystore = Objects.requireNonNull(keystore, "keystore");
        this.transportAnchor = Objects.requireNonNull(transportAnchor, "transportAnchor");
        this.notBefore = Objects.requireNonNull(notBefore, "notBefore");
        this.notAfter = Objects.requireNonNull(notAfter, "notAfter");
    }

    public static HttpsTestMaterial provision(Path directory, String hostname) throws Exception {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(hostname, "hostname");
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority transportCa = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued tls = CredentialCertificates.dnsServer(transportCa, hostname, notBefore, notAfter);
        Path keystore = directory.resolve("https.p12");
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        char[] password = KEYSTORE_PASSWORD.toCharArray();
        store.setKeyEntry("server", tls.keyPair().getPrivate(), password, tls.chain().toArray(Certificate[]::new));
        try (OutputStream output = Files.newOutputStream(keystore)) {
            store.store(output, password);
        }
        Path transportAnchor = CredentialCertificates.writePem(directory, "transport-ca.pem", transportCa.pem());
        return new HttpsTestMaterial(keystore, transportAnchor, notBefore, notAfter);
    }

    public Path keystore() {
        return keystore;
    }

    public Path transportAnchor() {
        return transportAnchor;
    }

    public Instant notBefore() {
        return notBefore;
    }

    public Instant notAfter() {
        return notAfter;
    }

    public Map<String, Object> serverProperties() {
        return Map.of(
                "server.ssl.enabled", "true",
                "server.ssl.key-store", keystore.toUri().toString(),
                "server.ssl.key-store-password", KEYSTORE_PASSWORD,
                "server.ssl.key-store-type", "PKCS12",
                "server.ssl.key-alias", "server");
    }

    public HttpClient client() throws Exception {
        List<X509Certificate> anchors = PkixCertificates.readPem(transportAnchor);
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        int index = 0;
        for (X509Certificate certificate : anchors) {
            store.setCertificateEntry("ca-" + index, certificate);
            index++;
        }
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, factory.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(ssl).connectTimeout(Duration.ofSeconds(5)).build();
    }
}
