package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.CAROL;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertNonCacheable;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertStatements;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.fieldNames;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Real ingress, Group-issued evidence, PostgreSQL and committed Settlement acknowledgments. */
@Tag("e2e")
class SettlementHttpE2E {
    @Test
    void senderAndRecipientCanReportAndEditWithScopedEvidence() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            String base = settlements(group);
            String input = """
                {"senderId":"%s","recipientId":"%s","amountMinor":2147483647}""".formatted(ALICE, BOB);
            String alice = server.acquire(ALICE, group);
            String bob = server.acquire(BOB, group);
            String carol = server.acquire(CAROL, group);
            server.statements().clear();
            HttpResponse<String> created = server.send("POST", base, BOB, input, bob);
            assertEquals(201, created.statusCode(), created.body());
            assertStatements(server, 6);
            assertNonCacheable(created);
            String key = JsonPath.read(created.body(), "$.key");
            String path = base + "/" + key;
            assertEquals("0000000000000001", JsonPath.read(server.get(path, ALICE, alice).body(), "$.revision"));
            assertEquals(path, created.headers().firstValue("Location").orElseThrow());
            assertEquals(Map.of("groupId", group.toString(), "key", key, "revision", "0000000000000001"), JsonPath.read(created.body(), "$"));
            String correction = "{\"amountMinor\":12,\"expectedRevision\":\"0000000000000001\"}";
            FinanceTestFixture.CommittedState one = server.committed();
            server.statements().clear();
            assertProblem(server.send("PUT", path, CAROL, correction, carol), 403, "finance_settlement_party_required");
            assertStatements(server, 3);
            assertEquals(one, server.committed());
            server.statements().clear();
            HttpResponse<String> corrected = server.send("PUT", path, ALICE, correction, alice);
            assertEquals(200, corrected.statusCode(), corrected.body());
            assertStatements(server, 7);
            assertNonCacheable(corrected);
            assertEquals("0000000000000002", JsonPath.read(corrected.body(), "$.revision"));
            FinanceTestFixture.CommittedState two = server.committed();
            server.statements().clear();
            assertProblem(server.send("DELETE", path + "?expectedRevision=0000000000000001", BOB, null, bob), 409, "finance_settlement_version_conflict");
            assertStatements(server, 3);
            assertEquals(two, server.committed());
            server.statements().clear();
            HttpResponse<String> removed = server.send("DELETE", path + "?expectedRevision=0000000000000002", BOB, null, bob);
            assertEquals(200, removed.statusCode(), removed.body());
            assertStatements(server, 7);
            assertNonCacheable(removed);
            assertEquals("0000000000000003", JsonPath.read(removed.body(), "$.revision"));
            List<SettlementVersion> versions = FinanceTestFixture.settlementVersions(server.fixture(), group);
            assertEquals(List.of(Integer.MAX_VALUE, 12, 12), versions.stream().map(v -> v.amount().value()).toList());
            assertTrue(versions.getLast().deleted());
            assertTrue(versions.stream().allMatch(v -> v.senderId().equals(ALICE) && v.recipientId().equals(BOB)));
            assertEquals(List.of(BOB, ALICE, BOB), FinanceTestFixture.changeRecords(server.fixture(), group).stream().map(row -> row.getActorId()).toList());
        });
    }

    private record MutationRequest(String method, String path, String body) { }

    @Test
    void everyMutationRequiresPrimaryAndScopedMembershipCredentials() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            UUID other = server.openGroup(ALICE);
            String base = settlements(group);
            String own = server.acquire(ALICE, group);
            String foreign = server.acquire(ALICE, other);
            String bobs = server.acquire(BOB, group);
            String creation = creation("50");
            HttpResponse<String> created = server.send("POST", base, ALICE, creation, own);
            assertEquals(201, created.statusCode(), created.body());
            String path = base + "/" + JsonPath.<String>read(created.body(), "$.key");
            List<MutationRequest> routes = List.of(new MutationRequest("POST", base, creation),
                new MutationRequest("PUT", path, "{\"amountMinor\":75,\"expectedRevision\":\"0000000000000001\"}"),
                new MutationRequest("DELETE", path + "?expectedRevision=0000000000000001", null));
            FinanceTestFixture.CommittedState before = server.committed();
            for (MutationRequest route : routes) {
                server.statements().clear();
                assertProblem(server.send(route.method(), route.path(), Optional.empty(), route.body(), null),
                    401, "authentication_required");
                HttpResponse<String> unbound = assertProblem(server.send(route.method(), route.path(), Optional.empty(),
                    route.body(), own), 401, "invalid_attestation");
                assertEquals(0, JsonPath.<Integer>read(unbound.body(), "$.authorization.rejectedIndex"));
                assertProblem(server.send(route.method(), route.path(), Optional.of("Bearer invalid"), route.body(), own),
                    401, "invalid_credential");
                assertProblem(server.send(route.method(), route.path(), Optional.of("Bearer "
                    + TestAccessTokens.expiredAccessToken(ALICE)), route.body(), own), 401, "invalid_credential");
                for (String evidence : Arrays.asList(null, foreign)) {
                    HttpResponse<String> denied = assertProblem(server.send(route.method(), route.path(), ALICE,
                        route.body(), evidence), 401, "attestation_required");
                    assertEquals(group.toString(), JsonPath.read(denied.body(), "$.authorization.credential.scope"));
                    assertEquals("group-membership", JsonPath.read(denied.body(), "$.authorization.requirementId"));
                }
                assertProblem(server.send(route.method(), route.path(), ALICE, route.body(), bobs),
                    401, "invalid_attestation");
                assertProblem(server.send(route.method(), route.path(), Optional.of("Bearer "
                    + TestAccessTokens.accessToken(ALICE, UUID.randomUUID().toString())), route.body(), own),
                    401, "invalid_attestation");
                assertEquals(List.of(), server.statements().statementsOn("finance"));
                assertEquals(before, server.committed());
            }
            server.clock().setInstant(server.clock().instant().plus(FinanceHttpFixture.ATTESTATION_VALIDITY).plusSeconds(1));
            for (MutationRequest route : routes) {
                server.statements().clear();
                assertProblem(server.send(route.method(), route.path(), ALICE, route.body(), own), 401, "invalid_attestation");
                assertEquals(List.of(), server.statements().statementsOn("finance"));
                assertEquals(before, server.committed());
            }
        });
    }

    @Test
    void malformedAndInvalidCommandsNeverWrite() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            String base = settlements(group);
            String alice = server.acquire(ALICE, group);
            HttpResponse<String> created = server.send("POST", base, ALICE, creation("50"), alice);
            assertEquals(201, created.statusCode(), created.body());
            String key = base + "/" + JsonPath.<String>read(created.body(), "$.key");
            FinanceTestFixture.CommittedState before = server.committed();
            assertEquals(List.of("senderId", "recipientId", "amountMinor"), fieldNames(assertProblem(
                server.send("POST", base, ALICE, "{}", alice), 400, "validation_failed")));
            assertEquals(List.of("expectedRevision"), fieldNames(assertProblem(server.send("DELETE", key
                + "?expectedRevision=0000000000000001&expectedRevision=0000000000000002", ALICE, null, alice),
                400, "validation_failed")));
            server.statements().clear();
            for (String token : List.of("1.0", "1e0", "\"1\"")) {
                assertProblem(server.send("POST", base, ALICE, creation(token), alice), 400, "malformed_request");
            }
            for (String field : List.of("senderId", "recipientId")) {
                String correction = """
                    {"amountMinor":75,"expectedRevision":"0000000000000001","%s":"%s"}""".formatted(field, CAROL);
                assertProblem(server.send("PUT", key, ALICE, correction, alice), 400, "malformed_request");
            }
            assertEquals(List.of(), server.statements().statementsOn("finance"));
            assertEquals(before, server.committed());
        });
    }

    private static String creation(String amountToken) {
        return """
            {"senderId":"%s","recipientId":"%s","amountMinor":%s}""".formatted(ALICE, BOB, amountToken);
    }

    static String settlements(UUID group) {
        return "/api/finance/v1/groups/" + group + "/settlements";
    }
}
