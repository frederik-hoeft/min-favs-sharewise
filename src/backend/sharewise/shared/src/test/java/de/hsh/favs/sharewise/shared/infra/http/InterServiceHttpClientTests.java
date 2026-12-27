package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.transactions.ActiveTransactionPreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import java.io.IOException;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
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
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class InterServiceHttpClientTests {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");
    private static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");
    private static final ServiceIdentity GROUPS_SERVICE = new ServiceIdentity("groups", "groups-main");
    private static final DestinationId GROUPS = new DestinationId("groups");
    private static final UUID USER = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final String SESSION = "12345678-1234-4123-8123-1234567890ac";
    private static final JwtCredentialProfile IAM_PROFILE = new JwtCredentialProfile(
        "iam-access", "https://iam.sharewise.test", "sw-iam-access+jwt", Set.of("sw-api-v1"),
        JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);

    @TempDir Path directory;
    private HttpsServer server;
    private ExecutorService serverWorkers;
    private final List<InterServiceHttpClient> clients = new CopyOnWriteArrayList<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> delegated = new AtomicReference<>();
    private final AtomicInteger hits = new AtomicInteger();
    private final CopyOnWriteArrayList<String> serviceTokens = new CopyOnWriteArrayList<>();
    private final AtomicInteger verifyHits = new AtomicInteger();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger flakyRemaining = new AtomicInteger(0);
    private final AtomicInteger problemStatus = new AtomicInteger(403);
    private final AtomicReference<byte[]> problemBody = new AtomicReference<>(
        "{\"code\":\"access_denied\"}".getBytes(StandardCharsets.UTF_8));
    private final AtomicReference<String> problemContentType = new AtomicReference<>("application/problem+json");
    private final AtomicReference<String> extraContentType = new AtomicReference<>();
    private final AtomicReference<String> posted = new AtomicReference<>();
    private final AtomicLong chunkedBytesWritten = new AtomicLong();
    private final AtomicBoolean chunkedAborted = new AtomicBoolean();
    private CountDownLatch chunkedFinished = new CountDownLatch(1);
    private final AtomicBoolean slowWriteAborted = new AtomicBoolean();
    private CountDownLatch slowFinished = new CountDownLatch(1);
    private final AtomicBoolean streamAborted = new AtomicBoolean();
    private final AtomicInteger streamFinished = new AtomicInteger();
    private CountDownLatch streamWriting = new CountDownLatch(1);
    private final AtomicInteger stalledFinished = new AtomicInteger();
    private final AtomicReference<byte[]> successBody = new AtomicReference<>(
        "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8));
    private final AtomicReference<String> successContentType = new AtomicReference<>("application/json");
    private Path trustFile;
    private PkixTestCertificates.Issued serviceLeaf;
    private PkixTestCertificates.Authority credentialCa;
    private JwtCredentialCodec iamCodec;
    private JwtCredentialCodec iamVerifier;
    private ServiceCredentialVerifier inboundServices;
    private final AtomicReference<String> admittedPrincipal = new AtomicReference<>();
    private final AtomicReference<String> admittedUser = new AtomicReference<>();

    @BeforeEach
    void startServer() throws Exception {
        successBody.set("{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8));
        successContentType.set("application/json");
        problemContentType.set("application/problem+json");
        extraContentType.set(null);
        chunkedBytesWritten.set(0);
        chunkedAborted.set(false);
        chunkedFinished = new CountDownLatch(1);
        slowWriteAborted.set(false);
        slowFinished = new CountDownLatch(1);
        streamAborted.set(false);
        streamFinished.set(0);
        streamWriting = new CountDownLatch(1);
        stalledFinished.set(0);
        PkixTestCertificates.Authority transportCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued tls = PkixTestCertificates.dnsServer(transportCa, "localhost", CERT_NBF, CERT_EXP);
        trustFile = directory.resolve("transport-ca.pem");
        Files.writeString(trustFile, transportCa.pem());
        credentialCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        serviceLeaf = PkixTestCertificates.issue(credentialCa,
            JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued iamLeaf = PkixTestCertificates.issue(credentialCa,
            PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        iamCodec = new JwtCredentialCodec(IAM_PROFILE,
            iamLeaf.signing(credentialCa.trust(PkixTestCertificates.iamPolicy()), CLOCK), CLOCK);
        iamVerifier = new JwtCredentialCodec(IAM_PROFILE,
            iamLeaf.verifying(credentialCa.trust(PkixTestCertificates.iamPolicy()), CLOCK), CLOCK);
        JwtCredentialProfile inboundService = new JwtCredentialProfile(
            "service", FINANCE.issuer(), ServiceCredentialVerifier.TOKEN_TYPE, Set.of("urn:sharewise:api:groups"),
            JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
            ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        inboundServices = new ServiceCredentialVerifier(List.of(new JwtCredentialCodec(inboundService,
            new PkixJwtSignatureService(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            CLOCK)));
        admittedPrincipal.set(null);
        admittedUser.set(null);
        serviceTokens.clear();
        SSLContext serverTls = serverContext(tls);
        server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        serverWorkers = Executors.newCachedThreadPool();
        server.setExecutor(serverWorkers);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        server.createContext("/v1/verify", exchange -> {
            hits.incrementAndGet();
            verifyHits.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            delegated.set(exchange.getRequestHeaders().getFirst("ShareWise-Delegated-Authorization"));
            int code = status.get();
            byte[] body = successBody.get();
            String contentType = successContentType.get();
            if (code == 200 && !admitInbound(exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("ShareWise-Delegated-Authorization"))) {
                code = 401;
                body = "{\"code\":\"invalid_credential\"}".getBytes(StandardCharsets.UTF_8);
                contentType = "application/problem+json";
            }
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(code, body.length);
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
        server.createContext("/v1/problem", exchange -> {
            hits.incrementAndGet();
            byte[] body = problemBody.get();
            exchange.getResponseHeaders().set("Content-Type", problemContentType.get());
            String extra = extraContentType.get();
            if (extra != null) {
                exchange.getResponseHeaders().add("Content-Type", extra);
            }
            exchange.sendResponseHeaders(problemStatus.get(), body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/v1/chunked-error", exchange -> {
            hits.incrementAndGet();
            chunkedBytesWritten.set(0);
            exchange.getResponseHeaders().set("Content-Type", "application/problem+json");
            exchange.sendResponseHeaders(403, 0);
            byte[] chunk = "x".repeat(1024).getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = exchange.getResponseBody()) {
                for (int i = 0; i < 1_024; i++) {
                    output.write(chunk);
                    chunkedBytesWritten.addAndGet(chunk.length);
                    output.flush();
                }
            } catch (IOException aborted) {
                chunkedAborted.set(true);
            } finally {
                chunkedFinished.countDown();
            }
        });
        server.createContext("/v1/slow-stream", exchange -> {
            hits.incrementAndGet();
            byte[] chunk = "x".repeat(256).getBytes(StandardCharsets.UTF_8);
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(chunk);
                    output.flush();
                    streamWriting.countDown();
                    for (int i = 0; i < 1_023; i++) {
                        output.write(chunk);
                        output.flush();
                        Thread.sleep(50);
                    }
                }
            } catch (IOException aborted) {
                streamAborted.set(true);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                streamWriting.countDown();
                streamFinished.incrementAndGet();
            }
        });
        server.createContext("/v1/slow-body", exchange -> {
            hits.incrementAndGet();
            int remaining = flakyRemaining.getAndUpdate(value -> value > 0 ? value - 1 : 0);
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            if (remaining > 0) {
                try {
                    Thread.sleep(1_500);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            } catch (IOException ignored) {
                // Content-Length stall may finish the write after the client times out.
            } finally {
                stalledFinished.incrementAndGet();
            }
        });
        server.createContext("/v1/slow", exchange -> {
            hits.incrementAndGet();
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            try {
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            } catch (IOException aborted) {
                slowWriteAborted.set(true);
            } finally {
                slowFinished.countDown();
            }
        });
        server.createContext("/v1/flaky", exchange -> {
            hits.incrementAndGet();
            String bearer = exchange.getRequestHeaders().getFirst("Authorization");
            if (bearer != null) {
                serviceTokens.add(bearer);
            }
            int remaining = flakyRemaining.getAndUpdate(value -> value > 0 ? value - 1 : 0);
            int code = remaining > 0 ? 503 : 200;
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/v1/drop", exchange -> {
            hits.incrementAndGet();
            exchange.close();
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
    void httpsCallAttachesServiceJwtAndDirectUserTokenAndDoesNotFollowRedirects() throws Exception {
        String iamCompact = iamCodec.sign(new JwtIssueRequest(USER, SESSION, "iam-jti", NOW, NOW,
            NOW.plusSeconds(120), Optional.empty(), Map.of()));
        InterServiceHttpClient client = client(true, () -> Optional.of(new OpaqueCredential(iamCompact)));
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertTrue(authorization.get().startsWith("Bearer ey"));
        SignedJWT jwt = SignedJWT.parse(authorization.get().substring(7));
        assertEquals("urn:sharewise:api:groups", jwt.getJWTClaimsSet().getAudience().getFirst());
        assertEquals("Bearer " + iamCompact, delegated.get());
        assertEquals("finance", admittedPrincipal.get());
        assertEquals(USER.toString(), admittedUser.get());
        int verifyBeforeRedirect = verifyHits.get();
        Result<Probe, InterServiceHttpFailure> redirect = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/gone"), Probe.class);
        InterServiceHttpFailure redirectFailure = redirect.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class, redirectFailure);
        assertEquals("redirect", ((InterServiceHttpFailure.Unavailable) redirectFailure).reason());
        assertEquals(verifyBeforeRedirect, verifyHits.get());
        assertThrows(IllegalArgumentException.class, () -> InterServiceCall.get("//evil.example/steal"));
        assertThrows(IllegalArgumentException.class, () -> InterServiceCall.get("/v1/verify#x"));
        assertThrows(IllegalArgumentException.class, () -> InterServiceCall.uncertain(HttpMethod.GET, "/v1/verify"));
    }

    @Test
    void expiredDelegatedIamIsUnauthorizedWithoutAdmittingTheUser() {
        String expired = iamCodec.sign(new JwtIssueRequest(USER, SESSION, "expired-jti", NOW.minusSeconds(180),
            NOW.minusSeconds(180), NOW.minusSeconds(120), Optional.empty(), Map.of()));
        InterServiceHttpClient client = client(true, () -> Optional.of(new OpaqueCredential(expired)));
        Result<Probe, InterServiceHttpFailure> stale = client.execute(GROUPS,
            InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
        InterServiceHttpFailure.Unavailable unauthorized = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            stale.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("unauthorized", unauthorized.reason());
        assertEquals(Optional.of(401), unauthorized.status());
        assertNull(admittedUser.get());
        assertNull(admittedPrincipal.get());
    }

    @Test
    void rejectedServiceJwtIsUnauthorized() {
        PkixTestCertificates.Issued groupsLeaf = PkixTestCertificates.issue(credentialCa,
            JwtSignerName.service(GROUPS_SERVICE.principal(), GROUPS_SERVICE.deployment()), CERT_NBF, CERT_EXP);
        InterServiceHttpClient impersonating = client(GROUPS_SERVICE, groupsLeaf, false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> rejected = impersonating.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unauthorized = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            rejected.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("unauthorized", unauthorized.reason());
        assertEquals(Optional.of(401), unauthorized.status());
        assertNull(admittedPrincipal.get());
        assertNull(admittedUser.get());
    }

    @Test
    void serviceOnlyCallDoesNotForwardAvailableIam() {
        String iamCompact = iamCodec.sign(new JwtIssueRequest(USER, SESSION, "iam-jti", NOW, NOW,
            NOW.plusSeconds(120), Optional.empty(), Map.of()));
        InterServiceHttpClient client = client(true, () -> Optional.of(new OpaqueCredential(iamCompact)));
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertNull(delegated.get());
        assertEquals("finance", admittedPrincipal.get());
        assertNull(admittedUser.get());
    }

    private boolean admitInbound(String authorizationHeader, String delegatedHeader) {
        admittedPrincipal.set(null);
        admittedUser.set(null);
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            return false;
        }
        try {
            String principal = inboundServices.verify(authorizationHeader.substring(7))
                .serviceIdentity().orElseThrow().principal();
            String user = null;
            if (delegatedHeader != null) {
                if (!delegatedHeader.startsWith("Bearer ")) {
                    return false;
                }
                user = iamVerifier.verifyPrimary(delegatedHeader.substring(7)).userId().toString();
            }
            admittedPrincipal.set(principal);
            admittedUser.set(user);
            return true;
        } catch (RuntimeException rejected) {
            return false;
        }
    }

    @Test
    void mediatedOrDisabledDelegationOmitsUserTokenAndForbiddenIsUnavailable() {
        InterServiceHttpClient withoutDelegation = client(false, () -> Optional.of(new OpaqueCredential("secret")));
        withoutDelegation.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals(null, delegated.get());
        status.set(403);
        hits.set(0);
        InterServiceHttpClient forbidden = client(true, Optional::empty);
        Result<Probe, InterServiceHttpFailure> refused = forbidden.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            refused.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(403), unavailable.status());
        assertEquals(1, hits.get());
        status.set(200);
        Result<Probe, InterServiceHttpFailure> recovered = forbidden.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void requiredDelegationWithoutMaterialDoesNotCallTheNetwork() {
        hits.set(0);
        InterServiceHttpClient client = client(true, Optional::empty);
        Result<Probe, InterServiceHttpFailure> missing = client.execute(GROUPS,
            InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
        InterServiceHttpFailure failure = missing.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class, failure);
        assertEquals("delegation_missing", ((InterServiceHttpFailure.Unavailable) failure).reason());
        assertEquals(0, hits.get());
    }

    @Test
    void invalidCredentialIsUnavailableAndPostSerializesTheBody() {
        InterServiceHttpClient client = client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> unauthorized = client.execute(GROUPS,
            InterServiceCall.get("/v1/unauth"), Probe.class);
        InterServiceHttpFailure failure = unauthorized.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failure);
        assertEquals("unauthorized", unavailable.reason());
        assertEquals(Optional.of(401), unavailable.status());
        assertEquals(Optional.of("invalid_credential"), unavailable.problemCode());
        Result<Probe, InterServiceHttpFailure> postedCall = client.execute(GROUPS,
            InterServiceCall.post("/v1/echo", Map.of("kind", "membership"), InterServiceCallAuth.SERVICE_ONLY),
            Probe.class);
        assertEquals("true", postedCall.fold(Probe::ok, err -> { throw new AssertionError(err); }));
        assertTrue(posted.get().contains("membership"));
    }

    @Test
    void problemDocumentsPreserveStatusWithoutInferringDenial() {
        InterServiceHttpFailure.Unavailable forbidden = problem(403, utf8("{\"code\":\"access_denied\"}"));
        assertEquals("http_error", forbidden.reason());
        assertEquals(Optional.of(403), forbidden.status());
        assertEquals(Optional.of("access_denied"), forbidden.problemCode());

        InterServiceHttpFailure.Unavailable nested = problem(403,
            utf8("{\"error\":{\"code\":\"invalid_credential\"},\"detail\":\"nested\"}"));
        assertEquals("http_error", nested.reason());
        assertEquals(Optional.of(403), nested.status());
        assertEquals(Optional.empty(), nested.problemCode());

        InterServiceHttpFailure.Unavailable duplicate = problem(403,
            utf8("{\"code\":\"access_denied\",\"code\":\"invalid_credential\"}"));
        assertEquals("http_error", duplicate.reason());
        assertEquals(Optional.empty(), duplicate.problemCode());

        InterServiceHttpFailure.Unavailable malformed = problem(500, utf8("{not json"));
        assertEquals("http_error", malformed.reason());
        assertEquals(Optional.of(500), malformed.status());
        assertEquals(Optional.empty(), malformed.problemCode());

        InterServiceHttpFailure.Unavailable numeric = problem(403, utf8("{\"code\":123}"));
        assertEquals(Optional.empty(), numeric.problemCode());
        assertEquals("http_error", numeric.reason());

        InterServiceHttpFailure.Unavailable oversize = problem(403, oversizeInvalidCredential());
        assertEquals("http_error", oversize.reason());
        assertEquals(Optional.of(403), oversize.status());
        assertEquals(Optional.empty(), oversize.problemCode());

        InterServiceHttpFailure.Unavailable exactLimit = problem(403, paddedProblem("access_denied", 8_192));
        assertEquals(Optional.of("access_denied"), exactLimit.problemCode());

        InterServiceHttpFailure.Unavailable contradictory = problem(403,
            utf8("{\"status\":503,\"title\":42,\"code\":\"access_denied\"}"));
        assertEquals("http_error", contradictory.reason());
        assertEquals(Optional.of(403), contradictory.status());
        assertEquals(Optional.empty(), contradictory.problemCode());
    }

    @Test
    void textPlainJsonDoesNotEstablishDenial() {
        problemStatus.set(404);
        problemContentType.set("text/plain");
        problemBody.set(utf8("{\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = client(false, Optional::empty);
        ResponseContract<Probe> contract = new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("unused");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                    return Optional.of(InterServiceHttpFailure.denied(destination, status, "group_not_found"));
                }
                return Optional.empty();
            }
        };
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            contract);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(404), unavailable.status());
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, hits.get());
    }

    @Test
    void contradictoryProblemMembersDoNotEstablishDenial() {
        problemStatus.set(404);
        problemBody.set(utf8("{\"status\":503,\"title\":42,\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            groupNotFoundContract());
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, hits.get());
    }

    @Test
    void ambiguousContentTypeDoesNotEstablishDenial() {
        extraContentType.set("text/plain");
        problemStatus.set(404);
        problemBody.set(utf8("{\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            groupNotFoundContract());
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, hits.get());
    }

    @Test
    void malformedClaimedProblemOnTransientStatusIsNotRetried() {
        problemStatus.set(503);
        problemBody.set(utf8("{\"code\":123}"));
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(503), unavailable.status());
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, hits.get());
    }

    @Test
    void malformedSuccessJsonIsUnavailableWithWireStatus() {
        assertMalformedSuccess("{\"permitted\":\"true\",\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class);
        assertMalformedSuccess("{\"permitted\":true,\"user\":42,\"revision\":1}", AuthorityResponse.class);
        assertMalformedSuccess("{\"permitted\":true,\"user\":\"alice\",\"revision\":1.5}", AuthorityResponse.class);
        assertMalformedSuccess("{\"permitted\":true,\"user\":\"alice\",\"revision\":1,\"extra\":0}",
            AuthorityResponse.class);
        assertMalformedSuccess("{\"permitted\":true,\"permitted\":false,\"user\":\"alice\",\"revision\":1}",
            AuthorityResponse.class);
        assertMalformedSuccess("{\"permitted\":null,\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class);
        assertMalformedSuccess("{\"role\":1}", RoleResponse.class);
        successBody.set(utf8("{\"permitted\":true,\"user\":\"alice\",\"revision\":1}"));
        Result<AuthorityResponse, InterServiceHttpFailure> ok = client(false, Optional::empty)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), AuthorityResponse.class);
        assertEquals(new AuthorityResponse(true, "alice", 1),
            ok.fold(value -> value, failure -> { throw new AssertionError(failure); }));
        successBody.set(utf8("{\"role\":\"ADMIN\"}"));
        Result<RoleResponse, InterServiceHttpFailure> role = client(false, Optional::empty)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), RoleResponse.class);
        assertEquals(new RoleResponse(Role.ADMIN),
            role.fold(value -> value, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void oversizedSuccessJsonIsUnavailableWithoutPublishingTheBody() {
        successBody.set(paddedOk(8_193));
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> oversize = client.execute(GROUPS,
            InterServiceCall.replaySafePost("/v1/verify", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
            Probe.class);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            oversize.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(1, hits.get());
    }

    @Test
    void chunkedOversizedErrorStopsReadingInsteadOfDraining() throws Exception {
        InterServiceHttpClient client = client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> oversize = client.execute(GROUPS, InterServiceCall.get("/v1/chunked-error"),
            Probe.class);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            oversize.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(Optional.of(403), failure.status());
        assertTrue(chunkedFinished.await(2, TimeUnit.SECONDS), "peer did not finish the overflow write");
        assertTrue(chunkedAborted.get(), "overflow did not cancel the peer subscription");
        assertTrue(chunkedBytesWritten.get() < 256_000, "client drained the chunked error body: "
            + chunkedBytesWritten.get());
    }

    @Test
    void replaySafePostRetriesTransientFailure() {
        flakyRemaining.set(1);
        try (InterServiceHttpClient client = client(false, Optional::empty)) {
            Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS,
                InterServiceCall.replaySafePost("/v1/flaky", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
                Probe.class);
            assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(2, hits.get());
            assertEquals(2, serviceTokens.size());
            assertTrue(serviceTokens.get(0).startsWith("Bearer "));
            assertTrue(serviceTokens.get(1).startsWith("Bearer "));
            assertNotEquals(serviceJwtId(serviceTokens.get(0)), serviceJwtId(serviceTokens.get(1)));
        }
    }

    @Test
    void recognizedDenialIsUnavailableToTheCallerAndDoesNotRetry() {
        problemStatus.set(404);
        problemBody.set(utf8("{\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = client(false, Optional::empty);
        ResponseContract<Probe> contract = new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("unused");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                    return Optional.of(InterServiceHttpFailure.denied(destination, status, "group_not_found"));
                }
                return Optional.empty();
            }
        };
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> denied = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            contract);
        InterServiceHttpFailure.Denied failure = assertInstanceOf(InterServiceHttpFailure.Denied.class,
            denied.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals(404, failure.status());
        assertEquals(Optional.of("group_not_found"), failure.problemCode());
        assertEquals(1, hits.get());
    }

    @Test
    void mismatchedSuccessBodyIsProtocolFailureWithoutRetry() {
        successBody.set(utf8("{\"ok\":\"true\"}"));
        InterServiceHttpClient client = client(false, Optional::empty);
        ResponseContract<Probe> contract = new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("identity_mismatch");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                return Optional.empty();
            }
        };
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            contract);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("identity_mismatch", unavailable.reason());
        assertEquals(Optional.of(200), unavailable.status());
        assertEquals(1, hits.get());
    }

    @Test
    void unexpectedSuccessStatusIsProtocolFailureWithoutRetryAndOpensTheBreaker() {
        status.set(202);
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("http_error", unavailable.reason());
            assertEquals(Optional.of(202), unavailable.status());
        }
        assertEquals(4, hits.get());
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(4, hits.get());
    }

    @Test
    void wildcardSuccessMediaTypeIsProtocolFailureWithoutRetry() {
        successContentType.set("application/*+json");
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(200), unavailable.status());
        assertEquals(1, hits.get());
    }

    @Test
    void unexpectedSuccessMediaTypeIsProtocolFailureWithoutRetry() {
        successContentType.set("text/plain");
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(200), unavailable.status());
        assertEquals(1, hits.get());
    }

    @Test
    void saturatedBulkheadDoesNotBlockAnotherDestination() throws Exception {
        DestinationResiliencePolicy tight = testResilience().withBulkheadPermits(1);
        HttpDestination groups = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, tight);
        DestinationId iam = new DestinationId("iam");
        HttpDestination iamEndpoint = new HttpDestination(iam, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:iam", false, tight);
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(groups, iamEndpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch started = new CountDownLatch(1);
            Future<Result<Probe, InterServiceHttpFailure>> slow = pool.submit(() -> {
                started.countDown();
                return client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class);
            });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            Thread.sleep(80);
            Result<Probe, InterServiceHttpFailure> shed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("bulkhead", ((InterServiceHttpFailure.Unavailable) shed.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            Result<Probe, InterServiceHttpFailure> other = client.execute(iam, InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", other.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals("true", slow.get().fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void uncertainTimeoutDoesNotRetry() {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> timedOut = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/slow"), Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            timedOut.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("timeout", unavailable.reason());
        assertEquals(1, hits.get());
    }

    @Test
    void replaySafeGetRetriesTransientFailureAndUncertainCallsDoNot() {
        flakyRemaining.set(1);
        InterServiceHttpClient client = client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/flaky"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, hits.get());
        hits.set(0);
        flakyRemaining.set(1);
        Result<Probe, InterServiceHttpFailure> write = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/flaky"), Probe.class);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            write.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals(1, hits.get());
    }

    @Test
    void rateLimitIsUnavailableAndHostnameMismatchIsTls() {
        status.set(429);
        InterServiceHttpClient client = client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> limited = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            limited.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        HttpDestination loopback = new HttpDestination(GROUPS,
            URI.create("https://127.0.0.1:" + port()), "urn:sharewise:api:groups",
            false, testResilience());
        InterServiceHttpClient mismatched = register(InterServiceHttpClients.create(List.of(loopback), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        int beforeTls = hits.get();
        Result<Probe, InterServiceHttpFailure> tls = mismatched.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("tls", ((InterServiceHttpFailure.Unavailable) tls.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(beforeTls, hits.get());
    }

    @Test
    void repeatedTransportFailuresOpenTheBreakerThenRecover() throws Exception {
        status.set(503);
        InterServiceHttpClient client = client(false, Optional::empty);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        }
        int openedHits = hits.get();
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(openedHits, hits.get());
        status.set(200);
        Thread.sleep(80);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void halfOpenRetryableFailureDoesNotRetry() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withBreakerWait(Duration.ofMillis(50)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        status.set(503);
        for (int i = 0; i < 4; i++) {
            client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        }
        int openHits = hits.get();
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) client.execute(GROUPS,
            InterServiceCall.get("/v1/verify"), Probe.class).fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
        assertEquals(openHits, hits.get());
        Thread.sleep(80);
        Result<Probe, InterServiceHttpFailure> probe = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            probe.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(503), unavailable.status());
        assertEquals(openHits + 1, hits.get());
    }

    @Test
    void timeoutThenSuccessfulRetryOpensTheBreaker() {
        flakyRemaining.set(1);
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, DestinationResiliencePolicy.defaults()
                .withRequestTimeout(Duration.ofMillis(200))
                .withMaxRetries(1)
                .withRetryBackoff(Duration.ZERO)
                .withBreaker(2, 2, 50.0f));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/slow-body"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, hits.get());
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(2, hits.get());
    }

    @Test
    void stalledBodyTimesOutAndReplaySafeRetryGetsAFreshAttempt() {
        flakyRemaining.set(1);
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/slow-body"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, hits.get());
    }

    @Test
    void stalledBodyTimeoutIsRecordedAsBreakerFailure() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200))
                .withMaxRetries(0));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        hits.set(0);
        flakyRemaining.set(100);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> timedOut = client.execute(GROUPS,
                InterServiceCall.get("/v1/slow-body"), Probe.class);
            assertEquals("timeout", ((InterServiceHttpFailure.Unavailable) timedOut.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
        }
        int openedHits = hits.get();
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(openedHits, hits.get());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (stalledFinished.get() < 4 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(4, stalledFinished.get());
    }

    @Test
    void timeoutCancelsAStalledChunkedBody() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200))
                .withMaxRetries(0));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        Result<Probe, InterServiceHttpFailure> timedOut = client.execute(GROUPS,
            InterServiceCall.get("/v1/slow-stream"), Probe.class);
        assertEquals("timeout", ((InterServiceHttpFailure.Unavailable) timedOut.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (streamFinished.get() < 1 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(1, streamFinished.get());
        assertTrue(streamAborted.get(), "timeout did not abort the peer write");
    }

    @Test
    void bulkheadIsHeldDuringRetryBackoff() throws Exception {
        AtomicInteger signedAttempts = new AtomicInteger();
        JwtSignatureService signatures = serviceLeaf.signing(
            credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK);
        JwtSignatureService counting = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                String token = signatures.sign(tokenType, claims);
                signedAttempts.incrementAndGet();
                return token;
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                return signatures.verify(token, expectedType);
            }
        };
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withBulkheadPermits(1)
                .withRetryBackoff(Duration.ofMillis(400)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            counting, trustFile, provider(() -> Optional::empty), CLOCK));
        status.set(503);
        hits.set(0);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Result<Probe, InterServiceHttpFailure>> retrying = pool.submit(
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (hits.get() < 1 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, hits.get());
            assertFalse(retrying.isDone());
            assertEquals(1, signedAttempts.get());
            Result<Probe, InterServiceHttpFailure> shed = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("bulkhead", ((InterServiceHttpFailure.Unavailable) shed.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            assertEquals(1, hits.get());
            retrying.get(2, TimeUnit.SECONDS);
            assertEquals(2, hits.get());
            assertEquals(2, signedAttempts.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentHalfOpenAllowsOnlyOneProbe() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withBreakerWait(Duration.ofMillis(50)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        status.set(503);
        for (int i = 0; i < 4; i++) {
            client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        }
        int openHits = hits.get();
        Thread.sleep(80);
        status.set(200);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Result<Probe, InterServiceHttpFailure>> first = pool.submit(() -> {
                ready.countDown();
                go.await(2, TimeUnit.SECONDS);
                return client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class);
            });
            Future<Result<Probe, InterServiceHttpFailure>> second = pool.submit(() -> {
                ready.countDown();
                go.await(2, TimeUnit.SECONDS);
                return client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class);
            });
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            go.countDown();
            Result<Probe, InterServiceHttpFailure> a = first.get(3, TimeUnit.SECONDS);
            Result<Probe, InterServiceHttpFailure> b = second.get(3, TimeUnit.SECONDS);
            long open = Stream.of(a, b)
                .filter(Result::isFailure)
                .map(result -> result.fold(value -> "", failure ->
                    failure instanceof InterServiceHttpFailure.Unavailable unavailable ? unavailable.reason() : ""))
                .filter("circuit_open"::equals)
                .count();
            assertEquals(1, open, "exactly one concurrent call should see circuit_open");
            assertEquals(openHits + 1, hits.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void slowSigningIsExcludedFromRequestTimeout() {
        JwtSignatureService signatures = serviceLeaf.signing(
            credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK);
        JwtSignatureService delayed = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return signatures.sign(tokenType, claims);
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                return signatures.verify(token, expectedType);
            }
        };
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            delayed, trustFile, provider(() -> Optional::empty), CLOCK));
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void interruptCancelsTheExchangeWithoutRetry() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofSeconds(5)));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        hits.set(0);
        AtomicReference<Result<Probe, InterServiceHttpFailure>> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                outcome.set(client.execute(GROUPS, InterServiceCall.get("/v1/slow-stream"), Probe.class));
            } finally {
                done.countDown();
            }
        });
        try {
            worker.start();
            assertTrue(streamWriting.await(2, TimeUnit.SECONDS), "stream never started writing");
            assertEquals(1, hits.get());
            worker.interrupt();
            assertTrue(done.await(2, TimeUnit.SECONDS));
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                outcome.get().fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(1, hits.get());
            assertTrue(worker.isInterrupted());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (streamFinished.get() < 1 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, streamFinished.get());
            assertTrue(streamAborted.get(), "interrupt did not abort the peer write");
        } finally {
            worker.interrupt();
            worker.join(2_000);
        }
    }

    @Test
    void preInterruptedCallDoesNotHitTheWire() {
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        Thread.currentThread().interrupt();
        try {
            Result<Probe, InterServiceHttpFailure> interrupted =
                client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                interrupted.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(0, hits.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void refusalsDoNotOpenTheBreaker() {
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        for (int i = 0; i < 8; i++) {
            Result<Probe, InterServiceHttpFailure> refused = client.execute(GROUPS, InterServiceCall.get("/v1/unauth"),
                Probe.class);
            assertEquals("unauthorized", ((InterServiceHttpFailure.Unavailable) refused.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
        }
        status.set(200);
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void closeStopsFurtherDispatch() {
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        client.close();
        client.close();
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> closed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                closed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("local", unavailable.reason());
        }
        assertEquals(0, hits.get());
        try (InterServiceHttpClient recoveredClient = client(false, Optional::empty)) {
            Result<Probe, InterServiceHttpFailure> recovered = recoveredClient.execute(GROUPS,
                InterServiceCall.get("/v1/verify"), Probe.class);
            assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        }
    }

    @Test
    void closedPortConnectFailureDoesNotUseApplicationRetry() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS,
            URI.create("https://127.0.0.1:1"), "urn:sharewise:api:groups", false,
            testResilience().withMaxRetries(0));
        try (InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
                serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
                trustFile, provider(() -> Optional::empty), CLOCK))) {
            Result<Probe, InterServiceHttpFailure> get = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable getFailure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                get.fold(value -> { throw new AssertionError(value); }, err -> err));
            assertEquals("transport", getFailure.reason());
            Result<Probe, InterServiceHttpFailure> post = client.execute(GROUPS,
                InterServiceCall.uncertain(HttpMethod.POST, "/v1/verify"), Probe.class);
            InterServiceHttpFailure.Unavailable postFailure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                post.fold(value -> { throw new AssertionError(value); }, err -> err));
            assertEquals("transport", postFailure.reason());
        }
    }

    @Test
    void uncertainPostPeerDisconnectIsOneApplicationDispatch() {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience().withMaxRetries(0));
        InterServiceHttpClient client = register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            trustFile, provider(() -> Optional::empty), CLOCK));
        hits.set(0);
        Result<Probe, InterServiceHttpFailure> dropped = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/drop"), Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            dropped.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("transport", unavailable.reason());
        assertEquals(1, hits.get());
    }

    @Test
    void activeTransactionIsRejectedBeforeTheWire() {
        InterServiceHttpClient client = client(false, Optional::empty, List.of(new ActiveTransactionPreExecutionGuard()));
        hits.set(0);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            Result<Probe, InterServiceHttpFailure> blocked = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("transaction_active", ((InterServiceHttpFailure.Unavailable) blocked.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            assertEquals(0, hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void compositionWithoutATransactionGuardDoesNotInspectDatabaseTransactions() {
        InterServiceHttpClient client = client(false, Optional::empty);
        hits.set(0);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            Result<Probe, InterServiceHttpFailure> allowed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("true", allowed.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(1, hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void wrongTrustAndUnknownDestinationFailClosed() throws Exception {
        PkixTestCertificates.Authority other = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        Path otherTrust = directory.resolve("other-ca.pem");
        Files.writeString(otherTrust, other.pem());
        InterServiceHttpClient untrusted = client(trustFile(otherTrust), true, Optional::empty);
        Result<Probe, InterServiceHttpFailure> failed = untrusted.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        InterServiceHttpClient client = client(true, Optional::empty);
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
            () -> client.execute(new DestinationId("finance"), InterServiceCall.get("/v1/verify"), Probe.class));
        assertTrue(unknown.getMessage().contains("Unknown HTTP destination"));
    }

    @Test
    void duplicateDestinationIsRejectedWithoutLeakingTheSecondRuntime() {
        HttpDestination first = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience());
        HttpDestination duplicate = new HttpDestination(GROUPS, URI.create("https://127.0.0.1:" + port()),
            "urn:sharewise:api:groups", false, testResilience());
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClients.create(List.of(first, duplicate), FINANCE,
                serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
                trustFile, provider(() -> Optional::empty), CLOCK));
        assertTrue(failure.getMessage().contains("Duplicate HTTP destination"));
    }

    private static ResponseContract<Probe> groupNotFoundContract() {
        return new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("unused");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                    return Optional.of(InterServiceHttpFailure.denied(destination, status, "group_not_found"));
                }
                return Optional.empty();
            }
        };
    }

    private InterServiceHttpFailure.Unavailable problem(int status, byte[] body) {
        problemStatus.set(status);
        problemBody.set(body);
        InterServiceHttpClient client = client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            Probe.class);
        InterServiceHttpFailure failure = result.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        return assertInstanceOf(InterServiceHttpFailure.Unavailable.class, failure);
    }

    private static byte[] utf8(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] paddedProblem(String code, int size) {
        String prefix = "{\"code\":\"" + code + "\",\"pad\":\"";
        String suffix = "\"}";
        int pad = size - prefix.length() - suffix.length();
        if (pad < 0) {
            throw new IllegalArgumentException("problem JSON exceeds requested size");
        }
        return utf8(prefix + "x".repeat(pad) + suffix);
    }

    private static byte[] paddedOk(int size) {
        String prefix = "{\"ok\":\"";
        String suffix = "\"}";
        int pad = size - prefix.length() - suffix.length();
        if (pad < 0) {
            throw new IllegalArgumentException("success JSON exceeds requested size");
        }
        return utf8(prefix + "x".repeat(pad) + suffix);
    }

    private static byte[] oversizeInvalidCredential() {
        byte[] json = utf8("{\"code\":\"invalid_credential\"}");
        byte[] oversize = new byte[8_193];
        System.arraycopy(json, 0, oversize, 0, json.length);
        Arrays.fill(oversize, json.length, oversize.length, (byte) 'x');
        return oversize;
    }

    private static String serviceJwtId(String authorization) {
        try {
            return SignedJWT.parse(authorization.substring("Bearer ".length())).getJWTClaimsSet().getJWTID();
        } catch (Exception invalid) {
            throw new AssertionError("retry Service JWT must be parseable");
        }
    }

    static DestinationResiliencePolicy testResilience() {
        return DestinationResiliencePolicy.defaults()
            .withConnectTimeout(Duration.ofSeconds(2))
            .withRequestTimeout(Duration.ofSeconds(2))
            .withRetryBackoff(Duration.ZERO)
            .withBreakerWait(Duration.ofMillis(50));
    }

    private InterServiceHttpClient client(boolean delegate, Supplier<Optional<OpaqueCredential>> user) {
        return client(trustFile, FINANCE, serviceLeaf, delegate, user);
    }

    private InterServiceHttpClient client(ServiceIdentity identity, PkixTestCertificates.Issued leaf, boolean delegate,
            Supplier<Optional<OpaqueCredential>> user) {
        return client(trustFile, identity, leaf, delegate, user);
    }

    private InterServiceHttpClient client(Path trust, boolean delegate,
            Supplier<Optional<OpaqueCredential>> user) {
        return client(trust, FINANCE, serviceLeaf, delegate, user);
    }

    private InterServiceHttpClient client(boolean delegate, Supplier<Optional<OpaqueCredential>> user,
            List<PreExecutionGuard> guards) {
        return client(trustFile, FINANCE, serviceLeaf, delegate, user, guards);
    }

    private InterServiceHttpClient client(Path trust, ServiceIdentity identity, PkixTestCertificates.Issued leaf,
            boolean delegate, Supplier<Optional<OpaqueCredential>> user) {
        return client(trust, identity, leaf, delegate, user, List.of());
    }

    private InterServiceHttpClient client(Path trust, ServiceIdentity identity, PkixTestCertificates.Issued leaf,
            boolean delegate, Supplier<Optional<OpaqueCredential>> user, List<PreExecutionGuard> guards) {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", delegate, testResilience());
        return register(InterServiceHttpClients.create(List.of(endpoint), identity,
            leaf.signing(credentialCa.trust(JwtSignerPolicy.service(identity.principal())), CLOCK),
            trust, provider(() -> user::get), CLOCK, guards));
    }

    private InterServiceHttpClient register(InterServiceHttpClient client) {
        clients.add(client);
        return client;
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

    private static <T> ObjectProvider<T> provider(Supplier<T> supplier) {
        return new ObjectProvider<>() {
            @Override public T getObject() { return supplier.get(); }
            @Override public T getObject(Object... args) throws BeansException { return supplier.get(); }
            @Override public T getIfAvailable() { return supplier.get(); }
            @Override public T getIfUnique() { return supplier.get(); }
        };
    }

    private <T> void assertMalformedSuccess(String json, Class<T> type) {
        successBody.set(utf8(json));
        Result<T, InterServiceHttpFailure> result = client(false, Optional::empty)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), type);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(Optional.of(200), failure.status());
    }

    public record Probe(String ok) { }

    public record AuthorityResponse(boolean permitted, String user, int revision) { }

    public enum Role { ADMIN, MEMBER }

    public record RoleResponse(Role role) { }
}
