package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.CAROL;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertNonCacheable;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertStatements;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.expenses;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.fieldNames;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.WAIT;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Close, reopen and archive over real HTTP with attestations from the production Group issuer, the
 * production Group authority port and PostgreSQL (P5.3a LC-02 to LC-08, LC-12; P5.3b). Group membership and Finance state are committed directly; every rejection
 * is shown to leave the complete committed Finance state unchanged.
 */
@Tag("e2e")
class LifecycleHttpE2E {

    @Test
    void closingFreezesExpensesButNotSettlementsAndReopeningRestoresThem() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            String member = server.acquire(BOB, group);

            server.statements().clear();
            HttpResponse<String> closed = server.send("POST", transitions(group), ALICE,
                body("closed", "0000000000000000"), admin);
            assertEquals(200, closed.statusCode(), closed.body());
            assertNonCacheable(closed);
            // Lock, caller actor, advance, state change, journal probe and entry.
            assertStatements(server, 6);
            assertEquals(Map.of("groupId", group.toString(), "revision", "0000000000000001", "state", "closed"),
                JsonPath.read(closed.body(), "$"));
            assertEquals(new FinancialGroup(group, FinancialGroupState.CLOSED, new FinancialRevision(1)),
                FinanceTestFixture.root(server.fixture(), group).orElseThrow());
            ChangeRecordsRecord entry = FinanceTestFixture.changeRecords(server.fixture(), group).getFirst();
            assertEquals("group|update|closed|" + ALICE, entry.getSubject().getLiteral() + "|"
                + entry.getKind().getLiteral() + "|" + entry.getNewState().getLiteral() + "|" + entry.getActorId());

            String expense = """
                {"name":"Dinner","totalAmountMinor":10,"splitStrategy":"equal","participantIds":["%s","%s"]}"""
                .formatted(ALICE, BOB);
            assertProblem(server.send("POST", expenses(group), BOB, expense, member), 409, "finance_group_not_open");
            HttpResponse<String> settlement = server.send("POST", SettlementHttpE2E.settlements(group), BOB, """
                {"senderId":"%s","recipientId":"%s","amountMinor":5}""".formatted(BOB, ALICE), member);
            assertEquals(201, settlement.statusCode(), settlement.body());

            String journal = server.get("/api/finance/v1/groups/" + group + "/history", BOB, member).body();
            assertEquals(List.of("settlement", "group"), JsonPath.read(journal, "$.items[*].subject"));
            assertEquals(List.of("closed"), JsonPath.read(journal, "$.items[?(@.subject == 'group')].newState"));
            assertEquals("closed", JsonPath.read(journal, "$.state"));

