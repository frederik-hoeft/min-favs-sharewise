package de.hsh.favs.sharewise.groups.internal.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationRequest;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.UnauthenticatedCallerException;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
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

class RemoteGroupAuthorizationPortTests {
    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");
    private static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");
    private static final UUID USER = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID SESSION = UUID.fromString("12345678-1234-4123-8123-1234567890ac");
    private static final UUID GROUP = UUID.fromString("019ab800-0000-7000-8000-000000000301");
    private static final JwtCredentialProfile IAM_PROFILE = new JwtCredentialProfile(
            "iam-access", "https://iam.sharewise.test", "sw-iam-access+jwt", Set.of("sw-api-v1"),
            JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);

    @TempDir Path directory;
    private HttpsServer server;
    private ExecutorService serverWorkers;
    private InterServiceHttpClient http;
    private String iamCompact;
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
        Path trustFile = CredentialCertificates.writePem(directory, "transport-ca.pem", transportCa.pem());
        CredentialCertificates.Authority credentialCa = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
        CredentialCertificates.Issued serviceLeaf = CredentialCertificates.issue(credentialCa,
                JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), CERT_NBF, CERT_EXP);
        CredentialCertificates.Issued iamLeaf = CredentialCertificates.issue(credentialCa,
                CredentialCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        JwtCredentialCodec iamCodec = new JwtCredentialCodec(IAM_PROFILE,
                iamLeaf.signer(credentialCa.trust(CredentialCertificates.iamPolicy()), CLOCK), CLOCK);
        iamCompact = iamCodec.sign(new JwtIssueRequest(USER, SESSION.toString(), "remote-group-test",
                NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.plusSeconds(180), Optional.empty(), Map.of()));
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"MEMBER\",\"verifiedAt\":\"" + NOW + "\"}"));
        contentType.set("application/json");
        status.set(200);
        hits.set(0);
        server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        serverWorkers = Executors.newCachedThreadPool();
        server.setExecutor(serverWorkers);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext(tls)));
        server.createContext(GroupMembershipVerificationProtocol.PATH, exchange -> {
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
                GroupMembershipVerificationProtocol.DESTINATION,
                URI.create("https://localhost:" + server.getAddress().getPort()),
                GroupMembershipVerificationProtocol.AUDIENCE, true,
                DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO));
        http = InterServiceHttpClients.create(List.of(endpoint), FINANCE,
                serviceLeaf.signer(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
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
    void matchingMemberIsSuccessAndNotATransportFailure() {
        VerifiedGroupMembership verified = port().verifyCurrent(GROUP).fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
        assertEquals(USER, verified.userId());
        assertEquals(GROUP, verified.groupId());
        assertEquals(GroupRole.MEMBER, verified.role());
        assertEquals("{\"kind\":\"membership\",\"scope\":\"" + GROUP + "\"}", posted.get());
        assertEquals(1, hits.get());
        assertTrue(authorization.get().startsWith("Bearer "));
        assertEquals("Bearer " + iamCompact, delegated.get());
    }

    @Test
    void matchingAdminIsSuccessAndNotATransportFailure() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"ADMIN\",\"verifiedAt\":\"" + NOW + "\"}"));
        VerifiedGroupMembership verified = port().verifyCurrent(GROUP).fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
        assertEquals(GroupRole.ADMIN, verified.role());
        assertEquals(1, hits.get());
    }

    @Test
    void missingGroupIsAuthoritativeDenial() {
        status.set(404);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"group_not_found\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.INELIGIBLE), port().verifyCurrent(GROUP));
    }

    @Test
    void contradictoryProblemStatusIsUnavailable() {
        status.set(404);
        contentType.set("application/problem+json");
        body.set(utf8("{\"status\":503,\"title\":42,\"code\":\"group_not_found\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(1, hits.get());
    }

    @Test
    void textPlainGroupNotFoundIsUnavailable() {
        status.set(404);
        contentType.set("text/plain");
        body.set(utf8("{\"code\":\"group_not_found\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(1, hits.get());
    }

    @Test
    void numericProblemCodeOnOutageIsUnavailableWithoutRetry() {
        status.set(503);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":123}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(1, hits.get());
    }

    @Test
    void ordinaryNotFoundIsUnavailable() {
        status.set(404);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"not_found\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void identityMismatchIsProtocolFailure() {
        body.set(utf8("{\"userId\":\"" + UUID.randomUUID() + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"ADMIN\",\"verifiedAt\":\"" + NOW + "\"}"));
        Result<VerifiedGroupMembership, InterServiceHttpFailure> wire = execute();
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void groupMismatchIsProtocolFailure() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + UUID.randomUUID()
                + "\",\"role\":\"ADMIN\",\"verifiedAt\":\"" + NOW + "\"}"));
        Result<VerifiedGroupMembership, InterServiceHttpFailure> wire = execute();
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals(200, unavailable.status().orElseThrow());
        assertEquals("http_error", unavailable.reason());
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void unknownRoleIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"OWNER\",\"verifiedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void unauthorizedIsUnavailable() {
        status.set(401);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"invalid_credential\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void ordinaryForbiddenIsUnavailable() {
        status.set(403);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"access_denied\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void ineligibleCodeOnTheWrongStatusIsUnavailable() {
        status.set(403);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"group_not_found\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void emptySuccessIsUnavailable() {
        body.set(new byte[0]);
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void malformedSuccessIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP + "\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void extraSuccessPropertyIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"MEMBER\",\"verifiedAt\":\"" + NOW + "\",\"admin\":true}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void jsonCharsetIsAccepted() {
        contentType.set("application/json; charset=utf-8");
        VerifiedGroupMembership verified = port().verifyCurrent(GROUP).fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
        assertEquals(USER, verified.userId());
        assertEquals(1, hits.get());
    }

    @Test
    void unexpectedSuccessStatusIsUnavailableAndOpensTheBreaker() {
        status.set(202);
        for (int i = 0; i < 4; i++) {
            assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        }
        assertEquals(4, hits.get());
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(4, hits.get());
    }

    @Test
    void wildcardSuccessMediaTypeIsUnavailable() {
        contentType.set("application/*");
        Result<VerifiedGroupMembership, InterServiceHttpFailure> wire = execute();
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals(200, unavailable.status().orElseThrow());
        assertEquals("http_error", unavailable.reason());
        assertEquals(1, hits.get());
    }

    @Test
    void unexpectedSuccessMediaTypeIsUnavailable() {
        contentType.set("text/plain");
        Result<VerifiedGroupMembership, InterServiceHttpFailure> wire = execute();
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class, wire.fold(value -> null, failure -> failure));
        assertEquals(200, unavailable.status().orElseThrow());
        assertEquals("http_error", unavailable.reason());
        assertEquals(1, hits.get());
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(2, hits.get());
    }

    @Test
    void uppercaseUuidIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER.toString().toUpperCase() + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"MEMBER\",\"verifiedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(1, hits.get());
    }

    @Test
    void base64UuidIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + base64Uuid(GROUP)
                + "\",\"role\":\"MEMBER\",\"verifiedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        assertEquals(1, hits.get());
    }

    @Test
    void invalidVerifiedAtIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"MEMBER\",\"verifiedAt\":\"not-an-instant\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":\"MEMBER\",\"verifiedAt\":1730000000}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void nullRoleIsUnavailable() {
        body.set(utf8("{\"userId\":\"" + USER + "\",\"groupId\":\"" + GROUP
                + "\",\"role\":null,\"verifiedAt\":\"" + NOW + "\"}"));
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), port().verifyCurrent(GROUP));
    }

    @Test
    void authorityOutageIsUnavailable() {
        status.set(503);
        contentType.set("application/problem+json");
        body.set(utf8("{\"code\":\"group_membership_unavailable\"}"));
        Result<VerifiedGroupMembership, GroupAuthorizationVerificationFailure> result = port().verifyCurrent(GROUP);
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), result);
        assertTrue(hits.get() >= 1);
    }

    @Test
    void activeConsumerTransactionIsAnInvariantFailure() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(IllegalStateException.class, () -> port().verifyCurrent(GROUP));
            assertEquals(0, hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void anonymousCallerDoesNotDispatch() {
        GroupAuthorizationPort anonymous = new RemoteGroupAuthorizationPort(
                identity(Optional.empty()), http, GroupMembershipVerificationProtocol.DESTINATION);
        assertThrows(UnauthenticatedCallerException.class, () -> anonymous.verifyCurrent(GROUP));
        assertEquals(0, hits.get());
    }

    private GroupAuthorizationPort port() {
        return new RemoteGroupAuthorizationPort(identity(Optional.of(USER)), http,
                GroupMembershipVerificationProtocol.DESTINATION);
    }

    private Result<VerifiedGroupMembership, InterServiceHttpFailure> execute() {
        return http.execute(GroupMembershipVerificationProtocol.DESTINATION,
                InterServiceCall.replaySafePost(
                        GroupMembershipVerificationProtocol.PATH,
                        new GroupMembershipVerificationRequest(
                                GroupMembershipVerificationProtocol.KIND, GROUP.toString()),
                        InterServiceCallAuth.DELEGATED),
                new GroupMembershipVerificationContract(USER, GROUP));
    }

    private Optional<OpaqueCredential> directUser() {
        return Optional.of(new OpaqueCredential(iamCompact));
    }

    private static String base64Uuid(UUID id) {
        byte[] bytes = new byte[16];
        ByteBuffer.wrap(bytes).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static IdentityContext identity(Optional<UUID> user) {
        return new IdentityContext() {
            @Override
            public Optional<UUID> userId() {
                return user;
            }

            @Override
            public Optional<UUID> sessionId() {
                return user.map(ignored -> SESSION);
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

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
