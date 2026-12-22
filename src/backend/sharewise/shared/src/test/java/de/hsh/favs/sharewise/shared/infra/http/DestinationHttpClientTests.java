package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DestinationHttpClientTests {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");
    private static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");
    private static final DestinationId GROUPS = new DestinationId("groups");

    @TempDir Path directory;
    private HttpsServer server;
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> delegated = new AtomicReference<>();
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicInteger verifyHits = new AtomicInteger();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger flakyRemaining = new AtomicInteger(0);
    private final AtomicReference<String> posted = new AtomicReference<>();
    private Path trustFile;
    private PkixTestCertificates.Issued serviceLeaf;
    private PkixTestCertificates.Authority credentialCa;

    @BeforeEach
    void startServer() throws Exception {
        PkixTestCertificates.Authority transportCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued tls = PkixTestCertificates.dnsServer(transportCa, "localhost", CERT_NBF, CERT_EXP);
        trustFile = directory.resolve("transport-ca.pem");
        Files.writeString(trustFile, transportCa.pem());
        credentialCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        serviceLeaf = PkixTestCertificates.issue(credentialCa,
            JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), CERT_NBF, CERT_EXP);
        SSLContext serverTls = serverContext(tls);
        server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        server.createContext("/v1/verify", exchange -> {
            hits.incrementAndGet();
            verifyHits.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            delegated.set(exchange.getRequestHeaders().getFirst("ShareWise-Delegated-Authorization"));
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/v1/gone", exchange -> {
            hits.incrementAndGet();
            byte[] body = "{\"ok\":\"redirected\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Location", "/v1/verify");
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(302, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/v1/echo", exchange -> {
            hits.incrementAndGet();
            posted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/v1/unauth", exchange -> {
            hits.incrementAndGet();
            byte[] body = "{\"code\":\"invalid_credential\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/problem+json");
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/v1/flaky", exchange -> {
            hits.incrementAndGet();
            int remaining = flakyRemaining.getAndUpdate(value -> value > 0 ? value - 1 : 0);
            int code = remaining > 0 ? 503 : 200;
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void httpsCallAttachesServiceJwtAndDirectUserTokenAndDoesNotFollowRedirects() throws Exception {
        OpaqueCredential iam = new OpaqueCredential("iam.direct.token");
        DestinationHttpClient client = client(true, () -> Optional.of(iam));
        Result<Probe, DestinationHttpFailure> ok = client.execute(GROUPS, DestinationCall.delegatedGet("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertTrue(authorization.get().startsWith("Bearer ey"));
        SignedJWT jwt = SignedJWT.parse(authorization.get().substring(7));
        assertEquals("urn:sharewise:api:groups", jwt.getJWTClaimsSet().getAudience().getFirst());
        assertEquals("Bearer iam.direct.token", delegated.get());
        int verifyBeforeRedirect = verifyHits.get();
        Result<Probe, DestinationHttpFailure> redirect = client.execute(GROUPS,
            DestinationCall.uncertain(HttpMethod.POST, "/v1/gone"), Probe.class);
        DestinationHttpFailure redirectFailure = redirect.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure);
        assertInstanceOf(DestinationHttpFailure.Unavailable.class, redirectFailure);
        assertEquals("redirect", ((DestinationHttpFailure.Unavailable) redirectFailure).reason());
        assertEquals(verifyBeforeRedirect, verifyHits.get());
        assertThrows(IllegalArgumentException.class, () -> DestinationCall.get("//evil.example/steal"));
    }

    @Test
    void mediatedOrDisabledDelegationOmitsUserTokenAndDenialDoesNotOpenTheBreaker() {
        DestinationHttpClient withoutDelegation = client(false, () -> Optional.of(new OpaqueCredential("secret")));
        withoutDelegation.execute(GROUPS, DestinationCall.get("/v1/verify"), Probe.class);
        assertEquals(null, delegated.get());
        status.set(403);
        DestinationHttpClient denying = client(true, Optional::empty);
        Result<Probe, DestinationHttpFailure> denied = denying.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(DestinationHttpFailure.Denied.class,
            denied.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        status.set(200);
        Result<Probe, DestinationHttpFailure> recovered = denying.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void requiredDelegationWithoutMaterialDoesNotCallTheNetwork() {
        hits.set(0);
        DestinationHttpClient client = client(true, Optional::empty);
        Result<Probe, DestinationHttpFailure> missing = client.execute(GROUPS,
            DestinationCall.delegatedGet("/v1/verify"), Probe.class);
        DestinationHttpFailure failure = missing.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        assertInstanceOf(DestinationHttpFailure.Unavailable.class, failure);
        assertEquals("delegation_missing", ((DestinationHttpFailure.Unavailable) failure).reason());
        assertEquals(0, hits.get());
    }

    @Test
    void invalidCredentialIsUnavailableAndPostSerializesTheBody() {
        DestinationHttpClient client = client(false, Optional::empty);
        Result<Probe, DestinationHttpFailure> unauthorized = client.execute(GROUPS,
            DestinationCall.get("/v1/unauth"), Probe.class);
        DestinationHttpFailure failure = unauthorized.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        assertInstanceOf(DestinationHttpFailure.Unavailable.class, failure);
        assertEquals("unauthorized", ((DestinationHttpFailure.Unavailable) failure).reason());
        assertEquals(Optional.of("invalid_credential"),
            ((DestinationHttpFailure.Unavailable) failure).problemCode());
        Result<Probe, DestinationHttpFailure> postedCall = client.execute(GROUPS,
            DestinationCall.post("/v1/echo", java.util.Map.of("kind", "membership"), DestinationCallAuth.SERVICE_ONLY),
            Probe.class);
        assertEquals("true", postedCall.fold(Probe::ok, err -> { throw new AssertionError(err); }));
        assertTrue(posted.get().contains("membership"));
    }

    @Test
    void replaySafeGetRetriesTransientFailureAndUncertainCallsDoNot() {
        flakyRemaining.set(1);
        DestinationHttpClient client = client(false, Optional::empty);
        Result<Probe, DestinationHttpFailure> recovered = client.execute(GROUPS, DestinationCall.get("/v1/flaky"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, hits.get());
        hits.set(0);
        flakyRemaining.set(1);
        Result<Probe, DestinationHttpFailure> write = client.execute(GROUPS,
            DestinationCall.uncertain(HttpMethod.POST, "/v1/flaky"), Probe.class);
        assertInstanceOf(DestinationHttpFailure.Unavailable.class,
            write.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals(1, hits.get());
    }

    @Test
    void rateLimitIsUnavailableAndHostnameMismatchIsTls() {
        status.set(429);
        DestinationHttpClient client = client(false, Optional::empty);
        Result<Probe, DestinationHttpFailure> limited = client.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(DestinationHttpFailure.Unavailable.class,
            limited.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        DestinationEndpoint loopback = new DestinationEndpoint(GROUPS,
            URI.create("https://127.0.0.1:" + port()), "urn:sharewise:api:groups",
            Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(5), false, Duration.ofMillis(50));
        DestinationHttpClient mismatched = DestinationHttpClients.create(List.of(loopback), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal()), Duration.ofSeconds(5)),
                CLOCK),
            trustFile, provider(() -> () -> Optional.empty()), CLOCK);
        Result<Probe, DestinationHttpFailure> tls = mismatched.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertEquals("tls", ((DestinationHttpFailure.Unavailable) tls.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
    }

    @Test
    void repeatedTransportFailuresOpenTheBreakerThenRecover() throws Exception {
        status.set(503);
        DestinationHttpClient client = client(false, Optional::empty);
        for (int i = 0; i < 4; i++) {
            Result<Probe, DestinationHttpFailure> failed = client.execute(GROUPS, DestinationCall.get("/v1/verify"),
                Probe.class);
            assertInstanceOf(DestinationHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        }
        Result<Probe, DestinationHttpFailure> open = client.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((DestinationHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        status.set(200);
        Thread.sleep(80);
        Result<Probe, DestinationHttpFailure> recovered = client.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void activeTransactionIsRejectedBeforeTheWire() {
        DestinationHttpClient client = client(false, Optional::empty);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            Result<Probe, DestinationHttpFailure> blocked = client.execute(GROUPS, DestinationCall.get("/v1/verify"),
                Probe.class);
            assertEquals("transaction_active", ((DestinationHttpFailure.Unavailable) blocked.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            assertEquals(0, hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void wrongTrustAndUnknownDestinationFailClosed() throws Exception {
        PkixTestCertificates.Authority other = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        Path otherTrust = directory.resolve("other-ca.pem");
        Files.writeString(otherTrust, other.pem());
        DestinationHttpClient untrusted = client(trustFile(otherTrust), true, Optional::empty);
        Result<Probe, DestinationHttpFailure> failed = untrusted.execute(GROUPS, DestinationCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(DestinationHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        DestinationHttpClient client = client(true, Optional::empty);
        try {
            client.execute(new DestinationId("finance"), DestinationCall.get("/v1/verify"), Probe.class);
        } catch (IllegalArgumentException unknown) {
            assertTrue(unknown.getMessage().contains("Unknown HTTP destination"));
        }
    }

    private DestinationHttpClient client(boolean delegate, java.util.function.Supplier<Optional<OpaqueCredential>> user) {
        return client(trustFile, delegate, user);
    }

    private DestinationHttpClient client(Path trust, boolean delegate,
            java.util.function.Supplier<Optional<OpaqueCredential>> user) {
        DestinationEndpoint endpoint = new DestinationEndpoint(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(5),
            delegate, Duration.ofMillis(50));
        return DestinationHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal()), Duration.ofSeconds(5)),
                CLOCK),
            trust, provider(() -> user::get), CLOCK);
    }

    private static Path trustFile(Path path) {
        return path;
    }

    private int port() {
        return server.getAddress().getPort();
    }

    private static SSLContext serverContext(PkixTestCertificates.Issued tls) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        char[] password = "test".toCharArray();
        store.setKeyEntry("server", tls.keyPair().getPrivate(), password, tls.chain().toArray(Certificate[]::new));
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }

    private static <T> ObjectProvider<T> provider(java.util.function.Supplier<T> supplier) {
        return new ObjectProvider<>() {
            @Override public T getObject() { return supplier.get(); }
            @Override public T getObject(Object... args) throws BeansException { return supplier.get(); }
            @Override public T getIfAvailable() { return supplier.get(); }
            @Override public T getIfUnique() { return supplier.get(); }
        };
    }

    public record Probe(String ok) { }
}
