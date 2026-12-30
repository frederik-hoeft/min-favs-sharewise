package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import de.hsh.favs.sharewise.shared.infra.http.internal.DefaultInterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.internal.ServiceAudienceSigner;
import de.hsh.favs.sharewise.shared.infra.http.internal.TlsContexts;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Localhost HTTPS stub, transport PKI and {@link InterServiceHttpClient} factory
 * for unit tests of the outbound client.
 *
 * <p>Each test owns one instance. {@link #start(Path)} binds an ephemeral port,
 * and {@link #close()} closes every registered client, then the server and its
 * worker pool.
 */
final class InterServiceHttpsFixture implements AutoCloseable {
    static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");
    static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");
    static final ServiceIdentity GROUPS_SERVICE = new ServiceIdentity("groups", "groups-main");
    static final ServiceIdentity MESSAGING_GATEWAY =
        new ServiceIdentity("finance-messaging-gateway", "finance-messaging-gateway-main");
    static final DestinationId GROUPS = new DestinationId("groups");
    static final DestinationId FINANCE_DESTINATION = new DestinationId("finance");
    static final String FINANCE_AUDIENCE = "urn:sharewise:api:finance";
    static final UUID USER = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    static final String SESSION = "12345678-1234-4123-8123-1234567890ac";
    private static final JwtCredentialProfile IAM_PROFILE = new JwtCredentialProfile(
        "iam-access", "https://iam.sharewise.test", "sw-iam-access+jwt", Set.of("sw-api-v1"),
        JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);

    final AtomicReference<String> authorization = new AtomicReference<>();
    final AtomicReference<String> delegated = new AtomicReference<>();
    final AtomicInteger hits = new AtomicInteger();
    final CopyOnWriteArrayList<String> serviceTokens = new CopyOnWriteArrayList<>();
    final AtomicInteger verifyHits = new AtomicInteger();
    final AtomicInteger status = new AtomicInteger(200);
    final AtomicInteger flakyRemaining = new AtomicInteger(0);
    final AtomicInteger problemStatus = new AtomicInteger(403);
    final AtomicReference<byte[]> problemBody = new AtomicReference<>(
        "{\"code\":\"access_denied\"}".getBytes(StandardCharsets.UTF_8));
    final AtomicReference<String> problemContentType = new AtomicReference<>("application/problem+json");
    final AtomicReference<String> extraContentType = new AtomicReference<>();
    final AtomicReference<String> posted = new AtomicReference<>();
    final StallGate bodyStall = new StallGate();
    final StallGate chunkStall = new StallGate();
    final StallGate slowStall = new StallGate();
    final AtomicReference<byte[]> successBody = new AtomicReference<>(
        "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8));
    final AtomicReference<String> successContentType = new AtomicReference<>("application/json");
    final AtomicReference<String> admittedPrincipal = new AtomicReference<>();
    final AtomicReference<String> admittedUser = new AtomicReference<>();

    Path trustFile;
    PkixTestCertificates.Issued serviceLeaf;
    PkixTestCertificates.Issued gatewayLeaf;
    PkixTestCertificates.Authority credentialCa;
    JwtCredentialCodec iamCodec;

    private final List<InterServiceHttpClient> clients = new CopyOnWriteArrayList<>();
    private final AtomicBoolean slowWriteAborted = new AtomicBoolean();
    private final CountDownLatch slowFinished = new CountDownLatch(1);
    private HttpsServer server;
    private ExecutorService serverWorkers;
    private JwtCredentialCodec iamVerifier;
    private ServiceCredentialVerifier inboundServices;

    private InterServiceHttpsFixture() {
    }

    static InterServiceHttpsFixture start(Path directory) throws Exception {
        Objects.requireNonNull(directory, "directory");
        InterServiceHttpsFixture https = new InterServiceHttpsFixture();
        try {
            https.bind(directory);
            return https;
        } catch (Exception failed) {
            closeQuietly(https, failed);
            throw failed;
        } catch (Error failed) {
            closeQuietly(https, failed);
            throw failed;
        }
    }

    private static void closeQuietly(InterServiceHttpsFixture https, Throwable failed) {
        try {
            https.close();
        } catch (RuntimeException suppressed) {
            failed.addSuppressed(suppressed);
        }
    }

    static DestinationResiliencePolicy testResilience() {
        return DestinationResiliencePolicy.defaults()
            .withConnectTimeout(Duration.ofSeconds(2))
            .withRequestTimeout(Duration.ofSeconds(2))
            .withRetryBackoff(Duration.ZERO)
            .withBreakerWait(Duration.ofMillis(50));
    }

    static DestinationResiliencePolicy transportTimeoutPolicy() {
        return DestinationResiliencePolicy.defaults()
            .withConnectTimeout(Duration.ofSeconds(2))
            .withRequestTimeout(Duration.ofSeconds(2))
            .withMaxRetries(0)
            .withRetryBackoff(Duration.ZERO);
    }

    static DestinationResiliencePolicy transportRetryPolicy() {
        return transportTimeoutPolicy().withMaxRetries(1);
    }

    static ResponseContract<Probe> groupNotFoundContract() {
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

    static byte[] utf8(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] paddedProblem(String code, int size) {
        String prefix = "{\"code\":\"" + code + "\",\"pad\":\"";
        String suffix = "\"}";
        int pad = size - prefix.length() - suffix.length();
        if (pad < 0) {
            throw new IllegalArgumentException("problem JSON exceeds requested size");
        }
        return utf8(prefix + "x".repeat(pad) + suffix);
    }

    static byte[] paddedOk(int size) {
        String prefix = "{\"ok\":\"";
        String suffix = "\"}";
        int pad = size - prefix.length() - suffix.length();
        if (pad < 0) {
            throw new IllegalArgumentException("success JSON exceeds requested size");
        }
        return utf8(prefix + "x".repeat(pad) + suffix);
    }

    static byte[] oversizeInvalidCredential() {
        byte[] json = utf8("{\"code\":\"invalid_credential\"}");
        byte[] oversize = new byte[8_193];
        System.arraycopy(json, 0, oversize, 0, json.length);
        Arrays.fill(oversize, json.length, oversize.length, (byte) 'x');
        return oversize;
    }

    String verifiedServiceJwtId(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new AssertionError("retry Service JWT must be a Bearer credential");
        }
        try {
            return inboundServices.verify(authorization.substring("Bearer ".length()))
                .evidence().origin().credentialId()
                .filter(id -> !id.isBlank())
                .orElseThrow(() -> new AssertionError("verified Service JWT must have a JTI"));
        } catch (JwtCredentialException invalid) {
            throw new AssertionError("retry Service JWT must verify", invalid);
        }
    }

    InterServiceHttpClient client(boolean delegate, Supplier<Optional<OpaqueCredential>> user) {
        return client(trustFile, FINANCE, serviceLeaf, delegate, user);
    }

    InterServiceHttpClient client(ServiceIdentity identity, PkixTestCertificates.Issued leaf, boolean delegate,
            Supplier<Optional<OpaqueCredential>> user) {
        return client(trustFile, identity, leaf, delegate, user);
    }

    InterServiceHttpClient client(Path trust, boolean delegate, Supplier<Optional<OpaqueCredential>> user) {
        return client(trust, FINANCE, serviceLeaf, delegate, user);
    }

    InterServiceHttpClient client(boolean delegate, Supplier<Optional<OpaqueCredential>> user,
            List<PreExecutionGuard> guards) {
        return client(trustFile, FINANCE, serviceLeaf, delegate, user, guards);
    }

    InterServiceHttpClient client(Path trust, ServiceIdentity identity, PkixTestCertificates.Issued leaf,
            boolean delegate, Supplier<Optional<OpaqueCredential>> user) {
        return client(trust, identity, leaf, delegate, user, List.of());
    }

    InterServiceHttpClient client(Path trust, ServiceIdentity identity, PkixTestCertificates.Issued leaf,
            boolean delegate, Supplier<Optional<OpaqueCredential>> user, List<PreExecutionGuard> guards) {
        return client(trust, identity, leaf, delegate, user, guards, InterServicePipeline.AUTHORITY);
    }

    InterServiceHttpClient client(Path trust, ServiceIdentity identity, PkixTestCertificates.Issued leaf,
            boolean delegate, Supplier<Optional<OpaqueCredential>> user, List<PreExecutionGuard> guards,
            InterServicePipeline pipeline) {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", delegate, testResilience());
        return register(InterServiceHttpClients.create(List.of(endpoint), identity,
            leaf.signing(credentialCa.trust(JwtSignerPolicy.service(identity.principal())), CLOCK),
            trust, provider(() -> user::get), CLOCK, guards, pipeline));
    }

    InterServiceHttpClient deliveryClient(List<PreExecutionGuard> guards) {
        return deliveryClient(testResilience(), guards);
    }

    InterServiceHttpClient deliveryClient(DestinationResiliencePolicy policy, List<PreExecutionGuard> guards) {
        return deliveryClient(URI.create("https://localhost:" + port()), policy, guards);
    }

    InterServiceHttpClient deliveryClient(URI baseUri, DestinationResiliencePolicy policy,
            List<PreExecutionGuard> guards) {
        HttpDestination endpoint = new HttpDestination(FINANCE_DESTINATION, baseUri, FINANCE_AUDIENCE, false, policy);
        return register(InterServiceHttpClients.create(List.of(endpoint), MESSAGING_GATEWAY,
            gatewayLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(MESSAGING_GATEWAY.principal())), CLOCK),
            trustFile, CLOCK, guards, InterServicePipeline.SERVICE_DELIVERY));
    }

    InterServiceHttpClient retryWithoutBreakerClient() {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + port()),
            "urn:sharewise:api:groups", false, testResilience());
        return register(DefaultInterServiceHttpClient.retryWithoutBreaker(List.of(endpoint),
            new ServiceAudienceSigner(FINANCE,
                serviceLeaf.signing(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK), CLOCK),
            TlsContexts.fromTrustAnchorPem(trustFile), provider(() -> Optional::empty), List.of()));
    }

    InterServiceHttpClient register(InterServiceHttpClient client) {
        clients.add(client);
        return client;
    }

    int port() {
        return server.getAddress().getPort();
    }

    InterServiceHttpFailure.Unavailable problem(int status, byte[] body) {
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

    <T> void assertMalformedSuccess(String json, Class<T> type) {
        successBody.set(utf8(json));
        Result<T, InterServiceHttpFailure> result = client(false, Optional::empty)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), type);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(Optional.of(200), failure.status());
    }

    @Override
    public void close() {
        bodyStall.release();
        chunkStall.release();
        slowStall.release();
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

    private void bind(Path directory) throws Exception {
        PkixTestCertificates.Authority transportCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued tls = PkixTestCertificates.dnsServer(transportCa, "localhost", CERT_NBF, CERT_EXP);
        trustFile = directory.resolve("transport-ca.pem");
        Files.writeString(trustFile, transportCa.pem());
        credentialCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        serviceLeaf = PkixTestCertificates.issue(credentialCa,
            JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), CERT_NBF, CERT_EXP);
        gatewayLeaf = PkixTestCertificates.issue(credentialCa,
            JwtSignerName.service(MESSAGING_GATEWAY.principal(), MESSAGING_GATEWAY.deployment()), CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued iamLeaf = PkixTestCertificates.issue(credentialCa,
            PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        iamCodec = new JwtCredentialCodec(IAM_PROFILE,
            iamLeaf.signing(credentialCa.trust(PkixTestCertificates.iamPolicy()), CLOCK), CLOCK);
        iamVerifier = new JwtCredentialCodec(IAM_PROFILE,
            iamLeaf.verifying(credentialCa.trust(PkixTestCertificates.iamPolicy()), CLOCK), CLOCK);
        JwtCredentialProfile inboundFinanceGroups = new JwtCredentialProfile(
            "service", FINANCE.issuer(), ServiceCredentialVerifier.TOKEN_TYPE, Set.of("urn:sharewise:api:groups"),
            JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
            ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        JwtCredentialProfile inboundGatewayFinance = new JwtCredentialProfile(
            "service", MESSAGING_GATEWAY.issuer(), ServiceCredentialVerifier.TOKEN_TYPE, Set.of(FINANCE_AUDIENCE),
            JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
            ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        inboundServices = new ServiceCredentialVerifier(List.of(
            new JwtCredentialCodec(inboundFinanceGroups,
                new PkixJwtSignatureService(credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
                CLOCK),
            new JwtCredentialCodec(inboundGatewayFinance,
                new PkixJwtSignatureService(
                    credentialCa.trust(JwtSignerPolicy.service(MESSAGING_GATEWAY.principal())), CLOCK),
                CLOCK)));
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
            exchange.getResponseHeaders().set("Content-Type", "application/problem+json");
            exchange.sendResponseHeaders(403, 0);
            byte[] chunk = "x".repeat(1024).getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = exchange.getResponseBody()) {
                for (int i = 0; i < 16; i++) {
                    output.write(chunk);
                    output.flush();
                }
            } catch (IOException ignored) {
                // Client may cancel after the 8 KiB bound.
            }
        });
        server.createContext("/v1/stalled-chunk", exchange -> {
            hits.incrementAndGet();
            byte[] chunk = "x".repeat(32).getBytes(StandardCharsets.UTF_8);
            int written = 0;
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(chunk);
                    output.flush();
                    written += chunk.length;
                    chunkStall.markBodyStarted();
                    while (!chunkStall.awaitReleased(Duration.ofMillis(50))) {
                        if (written >= StallGate.WRITE_CAP) {
                            chunkStall.awaitRelease();
                            break;
                        }
                        output.write(0);
                        written++;
                        output.flush();
                    }
                }
            } catch (IOException aborted) {
                chunkStall.markAborted();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                chunkStall.markFinished();
            }
        });
        server.createContext("/v1/stalled-body", exchange -> {
            hits.incrementAndGet();
            int remaining = flakyRemaining.getAndUpdate(value -> value > 0 ? value - 1 : 0);
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                bodyStall.markHeadersSent();
                if (remaining > 0) {
                    bodyStall.awaitRelease();
                }
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            } catch (IOException aborted) {
                bodyStall.markAborted();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                bodyStall.markFinished();
            }
        });
        server.createContext("/v1/slow", exchange -> {
            hits.incrementAndGet();
            byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                slowStall.markHeadersSent();
                slowStall.awaitRelease();
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            } catch (IOException aborted) {
                slowWriteAborted.set(true);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                slowWriteAborted.set(true);
            } finally {
                slowStall.markFinished();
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

    static <T> ObjectProvider<T> provider(Supplier<T> supplier) {
        return new ObjectProvider<>() {
            @Override public T getObject() { return supplier.get(); }
            @Override public T getObject(Object... args) throws BeansException { return supplier.get(); }
            @Override public T getIfAvailable() { return supplier.get(); }
            @Override public T getIfUnique() { return supplier.get(); }
        };
    }

    static final class StallGate {
        static final int WRITE_CAP = 512;

        private final CountDownLatch headersSent = new CountDownLatch(1);
        private final CountDownLatch bodyStarted = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch finished = new CountDownLatch(1);
        private final CountDownLatch aborted = new CountDownLatch(1);

        void markHeadersSent() {
            headersSent.countDown();
        }

        void markBodyStarted() {
            bodyStarted.countDown();
        }

        void release() {
            release.countDown();
        }

        void awaitRelease() throws InterruptedException {
            if (!awaitReleased(Duration.ofSeconds(30))) {
                throw new IllegalStateException("stall was not released");
            }
        }

        boolean awaitReleased(Duration timeout) throws InterruptedException {
            return release.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        void markAborted() {
            aborted.countDown();
        }

        void markFinished() {
            finished.countDown();
        }

        boolean awaitHeaders(Duration timeout) throws InterruptedException {
            return headersSent.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        boolean awaitBodyStarted(Duration timeout) throws InterruptedException {
            return bodyStarted.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        boolean awaitFinished(Duration timeout) throws InterruptedException {
            return finished.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        boolean awaitAborted(Duration timeout) throws InterruptedException {
            return aborted.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        boolean aborted() {
            return aborted.getCount() == 0;
        }
    }

    public record Probe(String ok) { }

    public record AuthorityResponse(boolean permitted, String user, int revision) { }

    public enum Role { ADMIN, MEMBER }

    public record RoleResponse(Role role) { }
}
