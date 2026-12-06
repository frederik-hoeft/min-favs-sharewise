package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ATTESTATION_VALIDITY;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.CAROL;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.answer;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.expenses;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.fieldNames;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Finance read routes over real HTTP, with primary bearers, attestations acquired from the production
 * Group issuer, PostgreSQL and expenses committed through the real mutation routes (QRY-T01, the HTTP
 * parts of T02, T09 and T16). A server-wide statement log shows that no rejected request executes a
 * Finance statement, and that an admitted read does.
 */
@Tag("e2e")
class FinancialReadHttpE2E {

    /** The instant syntax the frontend codec accepts. */
    private static final Pattern UTC_INSTANT =
        Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z");
    private static final String FINANCE = "finance";

    @Test
    void everyRouteServesTheContractShapesOfCommittedMutations() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String evidence = server.acquire(ALICE, group);
            String key = created(server.send("POST", expenses(group), ALICE, """
                {"name":"Dinner","description":null,"totalAmountMinor":1001,"splitStrategy":"equal",\
                "participantIds":["%s","%s"]}""".formatted(ALICE, BOB), evidence));
            String expense = expenses(group) + "/" + key;
            assertEquals(200, server.send("PUT", expense, ALICE, """
                {"expectedRevision":"0000000000000001","name":"Lunch","description":"With dessert",\
                "totalAmountMinor":1200,"splitStrategy":"equal","participantIds":["%s","%s"]}"""
                .formatted(ALICE, BOB), evidence).statusCode());
            Map<Long, String> recorded = recordedInstants(server, group);

            server.statements().clear();
            String list = read(server.get(expenses(group), ALICE, evidence));
            assertEquals(1, server.statements().statementsOn(FINANCE).size(), "one statement per read");
            assertSnapshot(list, group, "0000000000000002", "open");
            assertEquals(List.of(key), JsonPath.read(list, "$.items[*].key"));
            assertEquals(Map.of("actorId", ALICE.toString(), "revision", "0000000000000002", "createdAt",
                recorded.get(2L)), JsonPath.read(list, "$.items[0].change"));
            assertEquals(List.of("Lunch", "With dessert", 1200, "equal", 2), List.of(
                JsonPath.read(list, "$.items[0].name"), JsonPath.read(list, "$.items[0].description"),
                JsonPath.read(list, "$.items[0].totalAmountMinor"), JsonPath.read(list, "$.items[0].splitStrategy"),
                JsonPath.read(list, "$.items[0].participantCount")));
            // Payers, authors and the caller only: Bob is a participant, listed by the detail.
            assertEquals(List.of(Map.of("userId", ALICE.toString(), "status", "active")),
                JsonPath.read(list, "$.actors"));

            // The bounded detail selects the created version with its own metadata and stored shares.
            String detail = read(server.get(expense + "?maxRevision=0000000000000001", ALICE, evidence));
            assertSnapshot(detail, group, "0000000000000001", "open");
            assertEquals(Map.of("actorId", ALICE.toString(), "revision", "0000000000000001", "createdAt",
                recorded.get(1L)), JsonPath.read(detail, "$.expense.change"));
            assertEquals("Dinner", JsonPath.read(detail, "$.expense.name"));
            assertTrue(detail.contains("\"description\":null"), detail);
            ExpenseVersion first = FinanceTestFixture.expenseVersions(server.fixture(), group).stream()
                .filter(version -> version.revision().value() == 1).findFirst().orElseThrow();
            List<Map<String, Object>> stored = first.shares().stream().map(share -> Map.<String, Object>of(
                "participantId", share.participantId().toString(), "amountMinor", share.amount().value())).toList();
            assertEquals(stored, JsonPath.read(detail, "$.expense.allocations"));
            assertEquals(1001, stored.stream().mapToInt(share -> (Integer) share.get("amountMinor")).sum());
            assertEquals(List.of(Map.of("userId", ALICE.toString(), "status", "active"),
                Map.of("userId", BOB.toString(), "status", "active")), JsonPath.read(detail, "$.actors"));

