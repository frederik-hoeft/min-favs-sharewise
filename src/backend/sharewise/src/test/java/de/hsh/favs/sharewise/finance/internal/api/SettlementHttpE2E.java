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
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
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
            UUID other = server.openGroup(ALICE);
            String base = settlements(group);
            String input = """
                {"senderId":"%s","recipientId":"%s","amountMinor":2147483647}""".formatted(ALICE, BOB);
            FinanceTestFixture.CommittedState before = server.committed();
            server.statements().clear();
            HttpResponse<String> denied = server.send("POST", base, ALICE, input, null);
            assertProblem(denied, 401, "attestation_required");
            assertEquals("group-membership", JsonPath.read(denied.body(), "$.authorization.requirementId"));
            assertProblem(server.send("POST", base, ALICE, input, server.acquire(ALICE, other)), 401, "attestation_required");
            assertEquals(List.of(), server.statements().statementsOn("finance"));
            assertEquals(before, server.committed());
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
            String otherEvidence = server.acquire(ALICE, other);
            for (String route : List.of(base, path, path + "/history")) {
                server.statements().clear();
                assertProblem(server.get(route, ALICE, null), 401, "attestation_required");
                assertProblem(server.get(route, ALICE, otherEvidence), 401, "attestation_required");
                assertEquals(List.of(), server.statements().statementsOn("finance"));
            }
            assertEquals("0000000000000001", JsonPath.read(server.get(path, ALICE, alice).body(), "$.revision"));
            assertEquals(path, created.headers().firstValue("Location").orElseThrow());
            assertEquals(Map.of("groupId", group.toString(), "key", key, "revision", "0000000000000001"), JsonPath.read(created.body(), "$"));
            String correction = "{\"amountMinor\":12,\"expectedRevision\":\"0000000000000001\"}";
            FinanceTestFixture.CommittedState one = server.committed();
            server.statements().clear();
            assertProblem(server.send("PUT", path, CAROL, correction, carol), 403, "finance_settlement_party_required");
            assertStatements(server, 3);
            assertProblem(server.send("PUT", path, ALICE, correction, null), 401, "attestation_required");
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
            assertProblem(server.send("DELETE", path + "?expectedRevision=0000000000000002", BOB, null, null), 401, "attestation_required");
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

    @Test
    void malformedAndInvalidCommandsNeverWrite() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String base = settlements(group);
            String key = base + "/" + UUID.randomUUID();
            String alice = server.acquire(ALICE, group);
            FinanceTestFixture.CommittedState before = server.committed();
            assertEquals(List.of("senderId", "recipientId", "amountMinor"), fieldNames(assertProblem(
                server.send("POST", base, ALICE, "{}", alice), 400, "validation_failed")));
            assertEquals(List.of("expectedRevision"), fieldNames(assertProblem(server.send("DELETE", key
                + "?expectedRevision=0000000000000001&expectedRevision=0000000000000002", ALICE, null, alice),
                400, "validation_failed")));
            for (String token : List.of("1.0", "1e0", "\"1\"")) {
                assertEquals(400, server.send("POST", base, ALICE, "{\"amountMinor\":" + token + "}", alice).statusCode());
            }
            assertEquals(400, server.send("PUT", key, ALICE, "{\"recipientId\":\"" + BOB + "\"}", alice).statusCode());
            assertEquals(before, server.committed());
        });
    }

    static String settlements(UUID group) {
        return "/api/finance/v1/groups/" + group + "/settlements";
    }
}
