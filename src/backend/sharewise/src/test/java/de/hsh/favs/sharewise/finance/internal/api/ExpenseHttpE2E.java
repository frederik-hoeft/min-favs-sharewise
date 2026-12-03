package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceFaultTriggers;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.shared.infra.web.AttestationTransport;
import de.hsh.favs.sharewise.testsupport.execution.AdjustableClock;
import de.hsh.favs.sharewise.testsupport.groups.GroupAttestationTestKeys;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The expense routes over real HTTP, with primary bearers, attestations acquired from the production
 * Group issuer, and PostgreSQL (EXM-T20, T21, the HTTP part of T19, EXM-A01 to A03). Group membership
 * and Finance state are committed directly, so no asynchronous projection runs. Every rejected request
 * is shown to leave the complete committed Finance state unchanged; each scenario owns a disposable
 * database.
 */
@Tag("e2e")
class ExpenseHttpE2E {

    private static final String ATTESTATIONS = "/api/groups/v1/domain-principal/attestations";
    private static final String JSON = "application/json";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final UUID ALICE = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    private static final UUID BOB = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be402");
    private static final UUID CAROL = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be403");
    /** Attestation lifetime plus the default verification skew. */
    private static final Duration ATTESTATION_VALIDITY = Duration.ofSeconds(120 + 15);

    @Test
    void aChallengedRequestHasNoEffectAndItsReplayWithAcquiredEvidenceCommitsOnce() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String expenses = expenses(group);
            String input = """
                {"name":"Dinner","description":null,"totalAmountMinor":1000,"participantIds":["%s","%s"],\
                "splitStrategy":"equal"}""".formatted(ALICE, BOB);
            FinanceTestFixture.CommittedState before = server.committed();

            HttpResponse<String> challenged = server.send("POST", expenses, ALICE, input, null);
            assertProblem(challenged, 401, "attestation_required");
            assertEquals("group-membership", JsonPath.read(challenged.body(), "$.authorization.requirementId"));
            assertEquals(Map.of("authority", "groups", "kind", "membership", "scope", group.toString()),
                JsonPath.read(challenged.body(), "$.authorization.credential"));
            assertEquals("path_affine", JsonPath.read(challenged.body(), "$.authorization.cache.policy"));
            assertEquals(before, server.committed());

            String evidence = server.acquire(ALICE, group);
            HttpResponse<String> created = server.send("POST", expenses, ALICE, input, evidence);
            assertEquals(201, created.statusCode(), created.body());
            assertNonCacheable(created);
            String key = JsonPath.read(created.body(), "$.key");
            assertEquals(expenses + "/" + key, created.headers().firstValue("Location").orElseThrow());
            assertEquals(Map.of("groupId", group.toString(), "key", key, "revision", "0000000000000001"),
                JsonPath.read(created.body(), "$"));
            List<Allocation> halves = List.of(new Allocation(ALICE, new ExpenseAmount(500)),
                new Allocation(BOB, new ExpenseAmount(500)));
            assertEquals(List.of(new ExpenseVersion(group, UUID.fromString(key), new FinancialRevision(1), ALICE,
                "Dinner", null, new ExpenseAmount(1000), SplitStrategy.EQUAL, false, halves)),
                FinanceTestFixture.expenseVersions(server.fixture(), group));