            String history = read(server.get(expense + "/history", ALICE, evidence));
            String journal = read(server.get("/api/finance/v1/groups/" + group + "/history", ALICE, evidence));
            for (String view : List.of(history, journal)) {
                assertSnapshot(view, group, "0000000000000002", "open");
                assertEquals(List.of(Map.of("actorId", ALICE.toString(), "revision", "0000000000000002",
                    "createdAt", recorded.get(2L), "subject", "expense", "kind", "update", "expense", Map.of(
                        "key", key, "name", "Lunch", "payerId", ALICE.toString(), "totalAmountMinor", 1200)),
                    Map.of("actorId", ALICE.toString(), "revision", "0000000000000001", "createdAt", recorded.get(1L),
                        "subject", "expense", "kind", "create", "expense", Map.of("key", key, "name", "Dinner",
                            "payerId", ALICE.toString(), "totalAmountMinor", 1001))),
                    JsonPath.read(view, "$.items"));
            }

            String actors = read(server.get("/api/finance/v1/groups/" + group + "/actors", ALICE, evidence));
            assertSnapshot(actors, group, "0000000000000002", "open");
            assertEquals(List.of(Map.of("userId", ALICE.toString(), "status", "active"),
                Map.of("userId", BOB.toString(), "status", "active")), JsonPath.read(actors, "$.items"));
        });
    }

    @Test
    void withoutValidEvidenceNoRouteExecutesAFinanceStatementOrTellsGroupsApart() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            UUID other = server.openGroup(ALICE);
            UUID provisioning = GroupTestFixture.seedGroup(server.fixture(), "Provisioning", ALICE);
            FinanceTestFixture.seedRoot(server.fixture(), provisioning, FinancialGroupState.PROVISIONING, 0);
            UUID withoutRoot = GroupTestFixture.seedGroup(server.fixture(), "Without root", ALICE);
            String own = server.acquire(ALICE, group);
            String key = created(server.send("POST", expenses(group), ALICE, """
                {"name":"Rent","totalAmountMinor":5,"splitStrategy":"equal","participantIds":["%s"]}"""
                .formatted(ALICE), own));
            String settlementKey = created(server.send("POST", SettlementHttpE2E.settlements(group), ALICE, """
                {"senderId":"%s","recipientId":"%s","amountMinor":5}""".formatted(ALICE, BOB), own));
            String foreign = server.acquire(ALICE, other);
            String bobs = server.acquire(BOB, group);
            server.statements().clear();

            for (FinanceReadRoute readRoute : FinanceReadRoute.values()) {
                String route = readRoute.path(group, "settlement".equals(readRoute.subject()) ? settlementKey : key);
                assertProblem(server.send("GET", route, Optional.empty(), null, null), 401, "authentication_required");
                HttpResponse<String> unbound = assertProblem(server.send("GET", route, Optional.empty(), null, own),
                    401, "invalid_attestation");
                assertEquals(0, JsonPath.<Integer>read(unbound.body(), "$.authorization.rejectedIndex"));
                assertProblem(server.send("GET", route, Optional.of("Bearer invalid"), null, own), 401, "invalid_credential");
                assertProblem(server.send("GET", route, Optional.of("Bearer "
                    + TestAccessTokens.expiredAccessToken(ALICE)), null, own), 401, "invalid_credential");
                assertEquals(group.toString(), JsonPath.read(assertProblem(server.get(route, ALICE, null), 401,
                    "attestation_required").body(), "$.authorization.credential.scope"));
                assertEquals(group.toString(), JsonPath.read(assertProblem(server.get(route, ALICE, foreign), 401,
                    "attestation_required").body(), "$.authorization.credential.scope"));
                assertProblem(server.get(route, ALICE, bobs), 401, "invalid_attestation");
                assertProblem(server.send("GET", route, Optional.of("Bearer "
                    + TestAccessTokens.accessToken(ALICE, UUID.randomUUID().toString())), null, own), 401,
                    "invalid_attestation");
            }
            // Existing, provisioning, rootless and missing groups answer alike, for a member and an outsider.
            for (UUID caller : List.of(ALICE, CAROL)) {
                for (FinanceReadRoute route : FinanceReadRoute.values()) {
                    List<String> answers = List.of(group, provisioning, withoutRoot, UUID.randomUUID()).stream()
                        .map(target -> server.unchecked(() -> answer(server.get(
                            route.path(target, "settlement".equals(route.subject()) ? settlementKey : key), caller, null), target)))
                        .distinct().toList();
                    assertEquals(1, answers.size(), String.join("\n---\n", answers));
                    assertTrue(answers.getFirst().startsWith("401|"), answers.getFirst());
                }
            }
            server.clock().setInstant(server.clock().instant().plus(ATTESTATION_VALIDITY).plusSeconds(1));
            for (FinanceReadRoute readRoute : FinanceReadRoute.values()) {
                String route = readRoute.path(group, "settlement".equals(readRoute.subject()) ? settlementKey : key);
                assertProblem(server.get(route, ALICE, own), 401, "invalid_attestation");
            }
            assertEquals(List.of(), server.statements().statementsOn(FINANCE));

            read(server.get(expenses(group), ALICE, server.acquire(ALICE, group)));
            assertEquals(1, server.statements().statementsOn(FINANCE).size(), "the log observes admitted reads");
        });
    }

    @Test
    void aMemberWithoutAnActorIsAdmittedAndTheActorListIgnoresABound() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE);
            FinanceTestFixture.seedActor(server.fixture(), new FinancialActor(group, BOB, MembershipState.REMOVED, 2));
            GroupTestFixture.addMember(server.fixture(), group, CAROL, GroupRole.MEMBER);
            String carol = server.acquire(CAROL, group);
            String base = "/api/finance/v1/groups/" + group;

            String actors = read(server.get(base + "/actors?maxRevision=x&maxRevision=0000000000000009", CAROL, carol));
            assertSnapshot(actors, group, "0000000000000000", "open");
            assertEquals(List.of(Map.of("userId", ALICE.toString(), "status", "active"),
                Map.of("userId", BOB.toString(), "status", "inactive")), JsonPath.read(actors, "$.items"));

            String balances = read(server.get(base + "/balances", CAROL, carol));
            assertSnapshot(balances, group, "0000000000000000", "open");
            assertEquals("0", JsonPath.read(balances, "$.totalExpenses.amountMinor"));
            assertEquals("0", JsonPath.read(balances, "$.remaining.amountMinor"));
            assertEquals(List.of(Map.of("userId", ALICE.toString(), "status", "active",
                "balance", Map.of("amountMinor", "0"))), JsonPath.read(balances, "$.items"));

            String list = read(server.get(expenses(group), CAROL, carol));
            assertEquals(List.of(), JsonPath.read(list, "$.items"));
            assertEquals(List.of(), JsonPath.read(list, "$.actors"));
            assertEquals(List.of(), JsonPath.read(read(server.get(base + "/history?maxRevision=0000000000000000",
                CAROL, carol)), "$.items"));
        });
    }

    @Test
    void requestOnlyRejectionsPrecedeAdmissionAndTheFailureTableReachesAdmittedMembers() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE);
            String evidence = server.acquire(ALICE, group);
            String key = created(server.send("POST", expenses(group), ALICE, """
                {"name":"Rent","totalAmountMinor":5,"splitStrategy":"equal","participantIds":["%s"]}"""
                .formatted(ALICE), evidence));
            server.statements().clear();

            for (String attestation : Arrays.asList(null, evidence)) {
                for (FinanceReadRoute readRoute : FinanceReadRoute.values()) {
                    if (!readRoute.bounded()) {
                        continue;
                    }
                    String route = readRoute.path(group, key);
                    // Tomcat's own query parsing: empty, noncanonical, out of domain, and repeated.
                    for (String query : List.of("?maxRevision=", "?maxRevision=000000000000000A",
                            "?maxRevision=8000000000000000", "?maxRevision=0000000000000000,0000000000000001",
                            "?maxRevision=0000000000000001&maxRevision=0000000000000001")) {
                        assertProblem(server.get(route + query, ALICE, attestation), 400, "finance_invalid_revision");
                    }
                }
                String upper = expenses(group).replace(group.toString(), group.toString().toUpperCase());
                assertEquals(List.of("groupId"), fieldNames(assertProblem(server.get(upper + "?maxRevision=x", ALICE,
                    attestation), 400, "validation_failed")));
                assertEquals(List.of("expenseKey"), fieldNames(assertProblem(server.get(expenses(group) + "/"
                    + key.toUpperCase() + "/history", ALICE, attestation), 400, "validation_failed")));
            }
            assertEquals(List.of(), server.statements().statementsOn(FINANCE));

            UUID provisioning = GroupTestFixture.seedGroup(server.fixture(), "Provisioning", ALICE);
            FinanceTestFixture.seedRoot(server.fixture(), provisioning, FinancialGroupState.PROVISIONING, 0);
            assertProblem(server.get(expenses(provisioning), ALICE, server.acquire(ALICE, provisioning)), 409,
                "finance_group_not_ready");
            for (FinanceReadRoute readRoute : FinanceReadRoute.values()) {
                if (!readRoute.bounded()) {
                    continue;
                }
                String route = readRoute.path(group, key);
                assertProblem(server.get(route + "?maxRevision=0000000000000002", ALICE, evidence), 400,
                    "finance_invalid_revision");
            }
            assertProblem(server.get(expenses(group) + "/" + key + "?maxRevision=0000000000000000", ALICE, evidence),
                404, "finance_expense_not_found");
            assertProblem(server.get(expenses(group) + "/" + UUID.randomUUID() + "/history", ALICE, evidence), 404,
                "finance_expense_not_found");
        });
    }

    /**
     * A journal that violates its data contract reaches the client as the generic internal error,
     * without a partial body (QRY-T12) for a gap below the head. A valid mixed-subject journal
     * and its restricted entity history remain readable.
     */
    @Test
    void aJournalThatViolatesItsDataContractIsTheGenericInternalError() throws Exception {
        withServer(server -> {
            UUID gap = GroupTestFixture.seedGroup(server.fixture(), "Gap", ALICE);
            FinanceTestFixture.seedRoot(server.fixture(), gap, FinancialGroupState.OPEN, 1);
            FinanceTestFixture.seedActor(server.fixture(), new FinancialActor(gap, ALICE, MembershipState.ACTIVE, 1));
            UUID settled = GroupTestFixture.seedGroup(server.fixture(), "Settled", ALICE);
            GroupTestFixture.addMember(server.fixture(), settled, BOB, GroupRole.MEMBER);
            FinanceTestFixture.seedRoot(server.fixture(), settled, FinancialGroupState.OPEN, 1);
            for (UUID member : List.of(ALICE, BOB)) {
                FinanceTestFixture.seedActor(server.fixture(), new FinancialActor(settled, member,
                    MembershipState.ACTIVE, 1));
            }
            FinanceTestFixture.seedSettlement(server.fixture(), settled, 1, ALICE, BOB);
            String evidence = server.acquire(ALICE, settled);
            String key = created(server.send("POST", expenses(settled), ALICE, """
                {"name":"Rent","totalAmountMinor":5,"splitStrategy":"equal","participantIds":["%s"]}"""
                .formatted(ALICE), evidence));

            HttpResponse<String> failed = server.get("/api/finance/v1/groups/" + gap + "/history", ALICE,
                server.acquire(ALICE, gap));
            assertProblem(failed, 500, "internal_error");
            assertEquals(Map.of("type", "about:blank", "title", "Internal Server Error", "status", 500,
                "detail", "An unexpected error occurred.", "code", "internal_error"), JsonPath.read(failed.body(),
                "$"));
            String mixed = read(server.get("/api/finance/v1/groups/" + settled + "/history", ALICE, evidence));
            assertEquals(List.of("expense", "settlement"), JsonPath.read(mixed, "$.items[*].subject"));
            String history = read(server.get(expenses(settled) + "/" + key + "/history", ALICE, evidence));
            assertEquals(List.of("0000000000000002"), JsonPath.read(history, "$.items[*].revision"));
        });
    }

    private static String created(HttpResponse<String> response) {
        assertEquals(201, response.statusCode(), response.body());
        return JsonPath.read(response.body(), "$.key");
    }

    /** A successful read: its JSON body, sent with {@code Cache-Control: no-store}. */
    private static String read(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(""));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        return response.body();
    }

    private static void assertSnapshot(String body, UUID group, String revision, String state) {
        assertEquals(List.of(group.toString(), revision, state), List.of(JsonPath.read(body, "$.groupId"),
            JsonPath.read(body, "$.revision"), JsonPath.read(body, "$.state")));
    }

    /** Each change's recorded time as the wire spells it, checked against the codec's instant syntax. */
    private static Map<Long, String> recordedInstants(FinanceHttpFixture.Server server, UUID group) throws Exception {
        Map<Long, String> instants = new HashMap<>();
        for (ChangeRecordsRecord entry : FinanceTestFixture.changeRecords(server.fixture(), group)) {
            Instant recorded = entry.getCreatedAt().toInstant();
            String wire = recorded.toString();
            assertTrue(UTC_INSTANT.matcher(wire).matches(), wire);
            instants.put(entry.getRevision(), wire);
        }
        return instants;
    }
}
