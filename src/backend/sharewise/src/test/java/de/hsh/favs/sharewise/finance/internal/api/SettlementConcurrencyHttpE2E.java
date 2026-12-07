package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.expenses;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static de.hsh.favs.sharewise.finance.internal.api.SettlementHttpE2E.settlements;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.WAIT;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.projection.MembershipOutcome;
import de.hsh.favs.sharewise.finance.internal.projection.ProjectionDispatch;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Independent HTTP operations queued behind a PostgreSQL root lock, without timing-based races. */
@Tag("e2e")
class SettlementConcurrencyHttpE2E {
    private static final String ONE = "0000000000000001";
    private static final String TWO = "0000000000000002";

    @Test
    void competingCorrectionsAndRemovalOnlyAcceptTheLatestExpectedVersion() throws Exception {
        withServer(server -> {
            for (boolean remove : List.of(false, true)) {
                UUID group = server.openGroup(ALICE, BOB);
                String alice = server.acquire(ALICE, group);
                String bob = server.acquire(BOB, group);
                String key = create(server, group, alice);
                String path = settlements(group) + "/" + key;
                try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                     Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                    Future<HttpResponse<String>> first = queue(server, workers, holder, 1,
                        () -> server.send("PUT", path, BOB, correction(75, ONE), bob));
                    Future<HttpResponse<String>> second = queue(server, workers, holder, 2,
                        () -> remove ? server.send("DELETE", path + "?expectedRevision=" + ONE, ALICE, null, alice)
                            : server.send("PUT", path, ALICE, correction(99, ONE), alice));
                    // A read does not wait for the queued writers or the root lock.
                    Future<HttpResponse<String>> before = workers.submit(() -> server.get(path, ALICE, alice));
                    assertEquals(50, JsonPath.<Integer>read(ok(await(before), 200), "$.settlement.amountMinor"));
                    assertFalse(first.isDone());
                    holder.commit();
                    assertEquals(TWO, revision(await(first), 200));
                    assertProblem(await(second), 409, "finance_settlement_version_conflict");
                }
                String current = ok(server.get(path, ALICE, alice), 200);
                assertEquals(TWO, JsonPath.read(current, "$.revision"));
                assertEquals(75, JsonPath.<Integer>read(current, "$.settlement.amountMinor"));
                assertEquals(50, JsonPath.<Integer>read(ok(server.get(path + "?maxRevision=" + ONE, ALICE, alice), 200), "$.settlement.amountMinor"));
                assertEquals(List.of(50, 75), FinanceTestFixture.settlementVersions(server.fixture(), group).stream()
                    .map(version -> version.amount().value()).toList());
                assertEquals(List.of(ALICE, BOB), FinanceTestFixture.changeRecords(server.fixture(), group).stream()
                    .map(row -> row.getActorId()).toList());
            }
        });
    }

    @Test
    void unrelatedKeysAndExpenseWritersShareOneRevisionSequenceWithoutFalseConflicts() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String evidence = server.acquire(ALICE, group);
            String first = create(server, group, evidence);
            String second = create(server, group, evidence);
            String base = settlements(group);
            UUID independentGroup = server.openGroup(ALICE, BOB);
            String independentEvidence = server.acquire(ALICE, independentGroup);
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                Future<HttpResponse<String>> expense = queue(server, workers, holder, 1, () -> server.send("POST", expenses(group), ALICE,
                    """
                    {"name":"Rent","totalAmountMinor":5,"splitStrategy":"equal","participantIds":["%s"]}""".formatted(ALICE), evidence));
                Future<HttpResponse<String>> a = queue(server, workers, holder, 2,
                    () -> server.send("PUT", base + "/" + first, ALICE, correction(60, ONE), evidence));
                // Another root is not serialized behind this group. Exercise it before queuing the
                // third waiter, so the isolated E2E pool (three connections) has room to execute it.
                await(workers.submit(() -> create(server, independentGroup, independentEvidence)));
                assertEquals(1, FinanceTestFixture.root(server.fixture(), independentGroup).orElseThrow().currentRevision().value());
                Future<HttpResponse<String>> b = queue(server, workers, holder, 3,
                    () -> server.send("DELETE", base + "/" + second + "?expectedRevision=" + TWO, ALICE, null, evidence));
                holder.commit();
                assertEquals("0000000000000003", revision(await(expense), 201));
                // From the third waiter on, PostgreSQL may grant the updated root out of queue order.
                assertEquals(Set.of("0000000000000004", "0000000000000005"),
                    Set.of(revision(await(a), 200), revision(await(b), 200)));
            }
            String journal = ok(server.get("/api/finance/v1/groups/" + group + "/history", ALICE, evidence), 200);
            assertEquals(List.of("settlement", "settlement", "expense", "settlement", "settlement"), JsonPath.read(journal, "$.items[*].subject"));
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), FinanceTestFixture.changeRecords(server.fixture(), group).stream()
                .map(row -> row.getRevision()).toList());
            assertEquals(5, FinanceTestFixture.root(server.fixture(), group).orElseThrow().currentRevision().value());
            assertTrue(FinanceTestFixture.settlementVersions(server.fixture(), group).stream()
                .filter(version -> version.key().toString().equals(second)).anyMatch(SettlementVersion::deleted));
        });
    }

    @Test
    void aWaitingMutationDecidesOnTheActorStateCommittedBeforeItsRootLock() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String alice = server.acquire(ALICE, group);
            String bob = server.acquire(BOB, group);
            String key = create(server, group, alice);
            String path = settlements(group) + "/" + key;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                Future<MembershipOutcome> leave = queue(server, workers, holder, 1,
                    () -> ProjectionDispatch.apply(server.fixture(), group, BOB, 2, MembershipState.REMOVED));
                Future<HttpResponse<String>> rejected = queue(server, workers, holder, 2,
                    () -> server.send("PUT", path, BOB, correction(75, ONE), bob));
                holder.commit();
                assertEquals(MembershipOutcome.SUPERSEDED, await(leave));
                assertProblem(await(rejected), 409, "finance_actor_inactive");
            }
            assertEquals(1, FinanceTestFixture.root(server.fixture(), group).orElseThrow().currentRevision().value());
            // Same retained inactive counterparty, but the active sender can still correct.
            assertEquals(TWO, revision(server.send("PUT", path, ALICE, correction(75, ONE), alice), 200));
        });
    }

    @Test
    void anUncommittedVersionAndJournalBecomeVisibleTogether() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String evidence = server.acquire(ALICE, group);
            String key = create(server, group, evidence);
            String base = settlements(group);
            String path = base + "/" + key;
            String journal = "/api/finance/v1/groups/" + group + "/history";
            // Construct a complete next revision in an independent fixture transaction,
            // deliberately holding the commit to inspect real HTTP snapshot visibility.
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                try (PreparedStatement advance = holder.prepareStatement(
                        "update finance.groups set current_revision = 2 where id = ?")) {
                    advance.setObject(1, group);
                    assertEquals(1, advance.executeUpdate());
                }
                FinanceTestFixture.seedSettlement(holder, new SettlementVersion(group, UUID.fromString(key),
                    new FinancialRevision(2), ALICE, BOB, new ExpenseAmount(75), false),
                    ChangeKind.UPDATE, BOB, FinanceTestFixture.SEEDED_AT);
                for (String route : List.of(base, path, journal, path + "/history")) {
                    String before = ok(await(workers.submit(() -> server.get(route, ALICE, evidence))), 200);
                    assertEquals(ONE, JsonPath.read(before, "$.revision"));
                }
                assertEquals(50, JsonPath.<Integer>read(ok(server.get(path, ALICE, evidence), 200), "$.settlement.amountMinor"));
                holder.commit();
            }
            for (String route : List.of(base, path, journal, path + "/history")) {
                assertEquals(TWO, JsonPath.read(ok(server.get(route, ALICE, evidence), 200), "$.revision"));
                assertEquals(ONE, JsonPath.read(ok(server.get(route + "?maxRevision=" + ONE, ALICE, evidence), 200), "$.revision"));
            }
            assertEquals(75, JsonPath.<Integer>read(ok(server.get(path, ALICE, evidence), 200), "$.settlement.amountMinor"));
            assertEquals(List.of(TWO, ONE), JsonPath.read(ok(server.get(journal, ALICE, evidence), 200), "$.items[*].revision"));
        });
    }

    private static <T> Future<T> queue(FinanceHttpFixture.Server server, ExecutorService workers, Connection holder,
            int position, Callable<T> operation) throws Exception {
        Future<T> result = workers.submit(operation);
        awaitLockWaiters(server.fixture(), holder, position, WAIT);
        return result;
    }

    private static String create(FinanceHttpFixture.Server server, UUID group, String evidence) throws Exception {
        return JsonPath.read(ok(server.send("POST", settlements(group), ALICE, """
            {"senderId":"%s","recipientId":"%s","amountMinor":50}""".formatted(ALICE, BOB), evidence), 201), "$.key");
    }

    private static String correction(int amount, String revision) {
        return "{\"amountMinor\":" + amount + ",\"expectedRevision\":\"" + revision + "\"}";
    }

    private static String ok(HttpResponse<String> response, int status) {
        assertEquals(status, response.statusCode(), response.body());
        return response.body();
    }

    private static String revision(HttpResponse<String> response, int status) {
        return JsonPath.read(ok(response, status), "$.revision");
    }
}