            // Correction and removal admit the same evidence; the removal names the corrected version.
            String expense = expenses + "/" + key;
            HttpResponse<String> corrected = server.send("PUT", expense, ALICE,
                input.replace("\"Dinner\"", "\"Lunch\"").replaceFirst("\\{", "{\"expectedRevision\":\"0000000000000001\","),
                evidence);
            assertEquals(200, corrected.statusCode(), corrected.body());
            assertNonCacheable(corrected);
            assertEquals(Optional.empty(), corrected.headers().firstValue("Location"));
            assertEquals(Map.of("groupId", group.toString(), "key", key, "revision", "0000000000000002"),
                JsonPath.read(corrected.body(), "$"));
            HttpResponse<String> removed = server.send("DELETE", expense + "?expectedRevision=0000000000000002", ALICE,
                null, evidence);
            assertEquals(200, removed.statusCode(), removed.body());
            assertNonCacheable(removed);
            assertEquals(Map.of("groupId", group.toString(), "key", key, "revision", "0000000000000003"),
                JsonPath.read(removed.body(), "$"));
            assertEquals(List.of("create|" + ALICE, "update|" + ALICE, "delete|" + ALICE),
                FinanceTestFixture.changeRecords(server.fixture(), group).stream()
                    .map(entry -> entry.getKind().getLiteral() + "|" + entry.getActorId()).toList());
        });
    }

    @Test
    void evidenceThatDoesNotBelongToThisRequestNeverReachesFinanceState() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            UUID other = server.openGroup(ALICE);
            String expenses = expenses(group);
            String input = """
                {"name":"Taxi","totalAmountMinor":10,"splitStrategy":"fixed","allocations":[\
                {"participantId":"%s","amountMinor":10}]}""".formatted(BOB);
            FinanceTestFixture.CommittedState before = server.committed();
            String own = server.acquire(ALICE, group);

            assertEquals(401, server.send("POST", expenses, Optional.empty(), input, own).statusCode());
            assertEquals(401, server.send("POST", expenses, Optional.of("Bearer "
                + TestAccessTokens.expiredAccessToken(ALICE)), input, own).statusCode());
            HttpResponse<String> otherGroup = server.send("POST", expenses, ALICE, input, server.acquire(ALICE, other));
            assertProblem(otherGroup, 401, "attestation_required");
            assertEquals(group.toString(), JsonPath.read(otherGroup.body(), "$.authorization.credential.scope"));
            assertProblem(server.send("POST", expenses, ALICE, input, server.acquire(BOB, group)), 401,
                "invalid_attestation");
            assertProblem(server.send("POST", expenses, Optional.of("Bearer "
                + TestAccessTokens.accessToken(ALICE, UUID.randomUUID().toString())), input, own), 401,
                "invalid_attestation");
            server.clock().setInstant(server.clock().instant().plus(ATTESTATION_VALIDITY).plusSeconds(1));
            assertProblem(server.send("POST", expenses, ALICE, input, own), 401, "invalid_attestation");
            assertEquals(before, server.committed());

            HttpResponse<String> created = server.send("POST", expenses, ALICE, input, server.acquire(ALICE, group));
            assertEquals(201, created.statusCode(), created.body());
            assertEquals(1, FinanceTestFixture.changeRecords(server.fixture(), group).size());
        });
    }

    @Test
    void withoutEvidenceExistingMissingAndProvisioningGroupsAreIndistinguishable() throws Exception {
        withServer(server -> {
            UUID open = server.openGroup(ALICE, BOB);
            UUID provisioning = GroupTestFixture.seedGroup(server.fixture(), "Provisioning", ALICE);
            FinanceTestFixture.seedRoot(server.fixture(), provisioning, FinancialGroupState.PROVISIONING, 0);
            UUID withoutRoot = GroupTestFixture.seedGroup(server.fixture(), "Without root", ALICE);
            UUID missing = UUID.randomUUID();
            UUID key = UUID.randomUUID();
            FinanceTestFixture.CommittedState before = server.committed();

            for (UUID caller : List.of(ALICE, CAROL)) {
                List<String> answers = List.of(open, provisioning, withoutRoot, missing).stream()
                    .map(group -> server.unchecked(() -> {
                        String expense = expenses(group) + "/" + key;
                        return String.join("\n", answer(server.send("POST", expenses(group), caller, "{}", null), group),
                            answer(server.send("PUT", expense, caller, "{\"name\":\"x\"}", null), group),
                            answer(server.send("DELETE", expense + "?expectedRevision=0000000000000001", caller, null,
                                null), group));
                    }))
                    .distinct().toList();
                assertEquals(1, answers.size(), String.join("\n---\n", answers));
                assertTrue(answers.getFirst().startsWith("401|"), answers.getFirst());
            }
            assertEquals(before, server.committed());

            // Only an admitted member learns the state, and only through the failure table.
            assertProblem(server.send("POST", expenses(provisioning), ALICE, "{}",
                server.acquire(ALICE, provisioning)), 400, "validation_failed");
            String input = """
                {"name":"Rent","totalAmountMinor":5,"splitStrategy":"equal","participantIds":["%s"]}""".formatted(ALICE);
            assertProblem(server.send("POST", expenses(provisioning), ALICE, input,
                server.acquire(ALICE, provisioning)), 409, "finance_group_not_ready");
            assertProblem(server.send("POST", expenses(withoutRoot), ALICE, input,
                server.acquire(ALICE, withoutRoot)), 409, "finance_group_not_ready");
            assertEquals(before, server.committed());
        });
    }

    @Test
    void stateDependentRejectionsReachTheClientAsContractProblemsWithoutEffect() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            FinanceTestFixture.seedActor(server.fixture(), new FinancialActor(group, CAROL, MembershipState.REMOVED, 2));
            String alice = server.acquire(ALICE, group);
            String input = """
                {"name":"Lunch","totalAmountMinor":30,"splitStrategy":"equal","participantIds":["%s","%s"]}""";
            HttpResponse<String> created = server.send("POST", expenses(group), ALICE, input.formatted(ALICE, BOB), alice);
            assertEquals(201, created.statusCode(), created.body());
            String expense = expenses(group) + "/" + JsonPath.read(created.body(), "$.key");
            FinanceTestFixture.CommittedState before = server.committed();

            assertProblem(server.send("POST", expenses(group), ALICE, input.formatted(ALICE, CAROL), alice), 409,
                "finance_actor_inactive");
            assertProblem(server.send("PUT", expense, BOB, "{\"expectedRevision\":\"0000000000000001\","
                + input.formatted(ALICE, BOB).substring(1), server.acquire(BOB, group)), 403, "finance_payer_required");
            assertProblem(server.send("DELETE", expense + "?expectedRevision=0000000000000002", ALICE, null, alice), 409,
                "finance_expense_version_conflict");
            assertProblem(server.send("DELETE", expenses(group) + "/" + UUID.randomUUID()
                + "?expectedRevision=0000000000000001", ALICE, null, alice), 404, "finance_expense_not_found");
            // Tomcat's own query parsing: the repeated parameter reaches the route as two values.
            assertEquals(List.of("expectedRevision"), fieldNames(assertProblem(server.send("DELETE", expense
                + "?expectedRevision=0000000000000001&expectedRevision=0000000000000001", ALICE, null, alice), 400,
                "validation_failed")));
            assertEquals(List.of("groupId"), fieldNames(assertProblem(server.send("POST",
                expenses(group).replace(group.toString(), group.toString().toUpperCase()), ALICE,
                input.formatted(ALICE, BOB), alice), 400, "validation_failed")));
            assertEquals(before, server.committed());
        });
    }

    /**
     * The removal's expected revision is a query parameter only (EXM-I07). A form-encoded DELETE body
     * is not a second source: it neither supplies a missing revision nor makes a single query value a
     * repeated one, while Tomcat still decodes the query.
     */
    @Test
    void aRemovalTakesItsExpectedRevisionFromTheQueryOnly() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String alice = server.acquire(ALICE, group);
            HttpResponse<String> created = server.send("POST", expenses(group), ALICE, """
                {"name":"Lunch","totalAmountMinor":30,"splitStrategy":"equal","participantIds":["%s"]}"""
                .formatted(BOB), alice);
            assertEquals(201, created.statusCode(), created.body());
            String expense = expenses(group) + "/" + JsonPath.read(created.body(), "$.key");
            FinanceTestFixture.CommittedState before = server.committed();

            HttpResponse<String> bodyOnly = assertProblem(server.send("DELETE", expense, ALICE, FORM,
                "expectedRevision=0000000000000001", alice), 400, "validation_failed");
            assertEquals(List.of("expectedRevision"), fieldNames(bodyOnly));
            assertEquals(List.of("required"), JsonPath.read(bodyOnly.body(), "$.fieldErrors[*].code"));
            assertEquals(before, server.committed());

            HttpResponse<String> removed = server.send("DELETE", expense
                + "?expected%52evision=000000000000000%31", ALICE, FORM, "expectedRevision=0000000000000002", alice);
            assertEquals(200, removed.statusCode(), removed.body());
            assertEquals("0000000000000002", JsonPath.read(removed.body(), "$.revision"));
        });
    }

    /**
     * A deferred constraint trigger fails the real commit behind the route (EXM-T19): the client
     * receives the generic internal error without internal detail, the server does not retry, and
     * nothing is committed.
     */
    @Test
    void aFailedCommitIsAGenericInternalErrorWithoutRetryOrEffect() throws Exception {
        withServer(FinanceFaultTriggers::install, server -> {
            UUID group = server.openGroup(ALICE);
            String evidence = server.acquire(ALICE, group);
            String input = """
                {"name":"Rent","totalAmountMinor":5,"splitStrategy":"equal","participantIds":["%s"]}""".formatted(ALICE);
            FinanceTestFixture.CommittedState before = server.committed();

            FinanceFaultTriggers.arm(server.fixture(), FinanceFaultTriggers.Point.COMMIT);
            HttpResponse<String> failed = server.send("POST", expenses(group), ALICE, input, evidence);
            assertProblem(failed, 500, "internal_error");
            assertEquals(Map.of("type", "about:blank", "title", "Internal Server Error", "status", 500,
                "detail", "An unexpected error occurred.", "code", "internal_error"), JsonPath.read(failed.body(), "$"));
            assertEquals(Optional.empty(), failed.headers().firstValue("Location"));
            assertEquals(1, FinanceFaultTriggers.journalAttempts(server.fixture()), "exactly one attempt");
            assertEquals(before, server.committed());

            FinanceFaultTriggers.disarm(server.fixture(), FinanceFaultTriggers.Point.COMMIT);
            HttpResponse<String> created = server.send("POST", expenses(group), ALICE, input, evidence);
            assertEquals(201, created.statusCode(), created.body());
            assertEquals("0000000000000001", JsonPath.read(created.body(), "$.revision"));
        });
    }

    private static String expenses(UUID group) {
        return "/api/finance/v1/groups/" + group + "/expenses";
    }

    /** Status, the headers a client may observe, and the body with the path's group ID neutralized. */
    private static String answer(HttpResponse<String> response, UUID group) {
        return response.statusCode() + "|" + response.headers().firstValue("Content-Type").orElse("")
            + "|" + response.headers().firstValue("Cache-Control").orElse("")
            + "|" + response.headers().allValues("WWW-Authenticate")
            + "|" + response.body().replace(group.toString(), "{groupId}");
    }

    private static HttpResponse<String> assertProblem(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(""));
        assertEquals(code, JsonPath.read(response.body(), "$.code"));
        assertNonCacheable(response);
        return response;
    }

    private static List<String> fieldNames(HttpResponse<String> response) {
        return JsonPath.read(response.body(), "$.fieldErrors[*].field");
    }

    private static void assertNonCacheable(HttpResponse<String> response) {
        String cacheControl = response.headers().firstValue("Cache-Control").orElse("");
        assertTrue(cacheControl.contains("no-store"), cacheControl);
    }

    private static void withServer(ServerTest test) throws Exception {
        withServer(database -> { }, test);
    }

    private static void withServer(IntegrationTestContext.DatabasePreparation preparation, ServerTest test)
            throws Exception {
        try (IntegrationTestContext fixture = IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), preparation,
                GroupAttestationTestKeys.settings(), ShareWiseApplication.class,
                ProductionEntityScanConfiguration.class, TestAccessTokenConfiguration.class, AttestationClock.class);
             HttpClient client = HttpClient.newHttpClient()) {
            int port = ((ServletWebServerApplicationContext) fixture.context()).getWebServer().getPort();
            GroupTestFixture.provision(fixture, ALICE, BOB, CAROL);
            test.run(new Server(fixture, client, URI.create("http://127.0.0.1:" + port)));
        }
    }

    @FunctionalInterface
    private interface ServerTest {
        void run(Server server) throws Exception;
    }

    @FunctionalInterface
    private interface Request<T> {
        T send() throws Exception;
    }

    private record Server(IntegrationTestContext fixture, HttpClient client, URI base) {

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
