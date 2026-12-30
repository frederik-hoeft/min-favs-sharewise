package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import de.hsh.favs.sharewise.shared.infra.security.ReloadingJwtSigner;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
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

/**
 * C11/C12: file-backed Service JWT reload and old-trust withdrawal through the real
 * outbound client and a verifying recipient. Test-only composition; no production route.
 */
class ReloadingServiceJwtCompositionTests {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");
    private static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");
    private static final DestinationId GROUPS = new DestinationId("groups");

    @TempDir Path directory;
    private HttpsServer server;
    private ExecutorService serverWorkers;
    private final List<InterServiceHttpClient> clients = new ArrayList<>();
    private Path trustFile;
    private PkixTestCertificates.Authority credentialCa;
    private final AtomicReference<ServiceCredentialVerifier> inboundServices = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> admittedPrincipal = new AtomicReference<>();

    @BeforeEach
    void startServer() throws Exception {
        PkixTestCertificates.Authority transportCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued tls = PkixTestCertificates.dnsServer(transportCa, "localhost", CERT_NBF, CERT_EXP);
        trustFile = directory.resolve("transport-ca.pem");
        Files.writeString(trustFile, transportCa.pem());
        credentialCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        inboundServices.set(verifier(credentialCa));
        SSLContext serverTls = serverContext(tls);
        server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        serverWorkers = Executors.newCachedThreadPool();
        server.setExecutor(serverWorkers);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        server.createContext("/v1/verify", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            int code = 401;
            admittedPrincipal.set(null);
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            if (header != null && header.startsWith("Bearer ")) {
                try {
                    admittedPrincipal.set(inboundServices.get().verify(header.substring(7))
                        .serviceIdentity().orElseThrow().principal());
                    code = 200;
                } catch (RuntimeException rejected) {
                    code = 401;
                }
            }
            byte[] body = (code == 200 ? "{\"ok\":\"true\"}" : "{\"code\":\"invalid_credential\"}")
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type",
                code == 200 ? "application/json" : "application/problem+json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        RuntimeException failure = null;
        for (InterServiceHttpClient client : clients) {
            try {
                client.close();
            } catch (RuntimeException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        clients.clear();
        try {
            if (server != null) {
                server.stop(0);
            }
        } finally {
            if (serverWorkers != null) {
                serverWorkers.shutdownNow();
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Test
    void rotatedServiceLeafIssuesANewJwtThatTheSameCaStillAdmits() throws Exception {
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        PkixTestCertificates.Issued first = issueService(credentialCa);
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        inboundServices.set(verifier(credentialCa, clock));
        ReloadingJwtSigner signer = new ReloadingJwtSigner(
            credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())),
            certificate, key, Duration.ofMinutes(1), clock);
        InterServiceHttpClient client = client(signer, clock);
        clock.now = NOW.plusSeconds(59);
        Result<Probe, InterServiceHttpFailure> original = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", original.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals("finance", admittedPrincipal.get());
        String previousCompact = compact(authorization.get());
        String previousX5c = x5c(previousCompact);
        assertEquals(encoded(first), previousX5c);
        inboundServices.get().verify(previousCompact);

        PkixTestCertificates.Issued rotated = issueService(credentialCa);
        write(certificate, rotated.certificatePem());
        write(key, rotated.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        Result<Probe, InterServiceHttpFailure> renewed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", renewed.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals("finance", admittedPrincipal.get());
        String currentCompact = compact(authorization.get());
        assertEquals(encoded(rotated), x5c(currentCompact));
        assertNotEquals(previousX5c, x5c(currentCompact));
        assertTrue(SignedJWT.parse(previousCompact).getJWTClaimsSet().getExpirationTime().toInstant()
            .isAfter(clock.instant()));
        inboundServices.get().verify(previousCompact);
        inboundServices.get().verify(currentCompact);
    }

    @Test
    void replacementCaRejectsTheUnexpiredPreviousServiceJwtThenAdmitsTheReissuedOne() throws Exception {
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        PkixTestCertificates.Issued first = issueService(credentialCa);
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        inboundServices.set(verifier(credentialCa, clock));
        ReloadingJwtSigner signer = new ReloadingJwtSigner(
            credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())),
            certificate, key, Duration.ofMinutes(1), clock);
        InterServiceHttpClient client = client(signer, clock);
        Result<Probe, InterServiceHttpFailure> original = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", original.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        String previousCompact = compact(authorization.get());
        assertTrue(SignedJWT.parse(previousCompact).getJWTClaimsSet().getExpirationTime().toInstant().isAfter(NOW));

        PkixTestCertificates.Authority replacementCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        ServiceCredentialVerifier previousTrust = inboundServices.get();
        inboundServices.set(verifier(replacementCa));
        Result<Probe, InterServiceHttpFailure> withdrawn = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unauthorized = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            withdrawn.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("unauthorized", unauthorized.reason());
        assertEquals(Optional.of(401), unauthorized.status());
        String withdrawnCompact = compact(authorization.get());
        assertEquals(encoded(first), x5c(withdrawnCompact));
        assertTrue(SignedJWT.parse(withdrawnCompact).getJWTClaimsSet().getExpirationTime().toInstant().isAfter(NOW));
        previousTrust.verify(withdrawnCompact);
        assertThrows(JwtCredentialException.class, () -> inboundServices.get().verify(withdrawnCompact));
        previousTrust.verify(previousCompact);
        assertThrows(JwtCredentialException.class, () -> inboundServices.get().verify(previousCompact));

        PkixTestCertificates.Issued replacement = issueService(replacementCa);
        write(certificate, replacement.certificatePem());
        write(key, replacement.privateKeyPem());
        ReloadingJwtSigner replacementSigner = new ReloadingJwtSigner(
            replacementCa.trust(JwtSignerPolicy.service(FINANCE.principal())),
            certificate, key, Duration.ofMinutes(1), clock);
        Result<Probe, InterServiceHttpFailure> recovered = client(replacementSigner, clock)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals("finance", admittedPrincipal.get());
        assertEquals(encoded(replacement), x5c(compact(authorization.get())));
        inboundServices.get().verify(compact(authorization.get()));
    }

    @Test
    void serviceDeliveryReloadUsesMessagingGatewayIdentityAndFinanceAudience() throws Exception {
        ServiceIdentity gateway = new ServiceIdentity("finance-messaging-gateway", "finance-messaging-gateway-main");
        Path certificate = directory.resolve("gateway-leaf.pem");
        Path key = directory.resolve("gateway-key.pem");
        PkixTestCertificates.Issued first = issueService(credentialCa, gateway);
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        inboundServices.set(verifier(credentialCa, clock, gateway, "urn:sharewise:api:finance"));
        ReloadingJwtSigner signer = new ReloadingJwtSigner(
            credentialCa.trust(JwtSignerPolicy.service(gateway.principal())),
            certificate, key, Duration.ofMinutes(1), clock);
        DestinationId finance = new DestinationId("finance");
        HttpDestination endpoint = new HttpDestination(finance, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:finance", false, InterServiceHttpsFixture.testResilience());
        InterServiceHttpClient client = InterServiceHttpClients.create(List.of(endpoint), gateway, signer, trustFile,
            clock, List.of(), InterServicePipeline.SERVICE_DELIVERY);
        clients.add(client);
        clock.now = NOW.plusSeconds(59);
        Result<Probe, InterServiceHttpFailure> original = client.execute(finance, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", original.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals("finance-messaging-gateway", admittedPrincipal.get());
        String previousCompact = compact(authorization.get());
        String previousX5c = x5c(previousCompact);
        assertEquals(encoded(first), previousX5c);
        inboundServices.get().verify(previousCompact);

        PkixTestCertificates.Issued rotated = issueService(credentialCa, gateway);
        write(certificate, rotated.certificatePem());
        write(key, rotated.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        Result<Probe, InterServiceHttpFailure> renewed = client.execute(finance, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", renewed.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals("finance-messaging-gateway", admittedPrincipal.get());
        String currentCompact = compact(authorization.get());
        assertEquals(encoded(rotated), x5c(currentCompact));
        assertNotEquals(previousX5c, x5c(currentCompact));
        inboundServices.get().verify(previousCompact);
        inboundServices.get().verify(currentCompact);
    }

    private InterServiceHttpClient client(ReloadingJwtSigner signer, Clock clock) {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, InterServiceHttpsFixture.testResilience());
        InterServiceHttpClient client = InterServiceHttpClients.create(List.of(endpoint), FINANCE, signer, trustFile,
            provider(() -> Optional::empty), clock);
        clients.add(client);
        return client;
    }

    private ServiceCredentialVerifier verifier(PkixTestCertificates.Authority ca) {
        return verifier(ca, CLOCK);
    }

    private ServiceCredentialVerifier verifier(PkixTestCertificates.Authority ca, Clock clock) {
        return verifier(ca, clock, FINANCE, "urn:sharewise:api:groups");
    }

    private ServiceCredentialVerifier verifier(PkixTestCertificates.Authority ca, Clock clock, ServiceIdentity identity,
            String audience) {
        JwtCredentialProfile inboundService = new JwtCredentialProfile(
            "service", identity.issuer(), ServiceCredentialVerifier.TOKEN_TYPE, Set.of(audience),
            JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
            ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        PkixTrust trust = ca.trust(JwtSignerPolicy.service(identity.principal()));
        return new ServiceCredentialVerifier(List.of(new JwtCredentialCodec(inboundService,
            new PkixJwtSignatureService(trust, clock), clock)));
    }

    private static PkixTestCertificates.Issued issueService(PkixTestCertificates.Authority ca) {
        return issueService(ca, FINANCE);
    }

    private static PkixTestCertificates.Issued issueService(PkixTestCertificates.Authority ca, ServiceIdentity identity) {
        return PkixTestCertificates.issue(ca, JwtSignerName.service(identity.principal(), identity.deployment()),
            CERT_NBF, CERT_EXP);
    }

    private int port() {
        return server.getAddress().getPort();
    }

    private static String compact(String authorizationHeader) {
        assertTrue(authorizationHeader != null && authorizationHeader.startsWith("Bearer "));
        return authorizationHeader.substring(7);
    }

    private static String x5c(String compact) throws Exception {
        return SignedJWT.parse(compact).getHeader().getX509CertChain().getFirst().toString();
    }

    private static String encoded(PkixTestCertificates.Issued issued) throws Exception {
        return Base64.getEncoder().encodeToString(issued.chain().getFirst().getEncoded());
    }

    private static void write(Path file, String pem) throws Exception {
        Files.writeString(file, pem);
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

    private static <T> ObjectProvider<T> provider(Supplier<T> supplier) {
        return new ObjectProvider<>() {
            @Override public T getObject() { return supplier.get(); }
            @Override public T getObject(Object... args) throws BeansException { return supplier.get(); }
            @Override public T getIfAvailable() { return supplier.get(); }
            @Override public T getIfUnique() { return supplier.get(); }
        };
    }

    public record Probe(String ok) { }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        @Override public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override public Instant instant() {
            return now;
        }
    }
}
