package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

/** Runtime worker-pool vs bulkhead independence and construction/shutdown cleanup. */
class DestinationRuntimeLifecycleTests {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");

    @TempDir Path directory;

    @Test
    void workerPoolSizeIsIndependentOfBulkheadPermitsAndReleasedOnClose() throws Exception {
        DestinationId groups = new DestinationId("groups");
        DestinationId iam = new DestinationId("iam");
        HttpDestination tight = destination(groups, DestinationResiliencePolicy.defaults()
            .withWorkers(3)
            .withBulkheadPermits(1));
        HttpDestination wide = destination(iam, DestinationResiliencePolicy.defaults()
            .withWorkers(2)
            .withBulkheadPermits(8));
        SSLContext trust = trust();
        ServiceAudienceSigner signer = unusedSigner();
        DefaultInterServiceHttpClient client = new DefaultInterServiceHttpClient(
            List.of(tight, wide), signer, trust, absentCredentials(), List.of());
        try {
            DestinationRuntime groupsRuntime = client.runtime(groups);
            DestinationRuntime iamRuntime = client.runtime(iam);
            assertEquals(3, groupsRuntime.workerPoolSize());
            assertEquals(3, groupsRuntime.workerQueueRemainingCapacity());
            assertEquals(2, iamRuntime.workerPoolSize());
            assertEquals(2, iamRuntime.workerQueueRemainingCapacity());
            assertEquals(1, tight.resilience().bulkhead().permits());
            assertEquals(8, wide.resilience().bulkhead().permits());
            assertFalse(groupsRuntime.closed());
            assertFalse(iamRuntime.closed());
            client.close();
            assertTrue(groupsRuntime.closed());
            assertTrue(iamRuntime.closed());
            assertTrue(groupsRuntime.workerPoolShutdown());
            assertTrue(iamRuntime.workerPoolShutdown());
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                groupsRuntime.dispatch(prepared(tight)).fold(value -> {
                    throw new AssertionError(value);
                }, error -> error));
            assertEquals("local", unavailable.reason());
            assertEquals("CLOSED", groupsRuntime.breakerDiagnosticsLabel());
        } finally {
            client.close();
        }
    }

    @Test
    void deliveryTemplateReportsNoBreakerDiagnostics() throws Exception {
        DestinationRuntime runtime = new DestinationRuntime(
            destination(new DestinationId("finance"), DestinationResiliencePolicy.defaults().withWorkers(2)),
            trust(), unusedSigner(), List.of(), HttpMiddlewareTemplates.delivery());
        try {
            assertEquals("none", runtime.breakerDiagnosticsLabel());
        } finally {
            runtime.close();
        }
    }

    @Test
    void closeAllReleasesPreviouslyAcquiredRuntimes() throws Exception {
        SSLContext trust = trust();
        ServiceAudienceSigner signer = unusedSigner();
        DestinationRuntime first = new DestinationRuntime(
            destination(new DestinationId("groups"), DestinationResiliencePolicy.defaults().withWorkers(2)),
            trust, signer, List.of(), HttpMiddlewareTemplates.authority());
        DestinationRuntime second = new DestinationRuntime(
            destination(new DestinationId("iam"), DestinationResiliencePolicy.defaults().withWorkers(4)),
            trust, signer, List.of(), HttpMiddlewareTemplates.authority());
        try {
            DefaultInterServiceHttpClient.closeAll(List.of(first, second));
            assertTrue(first.closed());
            assertTrue(second.closed());
            assertTrue(first.workerPoolShutdown());
            assertTrue(second.workerPoolShutdown());
        } finally {
            first.close();
            second.close();
        }
    }

    @Test
    void laterDestinationConstructionFailureClosesEarlierRuntimes() throws Exception {
        DestinationId groups = new DestinationId("groups");
        DestinationId iam = new DestinationId("iam");
        HttpDestination first = destination(groups, DestinationResiliencePolicy.defaults().withWorkers(2));
        HttpDestination second = destination(iam, DestinationResiliencePolicy.defaults().withWorkers(4));
        SSLContext trust = trust();
        ServiceAudienceSigner signer = unusedSigner();
        AtomicReference<DestinationRuntime> acquired = new AtomicReference<>();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> new DefaultInterServiceHttpClient(List.of(first, second), signer, trust, absentCredentials(),
                List.of(), destination -> {
                    if (destination.id().equals(iam)) {
                        throw new IllegalStateException("bind failed");
                    }
                    DestinationRuntime runtime = new DestinationRuntime(destination, trust, signer, List.of(),
                        HttpMiddlewareTemplates.authority());
                    acquired.set(runtime);
                    return runtime;
                }));
        assertTrue(failure.getMessage().contains("bind failed"));
        DestinationRuntime firstRuntime = acquired.get();
        assertTrue(firstRuntime.closed());
        assertTrue(firstRuntime.workerPoolShutdown());
    }

    @Test
    void emptyAttemptRegistrationsFailAtConstruction() throws Exception {
        MiddlewareRegistrations emptyAttempts = new MiddlewareRegistrations(
            List.of(),
            new LogicalAttemptAdapterRegistration(
                HttpMiddlewareTemplates.STANDALONE, HttpMiddlewareTemplates.ADAPTER_ID, new OnceAdapterFactory()),
            List.of());
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> new DestinationRuntime(
                destination(new DestinationId("groups"), DestinationResiliencePolicy.defaults().withWorkers(2)),
                trust(), unusedSigner(), List.of(), emptyAttempts));
        assertTrue(missing.getMessage().contains("attempt"));
    }

    @Test
    void duplicateDestinationIsRejected() throws Exception {
        DestinationId groups = new DestinationId("groups");
        HttpDestination first = destination(groups, DestinationResiliencePolicy.defaults().withWorkers(2));
        HttpDestination duplicate = destination(groups, DestinationResiliencePolicy.defaults().withWorkers(4));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> new DefaultInterServiceHttpClient(List.of(first, duplicate), unusedSigner(), trust(),
                absentCredentials(), List.of()));
        assertTrue(failure.getMessage().contains("Duplicate HTTP destination"));
    }

    private HttpDestination destination(DestinationId id, DestinationResiliencePolicy policy) {
        return new HttpDestination(id, URI.create("https://localhost:1"), "urn:sharewise:api:groups", false, policy);
    }

    private PreparedCall<String> prepared(HttpDestination endpoint) {
        return new PreparedCall<>(endpoint, InterServiceCall.get("/v1/echo"),
            URI.create("https://localhost:1/v1/echo"), Optional.empty(), Optional.empty(),
            JsonResponseContract.of(String.class));
    }

    private SSLContext trust() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        Path trustFile = directory.resolve("transport-ca.pem");
        Files.writeString(trustFile, ca.pem());
        return TlsContexts.fromTrustAnchorPem(trustFile);
    }

    private static ServiceAudienceSigner unusedSigner() {
        JwtSignatureService signatures = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                throw new IllegalStateException("unused");
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                throw new IllegalStateException("unused");
            }
        };
        return new ServiceAudienceSigner(new ServiceIdentity("groups", "groups-main"), signatures, CLOCK);
    }

    private static ObjectProvider<DirectUserCredentialSource> absentCredentials() {
        return new ObjectProvider<>() {
            @Override
            public DirectUserCredentialSource getObject() {
                return null;
            }

            @Override
            public DirectUserCredentialSource getObject(Object... args) {
                return null;
            }

            @Override
            public DirectUserCredentialSource getIfAvailable() {
                return null;
            }

            @Override
            public DirectUserCredentialSource getIfUnique() {
                return null;
            }
        };
    }
}
