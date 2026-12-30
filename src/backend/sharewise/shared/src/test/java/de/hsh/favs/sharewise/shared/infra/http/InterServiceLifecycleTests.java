package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CERT_EXP;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CERT_NBF;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.provider;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.GuardRejection;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.infra.transactions.ActiveTransactionPreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Client close, transaction guards, trust and destination composition. */
class InterServiceLifecycleTests {
    @TempDir Path directory;
    private InterServiceHttpsFixture https;

    @BeforeEach
    void start() throws Exception {
        https = InterServiceHttpsFixture.start(directory);
    }

    @AfterEach
    void stop() {
        if (https != null) {
            https.close();
        }
    }

    @Test
    void closeStopsFurtherDispatch() {
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        client.close();
        client.close();
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> closed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                closed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("local", unavailable.reason());
        }
        assertEquals(0, https.hits.get());
        try (InterServiceHttpClient recoveredClient = https.client(false, Optional::empty)) {
            Result<Probe, InterServiceHttpFailure> recovered = recoveredClient.execute(GROUPS,
                InterServiceCall.get("/v1/verify"), Probe.class);
            assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        }
    }

    @Test
    void activeTransactionIsRejectedBeforeTheWire() {
        InterServiceHttpClient client = https.client(false, Optional::empty, List.of(new ActiveTransactionPreExecutionGuard()));
        https.hits.set(0);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            Optional<GuardRejection> rejected = new ActiveTransactionPreExecutionGuard()
                .reject(GROUPS, InterServiceCall.get("/v1/verify"));
            assertEquals("transaction_active", rejected.orElseThrow().code());
            IllegalStateException blocked = assertThrows(IllegalStateException.class,
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class));
            assertTrue(blocked.getMessage().contains("active transaction"));
            assertEquals(0, https.hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void compositionWithoutATransactionGuardDoesNotInspectDatabaseTransactions() {
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            Result<Probe, InterServiceHttpFailure> allowed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("true", allowed.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(1, https.hits.get());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void wrongTrustAndUnknownDestinationFailClosed() throws Exception {
        PkixTestCertificates.Authority other = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        Path otherTrust = directory.resolve("other-ca.pem");
        Files.writeString(otherTrust, other.pem());
        InterServiceHttpClient untrusted = https.client(otherTrust, true, Optional::empty);
        Result<Probe, InterServiceHttpFailure> failed = untrusted.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        InterServiceHttpClient client = https.client(true, Optional::empty);
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
            () -> client.execute(new DestinationId("finance"), InterServiceCall.get("/v1/verify"), Probe.class));
        assertTrue(unknown.getMessage().contains("Unknown HTTP destination"));
    }

    @Test
    void duplicateDestinationIsRejectedWithoutLeakingTheSecondRuntime() {
        HttpDestination first = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience());
        HttpDestination duplicate = new HttpDestination(GROUPS, URI.create("https://127.0.0.1:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience());
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClients.create(List.of(first, duplicate), FINANCE,
                https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
                https.trustFile, provider(() -> Optional::empty), CLOCK));
        assertTrue(failure.getMessage().contains("Duplicate HTTP destination"));
        try (InterServiceHttpClient recovered = https.client(false, Optional::empty)) {
            Result<Probe, InterServiceHttpFailure> ok = recovered.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("true", ok.fold(Probe::ok, error -> { throw new AssertionError(error); }));
        }
    }
}
