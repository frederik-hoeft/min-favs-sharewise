package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.CAROL;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.expenses;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.WAIT;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consistency of the read routes against committed writes over real HTTP and PostgreSQL (QRY-T13 to
 * T15). Writes are the real P4.2 creations, corrections and removals through their routes. A
 * server-wide statement log counts the Finance statements of each read, and a fixture transaction on
 * its own connection holds a group's root lock.
 */
@Tag("e2e")
class FinancialReadConsistencyE2E {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<UUID> MEMBERS = List.of(ALICE, BOB, CAROL);
    private static final int EXPENSES_PER_WRITER = 4;
    private static final int READERS = 4;
    private static final String FINANCE = "finance";
    private static final Pattern ROW_LOCK =
        Pattern.compile("\\bfor\\s+(no\\s+key\\s+update|update|key\\s+share|share)\\b");

    /**
     * A response observed by a reader: the caller, its route, status and body, whether the route's
     * expense key had been acknowledged as created before the request was sent, and the highest
     * revision acknowledged to any writer before it was sent.
     */
    private record Observation(UUID caller, String path, int status, String body, boolean acknowledged,
            long floor) {
    }

    /**
     * Readers of all five routes run while three writers create, correct and remove expenses in the
     * same group (T13). Every observed response is internally consistent, and equals the response at
     * its own snapshot revision read after the writers stopped: a projection taken from a later
     * snapshot than its revision differs from that re-read. Only the detail and the Expense history of
     * a key not yet acknowledged, and the detail of a removed expense, may be not found: the history of
     * an acknowledged key stays available, even after its removal (QRY-J05, R05), and a reader confirms
     * each not-found detail of an acknowledged key by the removal in its history (QRY-E03). Each writer
     * also reads its own expense after each acknowledgment, and every successful read of all five routes
     * reports at least the highest revision acknowledged before it was sent (read-after-write under
     * concurrent commits, QRY-R05).
     */
    @Test
    void concurrentReadersObserveOnlyCompleteCommittedSnapshots() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            Map<UUID, String> evidence = new HashMap<>();
            for (UUID member : MEMBERS) {
                evidence.put(member, server.acquire(member, group));
            }
            List<String> keys = new CopyOnWriteArrayList<>();
            AtomicLong acknowledgedRevision = new AtomicLong();
            AtomicBoolean writing = new AtomicBoolean(true);
            List<Observation> observations = new ArrayList<>();
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<List<Observation>>> readers = new ArrayList<>();
                for (int reader = 0; reader < READERS; reader++) {
                    UUID caller = MEMBERS.get(reader % MEMBERS.size());
                    readers.add(workers.submit(() -> read(server, group, caller, evidence.get(caller), keys,
                        acknowledgedRevision, writing)));
                }
                List<Future<?>> writers = new ArrayList<>();
                for (UUID writer : MEMBERS) {
                    writers.add(workers.submit(() -> {
                        write(server, group, writer, evidence.get(writer), keys, acknowledgedRevision);
                        return null;
                    }));
                }
                try {
                    for (Future<?> writer : writers) {
                        writer.get(2, TimeUnit.MINUTES);
                    }
                } finally {
                    writing.set(false);
                }
                for (Future<List<Observation>> reader : readers) {
                    observations.addAll(reader.get(1, TimeUnit.MINUTES));
                }
            }

            long head = MEMBERS.size() * EXPENSES_PER_WRITER * 3L;
            assertEquals(head, FinanceTestFixture.root(server.fixture(), group).orElseThrow().currentRevision()
                .value());
            Set<Long> listRevisions = new HashSet<>();
            // Keyed by caller and bounded path: the actor sets include the caller.
            Map<Map.Entry<UUID, String>, List<JsonNode>> byResolvedRead = new HashMap<>();
            for (Observation observation : observations) {
                if (observation.status() == 404) {
                    assertTrue(observation.path().contains("/expenses/"), observation.path());
                    assertFalse(observation.acknowledged() && observation.path().endsWith("/history"),
                        "the history of an acknowledged expense stays available: " + observation.path());
                    assertEquals("finance_expense_not_found", JSON.readTree(observation.body()).get("code").asString());
                    continue;
                }
                assertEquals(200, observation.status(), observation.path() + ": " + observation.body());
                JsonNode body = JSON.readTree(observation.body());
                long revision = revision(body.get("revision"));
                assertTrue(revision >= observation.floor(), observation.path() + " at " + revision
                    + " misses the acknowledged revision " + observation.floor());
                assertConsistent(observation.path(), body, revision);
                if (observation.path().endsWith("/expenses")) {
                    listRevisions.add(revision);
                }
                if (!observation.path().endsWith("/actors")) {
                    byResolvedRead.computeIfAbsent(Map.entry(observation.caller(), observation.path()
                        + "?maxRevision=" + body.get("revision").asString()), read -> new ArrayList<>()).add(body);
                }
            }
            assertTrue(listRevisions.size() >= 3, "readers must overlap the writes: " + listRevisions);
            for (Map.Entry<Map.Entry<UUID, String>, List<JsonNode>> read : byResolvedRead.entrySet()) {
                UUID caller = read.getKey().getKey();
                String path = read.getKey().getValue();
                JsonNode settled = JSON.readTree(ok(server.get(path, caller, evidence.get(caller))));
                for (JsonNode observed : read.getValue()) {
                    assertEquals(settled, observed, path);
                }
            }
        });
    }

    /** After each acknowledged change, the next unbounded read of every route reflects it (T14). */
    @Test
    void everyAcknowledgedChangeIsVisibleToTheNextRead() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            String evidence = server.acquire(ALICE, group);
            String journal = "/api/finance/v1/groups/" + group + "/history";

            HttpResponse<String> created = server.send("POST", expenses(group), ALICE, input("Dinner", 1000, null),
                evidence);
            assertEquals(201, created.statusCode(), created.body());
            JsonNode acknowledged = JSON.readTree(created.body());
            String key = acknowledged.get("key").asString();
            String expense = expenses(group) + "/" + key;
            String revision = acknowledged.get("revision").asString();
            assertReflected(server, evidence, group, key, revision, "create", "Dinner");

            HttpResponse<String> corrected = server.send("PUT", expense, ALICE, input("Lunch", 1200, revision),
                evidence);
            assertEquals(200, corrected.statusCode(), corrected.body());
            revision = JSON.readTree(corrected.body()).get("revision").asString();
            assertReflected(server, evidence, group, key, revision, "update", "Lunch");

            HttpResponse<String> removed = server.send("DELETE", expense + "?expectedRevision=" + revision, ALICE,
                null, evidence);
            assertEquals(200, removed.statusCode(), removed.body());
            revision = JSON.readTree(removed.body()).get("revision").asString();
            assertEquals(List.of(), keys(JSON.readTree(ok(server.get(expenses(group), ALICE, evidence))).get("items")));
            assertProblem(server.get(expense, ALICE, evidence), 404, "finance_expense_not_found");
            for (String path : List.of(journal, expense + "/history")) {
                JsonNode view = JSON.readTree(ok(server.get(path, ALICE, evidence)));
                assertEquals(revision, view.get("revision").asString(), path);
                assertEquals(List.of("delete", "update", "create"), kinds(view), path);
                assertEquals(revision, view.get("items").get(0).get("revision").asString(), path);
            }
        });
    }

    /**
     * Each route executes exactly one Finance statement, without a row lock, on success, for a group
     * that is not ready, for a bound above the head and for an expense that is not found (T15).
     */
    @Test
    void everyReadExecutesExactlyOneFinanceStatementWithoutARowLock() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            String evidence = server.acquire(ALICE, group);
            List<String> keys = new ArrayList<>();
            for (int expense = 0; expense < 3; expense++) {
                keys.add(JSON.readTree(server.send("POST", expenses(group), ALICE, input("Taxi " + expense,
                    10 + expense, null), evidence).body()).get("key").asString());
            }
            UUID provisioning = GroupTestFixture.seedGroup(server.fixture(), "Provisioning", ALICE);
            FinanceTestFixture.seedRoot(server.fixture(), provisioning, FinancialGroupState.PROVISIONING, 0);
            UUID withoutRoot = GroupTestFixture.seedGroup(server.fixture(), "Without root", ALICE);
            String unknown = UUID.randomUUID().toString();

            Map<String, Integer> reads = new LinkedHashMap<>();
            Map<String, String> evidenceFor = new HashMap<>();
            for (String path : routes(group, keys.getFirst())) {
                reads.put(path, 200);
                evidenceFor.put(path, evidence);
            }
            for (UUID notReady : List.of(provisioning, withoutRoot)) {
                String notReadyEvidence = server.acquire(ALICE, notReady);
                for (String path : routes(notReady, unknown)) {
                    reads.put(path + "?maxRevision=0000000000000009", 409);
                    evidenceFor.put(path + "?maxRevision=0000000000000009", notReadyEvidence);
                }
            }
            for (String path : routes(group, keys.getFirst()).subList(0, 4)) {
                reads.put(path + "?maxRevision=0000000000000004", 400);
                evidenceFor.put(path + "?maxRevision=0000000000000004", evidence);
            }
            for (String path : List.of(expenses(group) + "/" + unknown, expenses(group) + "/" + unknown + "/history",
                    expenses(group) + "/" + keys.getLast() + "?maxRevision=0000000000000002")) {
                reads.put(path, 404);
                evidenceFor.put(path, evidence);
            }

            for (Map.Entry<String, Integer> read : reads.entrySet()) {
                server.statements().clear();
                HttpResponse<String> response = server.get(read.getKey(), ALICE, evidenceFor.get(read.getKey()));
                assertEquals(read.getValue(), response.statusCode(), read.getKey() + ": " + response.body());
                List<String> statements = server.statements().statementsOn(FINANCE);
                assertEquals(1, statements.size(), read.getKey() + ": " + statements);
                assertFalse(ROW_LOCK.matcher(statements.getFirst()).find(), statements.getFirst());
            }
        });
    }

    /**
     * Reads of every route complete while a fixture transaction holds the group's root lock, and a
     * correction queued behind that lock is still the only waiter afterwards (T15). The reads see the
     * state before the queued correction; it commits once the lock is released.
     */
    @Test
    void readsCompleteWhileAnotherTransactionHoldsTheRootLock() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            String evidence = server.acquire(ALICE, group);
            HttpResponse<String> created = server.send("POST", expenses(group), ALICE, input("Dinner", 1000, null),
                evidence);
            String key = JSON.readTree(created.body()).get("key").asString();
            String expense = expenses(group) + "/" + key;

            HttpResponse<String> corrected;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(server.fixture(), group)) {
                Future<HttpResponse<String>> correction = workers.submit(() -> server.send("PUT", expense, ALICE,
                    input("Lunch", 1200, "0000000000000001"), evidence));
                awaitLockWaiters(server.fixture(), holder, 1, WAIT);

                for (String path : routes(group, key)) {
                    Future<HttpResponse<String>> read = workers.submit(() -> server.get(path, ALICE, evidence));
                    JsonNode body = JSON.readTree(ok(await(read)));
                    assertEquals("0000000000000001", body.get("revision").asString(), path);
                }
                awaitLockWaiters(server.fixture(), holder, 1, WAIT);
                assertFalse(correction.isDone(), "the correction must still wait for the root lock");

                holder.commit();
                corrected = await(correction);
            }
            assertEquals(200, corrected.statusCode(), corrected.body());
            assertEquals("0000000000000002", JSON.readTree(ok(server.get(expense, ALICE, evidence)))
                .get("revision").asString());
        });
    }

    /**
     * Creates, corrects and removes expenses, reading its own expense after each acknowledgment. Each
     * acknowledged revision raises the shared highest acknowledged revision.
     */
    private static void write(FinanceHttpFixture.Server server, UUID group, UUID writer, String evidence,
            List<String> keys, AtomicLong acknowledgedRevision) throws Exception {
        for (int expense = 0; expense < EXPENSES_PER_WRITER; expense++) {
            HttpResponse<String> created = server.send("POST", expenses(group), writer,
                input("Dinner " + expense, 1000 + expense, null), evidence);
            assertEquals(201, created.statusCode(), created.body());
            String key = JSON.readTree(created.body()).get("key").asString();
            String revision = JSON.readTree(created.body()).get("revision").asString();
            acknowledgedRevision.accumulateAndGet(revision(revision), Math::max);
            keys.add(key);
            assertOwnChangeVisible(server, group, writer, evidence, key, revision, "create");

            String path = expenses(group) + "/" + key;
            HttpResponse<String> corrected = server.send("PUT", path, writer,
                input("Lunch " + expense, 2000 + expense, revision), evidence);
            assertEquals(200, corrected.statusCode(), corrected.body());
            revision = JSON.readTree(corrected.body()).get("revision").asString();
            acknowledgedRevision.accumulateAndGet(revision(revision), Math::max);
            assertOwnChangeVisible(server, group, writer, evidence, key, revision, "update");

            HttpResponse<String> removed = server.send("DELETE", path + "?expectedRevision=" + revision, writer, null,
                evidence);
            assertEquals(200, removed.statusCode(), removed.body());
            revision = JSON.readTree(removed.body()).get("revision").asString();
            acknowledgedRevision.accumulateAndGet(revision(revision), Math::max);
            assertOwnChangeVisible(server, group, writer, evidence, key, revision, "delete");
        }
    }

    /**
     * Only this writer changes the key, so its newest history entry, and its detail unless removed,
     * is the acknowledged change, whatever the other writers commit meanwhile.
     */
    private static void assertOwnChangeVisible(FinanceHttpFixture.Server server, UUID group, UUID writer,
            String evidence, String key, String revision, String kind) throws Exception {
        String path = expenses(group) + "/" + key;
        JsonNode newest = JSON.readTree(ok(server.get(path + "/history", writer, evidence))).get("items").get(0);
        assertEquals(List.of(revision, kind, writer.toString()), List.of(newest.get("revision").asString(),
            newest.get("kind").asString(), newest.get("actorId").asString()));
        HttpResponse<String> detail = server.get(path, writer, evidence);
        if (kind.equals("delete")) {
            assertProblem(detail, 404, "finance_expense_not_found");
        } else {
            assertEquals(revision, JSON.readTree(ok(detail)).get("expense").get("change").get("revision").asString());
        }
    }

    /**
     * Reads every route in turn, until the writers stop. The detail and Expense history are those of an
     * acknowledged key, or of an unknown key before the first acknowledgment. A not-found detail of an
     * acknowledged key must be justified by its removal. Each request records the highest acknowledged
     * revision read immediately before it is sent; a later acknowledgment only makes the floor lower
     * than necessary, never higher.
     */
    private static List<Observation> read(FinanceHttpFixture.Server server, UUID group, UUID caller, String evidence,
            List<String> keys, AtomicLong acknowledgedRevision, AtomicBoolean writing) throws Exception {
        List<Observation> observed = new ArrayList<>();
        do {
            boolean acknowledged = !keys.isEmpty();
            String key = acknowledged ? keys.get(ThreadLocalRandom.current().nextInt(keys.size()))
                : UUID.randomUUID().toString();
            for (String path : routes(group, key)) {
                long floor = acknowledgedRevision.get();
                HttpResponse<String> response = server.get(path, caller, evidence);
                observed.add(new Observation(caller, path, response.statusCode(), response.body(), acknowledged,
                    floor));
                if (acknowledged && response.statusCode() == 404 && path.endsWith(key)) {
                    assertRemoved(server, path, caller, evidence);
                }
            }
        } while (writing.get());
        return observed;
    }

    /**
     * The expense of a not-found detail was removed. The Expense history is read after the detail's
     * response, so its snapshot contains every commit the detail's did (QRY-R05). A removal is final, so
     * a newest entry other than `delete` means the expense was live when the detail was not found.
     */
    private static void assertRemoved(FinanceHttpFixture.Server server, String detail, UUID caller,
            String evidence) throws Exception {
        JsonNode history = JSON.readTree(ok(server.get(detail + "/history", caller, evidence)));
        assertEquals("delete", kinds(history).getFirst(), "a live expense was not found: " + detail + ": " + history);
    }

    /** The response's own invariants, which a projection from another snapshot than its revision may break. */
    private static void assertConsistent(String path, JsonNode body, long revision) {
        if (path.endsWith("/actors")) {
            return;
        }
        JsonNode items = body.get("items");
        if (path.endsWith("/expenses")) {
            long previous = Long.MAX_VALUE;
            for (JsonNode item : items) {
                long changed = revision(item.get("change").get("revision"));
                assertTrue(changed <= revision && changed < previous, path + ": " + body);
                previous = changed;
            }
        } else if (path.endsWith("/history")) {
            List<Long> revisions = new ArrayList<>();
            for (JsonNode item : items) {
                revisions.add(revision(item.get("revision")));
            }
            for (int index = 1; index < revisions.size(); index++) {
                assertTrue(revisions.get(index) < revisions.get(index - 1), path + ": " + body);
            }
            assertTrue(revisions.isEmpty() || revisions.getFirst() <= revision, path + ": " + body);
            if (path.contains("/expenses/")) {
                assertFalse(revisions.isEmpty(), path);
                String key = path.substring(path.indexOf("/expenses/") + 10, path.lastIndexOf("/history"));
                for (JsonNode item : items) {
                    assertEquals(key, item.get("expense").get("key").asString(), path);
                }
            } else {
                // The complete journal: exactly one entry per revision from the snapshot down to one.
                assertEquals(revision, revisions.size(), path + ": " + body);
            }
        } else {
            JsonNode expense = body.get("expense");
            assertTrue(revision(expense.get("change").get("revision")) <= revision, path + ": " + body);
            long shares = 0;
            for (JsonNode allocation : expense.get("allocations")) {
                shares += allocation.get("amountMinor").asLong();
            }
            assertEquals(expense.get("totalAmountMinor").asLong(), shares, path + ": " + body);
            assertEquals(expense.get("participantCount").asInt(), expense.get("allocations").size(), path);
        }
    }

    private static void assertReflected(FinanceHttpFixture.Server server, String evidence, UUID group, String key,
            String revision, String kind, String name) throws Exception {
        JsonNode list = JSON.readTree(ok(server.get(expenses(group), ALICE, evidence)));
        assertEquals(List.of(key), keys(list.get("items")));
        assertEquals(revision, list.get("items").get(0).get("change").get("revision").asString());
        JsonNode detail = JSON.readTree(ok(server.get(expenses(group) + "/" + key, ALICE, evidence)));
        assertEquals(List.of(revision, name), List.of(detail.get("expense").get("change").get("revision").asString(),
            detail.get("expense").get("name").asString()));
        for (String path : List.of("/api/finance/v1/groups/" + group + "/history",
                expenses(group) + "/" + key + "/history")) {
            JsonNode newest = JSON.readTree(ok(server.get(path, ALICE, evidence))).get("items").get(0);
            assertEquals(List.of(revision, kind, name), List.of(newest.get("revision").asString(),
                newest.get("kind").asString(), newest.get("expense").get("name").asString()), path);
        }
    }

    private static List<String> routes(UUID group, String key) {
        String base = "/api/finance/v1/groups/" + group;
        return List.of(base + "/expenses", base + "/expenses/" + key, base + "/expenses/" + key + "/history",
            base + "/history", base + "/actors");
    }

    /** An equal split among the three members; with an expected revision, a correction. */
    private static String input(String name, int total, String expectedRevision) {
        String expected = expectedRevision == null ? "" : "\"expectedRevision\":\"" + expectedRevision + "\",";
        return """
            {%s"name":"%s","totalAmountMinor":%d,"splitStrategy":"equal","participantIds":["%s","%s","%s"]}"""
            .formatted(expected, name, total, ALICE, BOB, CAROL);
    }

    private static String ok(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private static long revision(JsonNode token) {
        return revision(token.asString());
    }

    private static long revision(String token) {
        return Long.parseLong(token, 16);
    }

    private static List<String> keys(JsonNode items) {
        List<String> keys = new ArrayList<>();
        for (JsonNode item : items) {
            keys.add(item.get("key").asString());
        }
        return keys;
    }

    private static List<String> kinds(JsonNode view) {
        List<String> kinds = new ArrayList<>();
        for (JsonNode item : view.get("items")) {
            kinds.add(item.get("kind").asString());
        }
        return kinds;
    }
}
