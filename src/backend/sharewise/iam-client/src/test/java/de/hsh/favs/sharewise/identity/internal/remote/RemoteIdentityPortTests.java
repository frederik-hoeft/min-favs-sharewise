package de.hsh.favs.sharewise.identity.internal.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.UnauthenticatedCallerException;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IdentityVerificationRequest;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.transactions.ActiveTransactionPreExecutionGuard;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RemoteIdentityPortTests {
    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");
    private static final ServiceIdentity GROUPS = new ServiceIdentity("groups", "groups-main");
    private static final UUID USER = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID SESSION = UUID.fromString("12345678-1234-4123-8123-1234567890ac");
    private static final JwtCredentialProfile IAM_PROFILE = new JwtCredentialProfile(
            "iam-access", "https://iam.sharewise.test", "sw-iam-access+jwt", Set.of("sw-api-v1"),
            JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);

    @TempDir Path directory;
    private HttpsServer server;
    private ExecutorService serverWorkers;
    private Path trustFile;
    private CredentialCertificates.Issued serviceLeaf;
    private CredentialCertificates.Authority credentialCa;
    private JwtCredentialCodec iamCodec;
    private String iamCompact;
    private InterServiceHttpClient http;
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<byte[]> body = new AtomicReference<>();
    private final AtomicReference<String> contentType = new AtomicReference<>("application/json");
    private final AtomicReference<String> posted = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> delegated = new AtomicReference<>();

    @BeforeEach
    void startServer() throws Exception {
        CredentialCertificates.Authority transportCa = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
        CredentialCertificates.Issued tls = CredentialCertificates.dnsServer(transportCa, "localhost", CERT_NBF, CERT_EXP);
        trustFile = CredentialCertificates.writePem(directory, "transport-ca.pem", transportCa.pem());
        credentialCa = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
        serviceLeaf = CredentialCertificates.issue(credentialCa,
                JwtSignerName.service(GROUPS.principal(), GROUPS.deployment()), CERT_NBF, CERT_EXP);
        CredentialCertificates.Issued iamLeaf = CredentialCertificates.issue(credentialCa,
                CredentialCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        iamCodec = new JwtCredentialCodec(IAM_PROFILE,
                iamLeaf.signer(credentialCa.trust(CredentialCertificates.iamPolicy()), CLOCK), CLOCK);
        iamCompact = iamCodec.sign(new JwtIssueRequest(USER, SESSION.toString(), "remote-identity-test",
                NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.plusSeconds(180), Optional.empty(), Map.of()));
        body.set(utf8("{\"userId\":\"" + USER + "\",\"sessionId\":\"" + SESSION + "\",\"checkedAt\":\"" + NOW + "\"}"));
        contentType.set("application/json");
        status.set(200);
        hits.set(0);
        server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        serverWorkers = Executors.newCachedThreadPool();
        server.setExecutor(serverWorkers);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext(tls)));
        server.createContext(IamIdentityVerificationProtocol.PATH, exchange -> {
            hits.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            delegated.set(exchange.getRequestHeaders().getFirst("ShareWise-Delegated-Authorization"));
            posted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = body.get();
            exchange.getResponseHeaders().set("Content-Type", contentType.get());
            exchange.sendResponseHeaders(status.get(), response.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
        HttpDestination endpoint = new HttpDestination(
                IamIdentityVerificationProtocol.DESTINATION,
                URI.create("https://localhost:" + server.getAddress().getPort()),
                IamIdentityVerificationProtocol.AUDIENCE, true,
                DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO));
        http = InterServiceHttpClients.create(List.of(endpoint), GROUPS,
                serviceLeaf.signer(credentialCa.trust(JwtSignerPolicy.service(GROUPS.principal())), CLOCK),
                trustFile, provider(() -> this::directUser), CLOCK,
                List.of(new ActiveTransactionPreExecutionGuard()));
    }

    @AfterEach
    void stop() {
        try {
            if (http != null) {
                http.close();
            }
        } finally {
            try {
                if (server != null) {
                    server.stop(0);
                }
            } finally {
                if (serverWorkers != null) {
                    serverWorkers.shutdownNow();
                }
            }
        }
    }

    @Test
    void matchingSuccessForwardsDelegatedProofAndReturnsVerifiedIdentity() {
        Result<VerifiedIdentity, IdentityVerificationFailure> result = port().verifyCurrent();
        VerifiedIdentity verified = result.fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
        assertEquals(USER, verified.userId());
        assertEquals(SESSION, verified.sessionId());
        assertEquals(NOW, verified.checkedAt());
        assertEquals(1, hits.get());
        assertEquals("{\"kind\":\"identity\"}", posted.get());
        assertTrue(authorization.get().startsWith("Bearer "));
        assertEquals("Bearer " + iamCompact, delegated.get());
    }

    @Test
    void ineligibleProblemIsAuthoritativeDenial() {
        status.set(403);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"iam_identity_ineligible\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.INELIGIBLE), port().verifyCurrent());
        assertEquals(1, hits.get());
    }

    @Test
    void contradictoryProblemStatusIsUnavailable() {
        status.set(403);
        contentType.set("application/problem+json");
        body.set(utf8("{\"status\":503,\"title\":42,\"code\":\"iam_identity_ineligible\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(1, hits.get());
    }

    @Test
    void textPlainIneligibleCodeIsUnavailable() {
        status.set(403);
        contentType.set("text/plain");
        body.set(utf8("{\"code\":\"iam_identity_ineligible\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(1, hits.get());
    }

    @Test
    void numericProblemCodeOnOutageIsUnavailableWithoutRetry() {
        status.set(503);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":123}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(1, hits.get());
    }

    @Test
    void ordinaryForbiddenIsUnavailable() {
        status.set(403);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"access_denied\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void unauthorizedIsUnavailable() {
        status.set(401);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"invalid_credential\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void identityMismatchIsUnavailableProtocolFailure() {
        body.set(utf8("{\"userId\":\"" + UUID.randomUUID() + "\",\"sessionId\":\"" + SESSION
                + "\",\"checkedAt\":\"" + NOW + "\"}"));
        Result<VerifiedIdentity, InterServiceHttpFailure> wire = execute();
        assertTrue(wire.isFailure());
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals(200, unavailable.status().orElseThrow());
        assertEquals("http_error", unavailable.reason());
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(2, hits.get());
    }

    @Test
    void sessionMismatchIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"sessionId\":\"" + UUID.randomUUID()
                + "\",\"checkedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void emptySuccessIsUnavailable() {
        body.set(new byte[0]);
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void ineligibleCodeOnTheWrongStatusIsUnavailable() {
        status.set(404);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"iam_identity_ineligible\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void activeConsumerTransactionIsAnInvariantFailure() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(IllegalStateException.class, () -> port().verifyCurrent());
            assertEquals(0, hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void malformedSuccessIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void numericCheckedAtIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"sessionId\":\"" + SESSION
                + "\",\"checkedAt\":1730000000}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void extraSuccessPropertyIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"sessionId\":\"" + SESSION
                + "\",\"checkedAt\":\"" + NOW + "\",\"role\":\"ADMIN\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    @Test
    void jsonCharsetIsAccepted() {
        contentType.set("application/json; charset=utf-8");
        Result<VerifiedIdentity, IdentityVerificationFailure> result = port().verifyCurrent();
        assertEquals(USER, result.fold(VerifiedIdentity::userId, failure -> {
            throw new AssertionError(failure);
        }));
        assertEquals(1, hits.get());
    }

    @Test
    void unexpectedSuccessStatusIsUnavailableAndOpensTheBreaker() {
        status.set(202);
        for (int i = 0; i < 4; i++) {
            assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        }
        assertEquals(4, hits.get());
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(4, hits.get());
    }

    @Test
    void wildcardSuccessMediaTypeIsUnavailable() {
        contentType.set("*/*");
        Result<VerifiedIdentity, InterServiceHttpFailure> wire = execute();
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals(200, unavailable.status().orElseThrow());
        assertEquals("http_error", unavailable.reason());
        assertEquals(1, hits.get());
    }

    @Test
    void unexpectedSuccessMediaTypeIsUnavailable() {
        contentType.set("text/plain");
        Result<VerifiedIdentity, InterServiceHttpFailure> wire = execute();
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals(200, unavailable.status().orElseThrow());
        assertEquals("http_error", unavailable.reason());
        assertEquals(1, hits.get());
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(2, hits.get());
    }

    @Test
    void uppercaseUuidIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER.toString().toUpperCase() + "\",\"sessionId\":\"" + SESSION
                + "\",\"checkedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(1, hits.get());
    }

    @Test
    void base64UuidIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + base64Uuid(USER) + "\",\"sessionId\":\"" + SESSION
                + "\",\"checkedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
        assertEquals(1, hits.get());
    }

    @Test
    void authorityOutageIsUnavailable() {
        status.set(503);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"iam_identity_unavailable\"}"));
        Result<VerifiedIdentity, IdentityVerificationFailure> result = port().verifyCurrent();
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), result);
        assertTrue(hits.get() >= 1);
    }

    @Test
    void anonymousCallerDoesNotDispatch() {
        IdentityPort anonymous = new RemoteIdentityPort(identity(Optional.empty(), Optional.empty()), http,
                IamIdentityVerificationProtocol.DESTINATION);
        assertThrows(UnauthenticatedCallerException.class, anonymous::verifyCurrent);
        assertEquals(0, hits.get());
    }

    @Test
    void deniedFailureIsNeverAnUncheckedTransportException() {
        status.set(404);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"not_found\"}"));
        assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE), port().verifyCurrent());
    }

    private IdentityPort port() {
        return new RemoteIdentityPort(identity(Optional.of(USER), Optional.of(SESSION)), http,
                IamIdentityVerificationProtocol.DESTINATION);
    }

    private Result<VerifiedIdentity, InterServiceHttpFailure> execute() {
        return http.execute(IamIdentityVerificationProtocol.DESTINATION,
                InterServiceCall.replaySafePost(IamIdentityVerificationProtocol.PATH,
                        new IdentityVerificationRequest(IamIdentityVerificationProtocol.KIND),
                        InterServiceCallAuth.DELEGATED),
                new IamIdentityVerificationContract(USER, SESSION));
    }

    private Optional<OpaqueCredential> directUser() {
        return Optional.of(new OpaqueCredential(iamCompact));
    }

    private static IdentityContext identity(Optional<UUID> user, Optional<UUID> session) {
        return new IdentityContext() {
            @Override
            public Optional<UUID> userId() {
                return user;
            }

            @Override
            public Optional<UUID> sessionId() {
                return session;
            }
        };
    }

    private static SSLContext serverContext(CredentialCertificates.Issued tls) throws Exception {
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
            @Override
            public T getObject() {
                return supplier.get();
            }

            @Override
            public T getObject(Object... args) throws BeansException {
                return supplier.get();
            }

            @Override
            public T getIfAvailable() {
                return supplier.get();
            }

            @Override
            public T getIfUnique() {
                return supplier.get();
            }
        };
    }

    private static String base64Uuid(UUID id) {
        byte[] bytes = new byte[16];
        ByteBuffer.wrap(bytes).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
