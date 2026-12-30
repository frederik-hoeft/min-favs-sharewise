package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.shared.infra.web.AttestationTransport;
import de.hsh.favs.sharewise.testsupport.execution.AdjustableClock;
import de.hsh.favs.sharewise.testsupport.groups.GroupAttestationTestKeys;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementLog;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * A ShareWise web server over a disposable PostgreSQL database for the Finance route E2E tests:
 * primary bearers, attestations acquired from the production Group issuer, Group and Finance state
 * committed directly so that no asynchronous projection runs, and the assertions the routes share.
 * Every scenario owns its server and database.
 */
final class FinanceHttpFixture {

    static void assertStatements(Server server, int count) {
        List<String> sql = server.statements().statementsOn("finance");
        assertEquals(count, sql.size(), sql::toString);
        assertTrue(sql.getFirst().contains("for update"), sql::toString);
    }

    static final UUID ALICE = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    static final UUID BOB = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be402");
    static final UUID CAROL = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be403");
    /** Attestation lifetime plus the default verification skew. */
    static final Duration ATTESTATION_VALIDITY = Duration.ofSeconds(120 + 15);

    private static final String ATTESTATIONS = "/api/groups/v1/domain-principal/attestations";
    private static final String JSON = "application/json";

    private FinanceHttpFixture() {
    }

    static String expenses(UUID group) {
        return "/api/finance/v1/groups/" + group + "/expenses";
    }

    static void withServer(ServerTest test) throws Exception {
        withServer(database -> { }, test);
    }

    static void withServer(IntegrationTestContext.DatabasePreparation preparation, ServerTest test)
            throws Exception {
        withServer(preparation, List.of(), test);
    }

    static void withServer(IntegrationTestContext.DatabasePreparation preparation, List<Class<?>> configurations,
            ServerTest test) throws Exception {
        List<Class<?>> sources = new ArrayList<>(List.of(ShareWiseApplication.class,
            ProductionEntityScanConfiguration.class, TestAccessTokenConfiguration.class,
            TestServiceTokenConfiguration.class, AttestationClock.class, JooqStatementLog.LogConfiguration.class));
        sources.addAll(configurations);
        try (IntegrationTestContext fixture = IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), preparation,
                GroupAttestationTestKeys.settings(), sources.toArray(Class<?>[]::new));
             HttpClient client = HttpClient.newHttpClient()) {
            int port = ((ServletWebServerApplicationContext) fixture.context()).getWebServer().getPort();
            GroupTestFixture.provision(fixture, ALICE, BOB, CAROL);
            test.run(new Server(fixture, client, URI.create("http://127.0.0.1:" + port)));
        }
    }

    /** Status, the headers a client may observe, and the body with the path's group ID neutralized. */
    static String answer(HttpResponse<String> response, UUID group) {
        return response.statusCode() + "|" + response.headers().firstValue("Content-Type").orElse("")
            + "|" + response.headers().firstValue("Cache-Control").orElse("")
            + "|" + response.headers().allValues("WWW-Authenticate")
            + "|" + response.body().replace(group.toString(), "{groupId}");
    }

    static HttpResponse<String> assertProblem(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(""));
        assertEquals(code, JsonPath.read(response.body(), "$.code"));
        assertNonCacheable(response);
        return response;
    }

    static List<String> fieldNames(HttpResponse<String> response) {
        return JsonPath.read(response.body(), "$.fieldErrors[*].field");
    }

    static void assertNonCacheable(HttpResponse<String> response) {
        String cacheControl = response.headers().firstValue("Cache-Control").orElse("");
        assertTrue(cacheControl.contains("no-store"), cacheControl);
    }

    @FunctionalInterface
    interface ServerTest {
        void run(Server server) throws Exception;
    }

    @FunctionalInterface
    interface Request<T> {
        T send() throws Exception;
    }

    record Server(IntegrationTestContext fixture, HttpClient client, URI base) {

        /** A Group with these members, the first as administrator, and an open Finance root with active actors. */
        UUID openGroup(UUID administrator, UUID... members) throws Exception {
            UUID group = GroupTestFixture.seedGroup(fixture, "Trip", administrator);
            FinanceTestFixture.seedRoot(fixture, group, FinancialGroupState.OPEN, 0);
            FinanceTestFixture.seedActor(fixture, new FinancialActor(group, administrator, MembershipState.ACTIVE, 1));
            for (UUID member : members) {
                GroupTestFixture.addMember(fixture, group, member, GroupRole.MEMBER);
                FinanceTestFixture.seedActor(fixture, new FinancialActor(group, member, MembershipState.ACTIVE, 1));
            }
            return group;
        }

        /** Acquires membership evidence from the production issuer, as the frontend does after a challenge. */
        String acquire(UUID caller, UUID group) throws Exception {
            HttpResponse<String> issued = send("POST", ATTESTATIONS, caller,
                "{\"kind\":\"membership\",\"scope\":\"" + group + "\"}", null);
            assertEquals(200, issued.statusCode(), issued.body());
            return JsonPath.read(issued.body(), "$.attestation");
        }

        AdjustableClock clock() {
            return fixture.context().getBean(AdjustableClock.class);
        }

        /** Every jOOQ statement the server executes, on its request threads included. */
        JooqStatementLog statements() {
            return fixture.context().getBean(JooqStatementLog.class);
        }

        FinanceTestFixture.CommittedState committed() throws Exception {
            return FinanceTestFixture.committedState(fixture);
        }

        <T> T unchecked(Request<T> request) {
            try {
                return request.send();
            } catch (Exception failure) {
                throw new IllegalStateException("Request failed", failure);
            }
        }

        /** A request without a body, such as a read. */
        HttpResponse<String> get(String path, UUID caller, String attestation) throws Exception {
            return send("GET", path, caller, null, attestation);
        }

        HttpResponse<String> send(String method, String path, UUID caller, String json, String attestation)
                throws Exception {
            return send(method, path, caller, JSON, json, attestation);
        }

        HttpResponse<String> send(String method, String path, UUID caller, String contentType, String body,
                String attestation) throws Exception {
            return send(method, path, Optional.of(TestAccessTokens.bearer(caller)), contentType, body, attestation);
        }

        HttpResponse<String> send(String method, String path, Optional<String> authorization, String json,
                String attestation) throws Exception {
            return send(method, path, authorization, JSON, json, attestation);
        }

        /** Sends exactly these headers, so a test chooses every credential itself. */
        HttpResponse<String> send(String method, String path, Map<String, String> headers, String json)
                throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(20))
                .method(method, json == null
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
            if (json != null) {
                request.header("Content-Type", JSON);
            }
            headers.forEach(request::header);
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        /** Sends the body, if any, with the content type; without a body, no content type is sent. */
        private HttpResponse<String> send(String method, String path, Optional<String> authorization,
                String contentType, String body, String attestation) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(20))
                .method(method, body == null
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            if (body != null) {
                request.header("Content-Type", contentType);
            }
            authorization.ifPresent(value -> request.header("Authorization", value));
            if (attestation != null) {
                request.header(AttestationTransport.HEADER, attestation);
            }
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    /**
     * Replaces the clock of Group attestation issuance and verification, so a test can let evidence
     * expire. It is not a default candidate: unqualified clocks of the application stay unchanged.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class AttestationClock {

        @Bean(defaultCandidate = false)
        @Primary
        @Qualifier("groupAuthorizationClock")
        AdjustableClock testGroupAuthorizationClock() {
            return new AdjustableClock(Instant.now().truncatedTo(ChronoUnit.MICROS));
        }
    }
}