            HttpResponse<String> reopened = server.send("POST", transitions(group), ALICE,
                body("open", "0000000000000002"), admin);
            assertEquals(200, reopened.statusCode(), reopened.body());
            assertEquals(Map.of("groupId", group.toString(), "revision", "0000000000000003", "state", "open"),
                JsonPath.read(reopened.body(), "$"));
            HttpResponse<String> created = server.send("POST", expenses(group), BOB, expense, member);
            assertEquals(201, created.statusCode(), created.body());
            assertEquals(4, FinanceTestFixture.changeRecords(server.fixture(), group).size());
        });
    }

    @Test
    void rejectedTransitionsHaveNoEffect() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            String path = transitions(group);
            FinanceTestFixture.CommittedState before = server.committed();

            HttpResponse<String> challenged = server.send("POST", path, ALICE, body("closed", "0000000000000000"), null);
            assertProblem(challenged, 401, "attestation_required");
            assertEquals("group-membership", JsonPath.read(challenged.body(), "$.authorization.requirementId"));
            assertProblem(server.send("POST", path, BOB, body("closed", "0000000000000000"),
                server.acquire(BOB, group)), 403, "finance_administrator_required");
            assertProblem(server.send("POST", path, ALICE, body("closed", "0000000000000001"), admin), 409,
                "finance_group_revision_conflict");
            assertProblem(server.send("POST", path, ALICE, body("open", "0000000000000000"), admin), 409,
                "finance_invalid_transition");
            assertEquals(List.of("newState", "expectedRevision"), fieldNames(assertProblem(
                server.send("POST", path, ALICE, "{\"newState\":\"frozen\",\"expectedRevision\":\"1\"}", admin), 400,
                "validation_failed")));
            assertEquals(List.of("newState", "expectedRevision"), fieldNames(assertProblem(
                server.send("POST", path, ALICE, "{}", admin), 400, "validation_failed")));
            assertEquals(before, server.committed());

            // Stale after a successful close: the same request a second time is rejected.
            assertEquals(200, server.send("POST", path, ALICE, body("closed", "0000000000000000"), admin).statusCode());
            assertProblem(server.send("POST", path, ALICE, body("closed", "0000000000000000"), admin), 409,
                "finance_group_revision_conflict");
            assertEquals(1, FinanceTestFixture.changeRecords(server.fixture(), group).size());
        });
    }

    @Test
    void concurrentClosesAtTheSameHeadCommitOnce() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            String path = transitions(group);
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                Future<HttpResponse<String>> first = queue(server, workers, holder, 1,
                    () -> server.send("POST", path, ALICE, body("closed", "0000000000000000"), admin));
                Future<HttpResponse<String>> second = queue(server, workers, holder, 2,
                    () -> server.send("POST", path, ALICE, body("closed", "0000000000000000"), admin));
                holder.commit();
                // Two waiters are served in queue order in practice; not asserting which close wins keeps
                // the test independent of how PostgreSQL grants a released row lock.
                HttpResponse<String> one = await(first);
                HttpResponse<String> other = await(second);
                HttpResponse<String> winner = one.statusCode() == 200 ? one : other;
                HttpResponse<String> loser = winner == one ? other : one;
                assertEquals(200, winner.statusCode(), winner.body());
                assertEquals("0000000000000001", JsonPath.read(winner.body(), "$.revision"));
                assertProblem(loser, 409, "finance_group_revision_conflict");
            }
            assertEquals(1, FinanceTestFixture.changeRecords(server.fixture(), group).size());
            assertEquals(new FinancialGroup(group, FinancialGroupState.CLOSED, new FinancialRevision(1)),
                FinanceTestFixture.root(server.fixture(), group).orElseThrow());
        });
    }

    @Test
    void lockedPreconditionsAreCheckedForTheAdmittedAdministrator() throws Exception {
        withServer(server -> {
            UUID removed = adminGroup(server, FinancialGroupState.OPEN, MembershipState.REMOVED);
            assertProblem(server.send("POST", transitions(removed), CAROL, body("closed", "0000000000000000"),
                server.acquire(CAROL, removed)), 409, "finance_actor_inactive");
            UUID unknown = adminGroup(server, FinancialGroupState.OPEN, null);
            assertProblem(server.send("POST", transitions(unknown), CAROL, body("closed", "0000000000000000"),
                server.acquire(CAROL, unknown)), 409, "finance_actor_not_ready");
            UUID archived = adminGroup(server, FinancialGroupState.ARCHIVED, MembershipState.ACTIVE);
            assertProblem(server.send("POST", transitions(archived), CAROL, body("open", "0000000000000000"),
                server.acquire(CAROL, archived)), 409, "finance_group_archived");
            UUID provisioning = adminGroup(server, FinancialGroupState.PROVISIONING, null);
            assertProblem(server.send("POST", transitions(provisioning), CAROL, body("closed", "0000000000000000"),
                server.acquire(CAROL, provisioning)), 409, "finance_group_not_ready");
            for (UUID group : List.of(removed, unknown, archived, provisioning)) {
                assertTrue(FinanceTestFixture.changeRecords(server.fixture(), group).isEmpty());
            }
        });
    }

    @Test
    void anUnsettledGroupIsArchivedOnlyAfterTheLastRepaymentAndThenStaysReadOnly() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            String member = server.acquire(BOB, group);
            String path = transitions(group);
            assertEquals(201, server.send("POST", expenses(group), BOB, """
                {"name":"Dinner","totalAmountMinor":10,"splitStrategy":"equal","participantIds":["%s","%s"]}"""
                .formatted(ALICE, BOB), member).statusCode());

            FinanceTestFixture.CommittedState owing = server.committed();
            assertProblem(server.send("POST", path, ALICE, body("archived", "0000000000000001"), admin), 409,
                "finance_group_unsettled");
            assertEquals(owing, server.committed());

            HttpResponse<String> repaid = server.send("POST", SettlementHttpE2E.settlements(group), ALICE, """
                {"senderId":"%s","recipientId":"%s","amountMinor":5}""".formatted(ALICE, BOB), admin);
            assertEquals(201, repaid.statusCode(), repaid.body());
            HttpResponse<String> archived = server.send("POST", path, ALICE, body("archived", "0000000000000002"), admin);
            assertEquals(200, archived.statusCode(), archived.body());
            assertNonCacheable(archived);
            assertEquals(Map.of("groupId", group.toString(), "revision", "0000000000000003", "state", "archived"),
                JsonPath.read(archived.body(), "$"));
            assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, new FinancialRevision(3)),
                FinanceTestFixture.root(server.fixture(), group).orElseThrow());
            List<ChangeRecordsRecord> entries = FinanceTestFixture.changeRecords(server.fixture(), group);
            assertEquals(3, entries.size());
            assertEquals(1, entries.stream().filter(entry -> ("group|update|archived|" + ALICE).equals(
                entry.getSubject().getLiteral() + "|" + entry.getKind().getLiteral() + "|"
                + (entry.getNewState() == null ? null : entry.getNewState().getLiteral()) + "|" + entry.getActorId()))
                .count());

            FinanceTestFixture.CommittedState terminal = server.committed();
            assertProblem(server.send("POST", path, ALICE, body("open", "0000000000000003"), admin), 409,
                "finance_group_archived");
            assertProblem(server.send("POST", path, ALICE, body("archived", "0000000000000003"), admin), 409,
                "finance_group_archived");
            assertProblem(server.send("POST", expenses(group), BOB, """
                {"name":"Taxi","totalAmountMinor":4,"splitStrategy":"equal","participantIds":["%s"]}"""
                .formatted(BOB), member), 409, "finance_group_not_open");
            assertProblem(server.send("POST", SettlementHttpE2E.settlements(group), BOB, """
                {"senderId":"%s","recipientId":"%s","amountMinor":1}""".formatted(BOB, ALICE), member), 409,
                "finance_group_archived");
            assertEquals(terminal, server.committed());

            String balances = server.get("/api/finance/v1/groups/" + group + "/balances", BOB, member).body();
            assertEquals("archived", JsonPath.read(balances, "$.state"));
            assertEquals("0000000000000003", JsonPath.read(balances, "$.revision"));
        });
    }

    @Test
    void archivalAsksGroupManagementAndIgnoresAStillValidAdministratorAttestation() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            // As a real handover would: Bob becomes administrator first, so the group keeps one.
            IntegrationTestContext.seedCommitted(server.fixture().database(), connection -> {
                GroupTestFixture.changeRole(DSL.using(connection, SQLDialect.POSTGRES), group, BOB, GroupRole.ADMIN);
                GroupTestFixture.changeRole(DSL.using(connection, SQLDialect.POSTGRES), group, ALICE, GroupRole.MEMBER);
            });
            FinanceTestFixture.CommittedState before = server.committed();

            assertProblem(server.send("POST", transitions(group), ALICE, body("archived", "0000000000000000"), admin),
                403, "finance_administrator_required");
            assertEquals(before, server.committed());
            // Close and reopen accept the admitted evidence until it expires (P5.3a D1).
            assertEquals(200, server.send("POST", transitions(group), ALICE, body("closed", "0000000000000000"), admin)
                .statusCode());
        });
    }

    @Test
    void anArchivalAndAnExpenseRacingForTheRootLockNeverBothCommit() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            String member = server.acquire(BOB, group);
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                Future<HttpResponse<String>> expense = queue(server, workers, holder, 1,
                    () -> server.send("POST", expenses(group), BOB, """
                        {"name":"Dinner","totalAmountMinor":10,"splitStrategy":"equal","participantIds":["%s","%s"]}"""
                        .formatted(ALICE, BOB), member));
                Future<HttpResponse<String>> archival = queue(server, workers, holder, 2,
                    () -> server.send("POST", transitions(group), ALICE, body("archived", "0000000000000000"), admin));
                holder.commit();
                // Either order is a valid serialization, and in both exactly one of the two commits on the
                // shared head; the test does not depend on how PostgreSQL grants a released row lock.
                HttpResponse<String> expensed = await(expense);
                HttpResponse<String> archived = await(archival);
                if (expensed.statusCode() == 201) {
                    assertProblem(archived, 409, "finance_group_revision_conflict");
                    assertEquals(new FinancialGroup(group, FinancialGroupState.OPEN, new FinancialRevision(1)),
                        FinanceTestFixture.root(server.fixture(), group).orElseThrow());
                } else {
                    assertEquals(200, archived.statusCode(), archived.body());
                    assertProblem(expensed, 409, "finance_group_not_open");
                    assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, new FinancialRevision(1)),
                        FinanceTestFixture.root(server.fixture(), group).orElseThrow());
                }
            }
            assertEquals(1, FinanceTestFixture.changeRecords(server.fixture(), group).size());
        });
    }

    /** A group administered by Carol with a Finance root in the given state and her actor, if any. */
    private static UUID adminGroup(FinanceHttpFixture.Server server, FinancialGroupState state,
            MembershipState actor) throws Exception {
        UUID group = GroupTestFixture.seedGroup(server.fixture(), "Trip", CAROL);
        FinanceTestFixture.seedRoot(server.fixture(), group, state, 0);
        if (actor != null) {
            FinanceTestFixture.seedActor(server.fixture(), new FinancialActor(group, CAROL, actor, 1));
        }
        return group;
    }

    private static <T> Future<T> queue(FinanceHttpFixture.Server server, ExecutorService workers, Connection holder,
            int position, Callable<T> operation) throws Exception {
        Future<T> result = workers.submit(operation);
        awaitLockWaiters(server.fixture(), holder, position, WAIT);
        return result;
    }

    private static String transitions(UUID group) {
        return "/api/finance/v1/groups/" + group + "/transitions";
    }

    private static String body(String newState, String expectedRevision) {
        return "{\"newState\":\"%s\",\"expectedRevision\":\"%s\"}".formatted(newState, expectedRevision);
    }
}
