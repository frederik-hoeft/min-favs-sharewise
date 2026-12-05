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
import java.math.BigInteger;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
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
 * T15). Writes are real Expense and Settlement creations, corrections and removals through their routes. A
 * server-wide statement log counts the Finance statements of each read, and a fixture transaction on
 * its own connection holds a group's root lock.
 */
@Tag("e2e")
class FinancialReadConsistencyE2E {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<UUID> MEMBERS = List.of(ALICE, BOB, CAROL);
    private static final int ENTITIES_PER_WRITER = 4;
    private static final int READERS = 4;
    private static final String FINANCE = "finance";
    private static final Pattern ROW_LOCK =
        Pattern.compile("\\bfor\\s+(no\\s+key\\s+update|update|key\\s+share|share)\\b");

    /**
     * A response observed by an independent reader or a writer: the caller, route, status and body,
     * whether the entity key had been acknowledged as created before dispatch, and the highest
     * revision acknowledged to any writer before it was sent.
     */
    private record Observation(UUID caller, FinanceReadRoute route, String path, String key, int status,
            String body, boolean acknowledged, long floor) {
    }

    /**
     * Independent readers sample multiple revisions of the list and balance routes during mixed monetary
     * writes with stable membership. Compare each successful
     * bounded projection in full with a later read at its resolved revision, and require it to include
     * the acknowledgment floor observed before dispatch. Writers also verify their own exact changes.
     * The bounded connection pool is shared by ordinary requests; no worker waits at a barrier while
     * holding a database connection.
     */
    @Test
    void concurrentReadersObserveOnlyCompleteCommittedSnapshots() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            Map<UUID, String> evidence = new HashMap<>();
            for (UUID member : MEMBERS) {
                evidence.put(member, server.acquire(member, group));
            }
            Map<String, List<String>> keys = Map.of("expense", new CopyOnWriteArrayList<>(),
                "settlement", new CopyOnWriteArrayList<>());
            AtomicLong acknowledgedRevision = new AtomicLong();
            AtomicBoolean writing = new AtomicBoolean(true);
            List<Observation> writerObservations = new ArrayList<>();
            List<Observation> readerObservations = new ArrayList<>();
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<List<Observation>>> readers = new ArrayList<>();
                for (int reader = 0; reader < READERS; reader++) {
                    UUID caller = MEMBERS.get(reader % MEMBERS.size());
                    readers.add(workers.submit(() -> read(server, group, caller, evidence.get(caller), keys,
                        acknowledgedRevision, writing)));
                }
                List<Future<List<Observation>>> writers = new ArrayList<>();
                for (UUID writer : MEMBERS) {
                    writers.add(workers.submit(() -> {
                        FinanceReadRoute list = writer.equals(CAROL) ? FinanceReadRoute.SETTLEMENTS : FinanceReadRoute.EXPENSES;
                        return write(server, group, writer, evidence.get(writer), list, keys.get(list.subject()),
                            acknowledgedRevision);
                    }));
                }
                try {
                    for (Future<List<Observation>> writer : writers) {
                        writerObservations.addAll(writer.get(2, TimeUnit.MINUTES));
                    }
                } finally {
                    writing.set(false);
                }
                for (Future<List<Observation>> reader : readers) {
                    readerObservations.addAll(reader.get(1, TimeUnit.MINUTES));
                }
            }

            long head = MEMBERS.size() * ENTITIES_PER_WRITER * 3L;
            assertEquals(head, FinanceTestFixture.root(server.fixture(), group).orElseThrow().currentRevision()
                .value());
            List<Observation> observations = new ArrayList<>(writerObservations);
            observations.addAll(readerObservations);
            // Keyed by caller and bounded path: the actor sets include the caller.
            Map<Map.Entry<UUID, String>, List<JsonNode>> byResolvedRead = new HashMap<>();
            for (Observation observation : observations) {
                if (observation.status() == 404) {
                    assertTrue(observation.route().entity(), observation.path());
                    assertFalse(observation.acknowledged() && observation.route().history(),
                        "the history of an acknowledged entity stays available: " + observation.path());
                    assertEquals(observation.route().notFoundCode(), JSON.readTree(observation.body()).get("code").asString());
                    continue;
                }
                assertEquals(200, observation.status(), observation.path() + ": " + observation.body());
                JsonNode body = JSON.readTree(observation.body());
                long revision = revision(body.get("revision"));
                assertTrue(revision >= observation.floor(), observation.path() + " at " + revision
                    + " misses the acknowledged revision " + observation.floor());
                assertConsistent(observation, body, revision);
                if (observation.route().bounded()) {
                    byResolvedRead.computeIfAbsent(Map.entry(observation.caller(), observation.path()
                        + "?maxRevision=" + body.get("revision").asString()), read -> new ArrayList<>()).add(body);
                }
            }
            // Writer self-reads establish read-after-write visibility, not independent reader overlap.
            Map<FinanceReadRoute, Set<Long>> readerRevisions = Map.of(FinanceReadRoute.EXPENSES, new HashSet<>(),
                FinanceReadRoute.SETTLEMENTS, new HashSet<>(), FinanceReadRoute.BALANCES, new HashSet<>());
            for (Observation observation : readerObservations) {
                Set<Long> revisions = readerRevisions.get(observation.route());
                if (revisions != null) {
                    revisions.add(revision(JSON.readTree(observation.body()).get("revision")));
                }
            }
            for (Map.Entry<FinanceReadRoute, Set<Long>> revisions : readerRevisions.entrySet()) {
                assertTrue(revisions.getValue().size() >= 3, "independent readers must overlap writes: " + revisions);
            }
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
            assertBalances(server, group, evidence, null, revision, 1000, 666, -333, -333);

            HttpResponse<String> corrected = server.send("PUT", expense, ALICE, input("Lunch", 1200, revision),
                evidence);
            assertEquals(200, corrected.statusCode(), corrected.body());
            revision = JSON.readTree(corrected.body()).get("revision").asString();
            assertReflected(server, evidence, group, key, revision, "update", "Lunch");
            assertBalances(server, group, evidence, null, revision, 1200, 800, -400, -400);

            HttpResponse<String> removed = server.send("DELETE", expense + "?expectedRevision=" + revision, ALICE,
                null, evidence);
            assertEquals(200, removed.statusCode(), removed.body());
            revision = JSON.readTree(removed.body()).get("revision").asString();
            assertEquals(List.of(), keys(JSON.readTree(ok(server.get(expenses(group), ALICE, evidence))).get("items")));
            assertProblem(server.get(expense, ALICE, evidence), 404, "finance_expense_not_found");
            assertBalances(server, group, evidence, null, revision, 0, 0, 0, 0);
            for (String path : List.of(journal, expense + "/history")) {
                JsonNode view = JSON.readTree(ok(server.get(path, ALICE, evidence)));
                assertEquals(revision, view.get("revision").asString(), path);
                assertEquals(List.of("delete", "update", "create"), kinds(view), path);
                assertEquals(revision, view.get("items").get(0).get("revision").asString(), path);
            }
        });
    }

    @Test
    void mixedWritesChangeBalancesAtEveryAcknowledgedAndHistoricalRevision() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB, CAROL);
            String evidence = server.acquire(ALICE, group);
            String settlementPath = FinanceReadRoute.SETTLEMENTS.path(group, null);
            String zero = "0000000000000000";
            assertBalances(server, group, evidence, null, zero, 0, 0, 0, 0);
            HttpResponse<String> expense = server.send("POST", expenses(group), ALICE, input("Dinner", 12000, null), evidence);
            assertEquals(201, expense.statusCode(), expense.body());
            String r1 = JSON.readTree(expense.body()).get("revision").asString();
            assertBalances(server, group, evidence, null, r1, 12000, 8000, -4000, -4000);
            HttpResponse<String> settlement = server.send("POST", settlementPath, ALICE, """
                {"senderId":"%s","recipientId":"%s","amountMinor":3000}""".formatted(BOB, ALICE), evidence);
            assertEquals(201, settlement.statusCode(), settlement.body());
            JsonNode created = JSON.readTree(settlement.body());
            String r2 = created.get("revision").asString();
            String entity = settlementPath + "/" + created.get("key").asString();
            assertBalances(server, group, evidence, null, r2, 12000, 5000, -1000, -4000);
            HttpResponse<String> correction = server.send("PUT", entity, ALICE, """
                {"amountMinor":5000,"expectedRevision":"%s"}""".formatted(r2), evidence);
            assertEquals(200, correction.statusCode(), correction.body());
            String r3 = JSON.readTree(correction.body()).get("revision").asString();
            assertBalances(server, group, evidence, null, r3, 12000, 3000, 1000, -4000);
            HttpResponse<String> removal = server.send("DELETE", entity + "?expectedRevision=" + r3, ALICE, null, evidence);
            assertEquals(200, removal.statusCode(), removal.body());
            String r4 = JSON.readTree(removal.body()).get("revision").asString();
            assertBalances(server, group, evidence, null, r4, 12000, 8000, -4000, -4000);
            assertBalances(server, group, evidence, zero, zero, 0, 0, 0, 0);
            assertBalances(server, group, evidence, r1, r1, 12000, 8000, -4000, -4000);
            assertBalances(server, group, evidence, r2, r2, 12000, 5000, -1000, -4000);
            assertBalances(server, group, evidence, r3, r3, 12000, 3000, 1000, -4000);
        });
    }

    private static void assertBalances(FinanceHttpFixture.Server server, UUID group, String evidence, String bound,
            String revision, long total, long alice, long bob, long carol) throws Exception {
        String path = FinanceReadRoute.BALANCES.path(group, null) + (bound == null ? "" : "?maxRevision=" + bound);
        JsonNode body = JSON.readTree(ok(server.get(path, ALICE, evidence)));
        assertEquals(group.toString(), body.get("groupId").asString());
        assertEquals(revision, body.get("revision").asString());
        assertEquals("open", body.get("state").asString());
        assertBalanceInvariants(body, path);
        assertEquals(BigInteger.valueOf(total), exactMoney(body.get("totalExpenses")));
        Map<String, BigInteger> actual = new HashMap<>();
        for (JsonNode item : body.get("items")) {
            actual.put(item.get("userId").asString(), exactMoney(item.get("balance")));
        }
        assertEquals(Map.of(ALICE.toString(), BigInteger.valueOf(alice), BOB.toString(), BigInteger.valueOf(bob),
            CAROL.toString(), BigInteger.valueOf(carol)), actual);
        assertEquals(BigInteger.valueOf(Math.max(alice, 0) + Math.max(bob, 0) + Math.max(carol, 0)),
            exactMoney(body.get("remaining")));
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
            for (String path : expenseRoutes().stream().map(route -> route.path(group, keys.getFirst())).toList()) {
                reads.put(path, 200);
                evidenceFor.put(path, evidence);
            }
            for (UUID notReady : List.of(provisioning, withoutRoot)) {
                String notReadyEvidence = server.acquire(ALICE, notReady);
                for (String path : expenseRoutes().stream().map(route -> route.path(notReady, unknown)).toList()) {
                    reads.put(path + "?maxRevision=0000000000000009", 409);
                    evidenceFor.put(path + "?maxRevision=0000000000000009", notReadyEvidence);
                }
            }
            for (String path : expenseRoutes().stream().filter(FinanceReadRoute::bounded)
                    .map(route -> route.path(group, keys.getFirst())).toList()) {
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

                for (String path : expenseRoutes().stream().map(route -> route.path(group, key)).toList()) {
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

    /** Creates, corrects and removes one subject, checking each acknowledgment independently. */
    private static List<Observation> write(FinanceHttpFixture.Server server, UUID group, UUID writer, String evidence,
            FinanceReadRoute list, List<String> keys, AtomicLong acknowledgedRevision) throws Exception {
        boolean settlement = list == FinanceReadRoute.SETTLEMENTS;
        List<Observation> observed = new ArrayList<>();
        for (int entity = 0; entity < ENTITIES_PER_WRITER; entity++) {
            int initialAmount = 1000 + entity;
            int correctedAmount = 2000 + entity;
            String create = settlement ? """
                {"senderId":"%s","recipientId":"%s","amountMinor":%d}""".formatted(ALICE, writer, initialAmount)
                : input("Dinner " + entity, initialAmount, null);
            HttpResponse<String> created = server.send("POST", list.path(group, null), writer, create, evidence);
            assertEquals(201, created.statusCode(), created.body());
            String key = JSON.readTree(created.body()).get("key").asString();
            String revision = JSON.readTree(created.body()).get("revision").asString();
            acknowledgedRevision.accumulateAndGet(revision(revision), Math::max);
            keys.add(key);
            String path = list.path(group, null) + "/" + key;
            assertOwnChangeVisible(server, group, list, key, writer, evidence, revision, "create", initialAmount,
                acknowledgedRevision, observed);

            String correction = settlement ? """
                {"amountMinor":%d,"expectedRevision":"%s"}""".formatted(correctedAmount, revision)
                : input("Lunch " + entity, correctedAmount, revision);
            HttpResponse<String> corrected = server.send("PUT", path, writer, correction, evidence);
            assertEquals(200, corrected.statusCode(), corrected.body());
            revision = JSON.readTree(corrected.body()).get("revision").asString();
            acknowledgedRevision.accumulateAndGet(revision(revision), Math::max);
            assertOwnChangeVisible(server, group, list, key, writer, evidence, revision, "update", correctedAmount,
                acknowledgedRevision, observed);

            HttpResponse<String> removed = server.send("DELETE", path + "?expectedRevision=" + revision, writer, null,
                evidence);
            assertEquals(200, removed.statusCode(), removed.body());
            revision = JSON.readTree(removed.body()).get("revision").asString();
            acknowledgedRevision.accumulateAndGet(revision(revision), Math::max);
            assertOwnChangeVisible(server, group, list, key, writer, evidence, revision, "delete", correctedAmount,
                acknowledgedRevision, observed);
        }
        return observed;
    }

    /** Only this writer changes the key, so its newest entry must describe its acknowledged change. */
    private static void assertOwnChangeVisible(FinanceHttpFixture.Server server, UUID group, FinanceReadRoute list,
            String key, UUID writer, String evidence, String revision, String kind, int amount,
            AtomicLong acknowledgedRevision, List<Observation> observed) throws Exception {
        boolean settlement = list == FinanceReadRoute.SETTLEMENTS;
        String subject = list.subject();
        FinanceReadRoute historyRoute = settlement ? FinanceReadRoute.SETTLEMENT_HISTORY : FinanceReadRoute.EXPENSE_HISTORY;
        FinanceReadRoute detailRoute = settlement ? FinanceReadRoute.SETTLEMENT : FinanceReadRoute.EXPENSE;
        HttpResponse<String> history = observe(server, group, historyRoute, key, writer, evidence, true,
            acknowledgedRevision, observed);
        observe(server, group, FinanceReadRoute.BALANCES, null, writer, evidence, false,
            acknowledgedRevision, observed);
        JsonNode newest = JSON.readTree(ok(history)).get("items").get(0);
        assertEquals(List.of(revision, kind, writer.toString(), subject), List.of(newest.get("revision").asString(),
            newest.get("kind").asString(), newest.get("actorId").asString(), newest.get("subject").asString()));
        JsonNode payload = newest.get(subject);
        assertEquals(key, payload.get("key").asString());
        String amountField = subject.equals("settlement") ? "amountMinor" : "totalAmountMinor";
        assertEquals(amount, payload.get(amountField).asInt());
        if (subject.equals("settlement")) {
            assertEquals(ALICE.toString(), payload.get("senderId").asString());
            assertEquals(writer.toString(), payload.get("recipientId").asString());
        }
        HttpResponse<String> detail = observe(server, group, detailRoute, key, writer, evidence, true,
            acknowledgedRevision, observed);
        if (kind.equals("delete")) {
            assertProblem(detail, 404, "finance_" + subject + "_not_found");
        } else {
            JsonNode entity = JSON.readTree(ok(detail)).get(subject);
            JsonNode change = entity.get("change");
            for (String field : List.of("revision", "actorId", "createdAt")) {
                assertEquals(newest.get(field), change.get(field));
            }
            for (String field : List.of("key", amountField)) {
                assertEquals(payload.get(field), entity.get(field));
            }
            if (subject.equals("settlement")) {
                assertEquals(payload.get("senderId"), entity.get("senderId"));
                assertEquals(payload.get("recipientId"), entity.get("recipientId"));
            }
        }
    }

    /** Read all routes with independent acknowledged keys for each subject. */
    private static List<Observation> read(FinanceHttpFixture.Server server, UUID group, UUID caller, String evidence,
            Map<String, List<String>> keys, AtomicLong acknowledgedRevision, AtomicBoolean writing) throws Exception {
        List<Observation> observed = new ArrayList<>();
        do {
            for (FinanceReadRoute route : FinanceReadRoute.values()) {
                List<String> candidates = route.entity() ? keys.get(route.subject()) : List.of();
                boolean acknowledged = !candidates.isEmpty();
                String key = acknowledged ? candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()))
                    : UUID.randomUUID().toString();
                String path = route.path(group, key);
                HttpResponse<String> response = observe(server, group, route, key, caller, evidence, acknowledged,
                    acknowledgedRevision, observed);
                if (acknowledged && response.statusCode() == 404 && !route.history()) {
                    JsonNode history = JSON.readTree(ok(server.get(path + "/history", caller, evidence)));
                    assertEquals("delete", kinds(history).getFirst(), "a live entity was not found: " + path);
                }
            }
        } while (writing.get());
        return observed;
    }

    /** Capture the acknowledgment floor immediately before the request, including writer self-reads. */
    private static HttpResponse<String> observe(FinanceHttpFixture.Server server, UUID group, FinanceReadRoute route,
            String key, UUID caller, String evidence, boolean acknowledged, AtomicLong acknowledgedRevision,
            List<Observation> observed) throws Exception {
        String path = route.path(group, key);
        long floor = acknowledgedRevision.get();
        HttpResponse<String> response = server.get(path, caller, evidence);
        observed.add(new Observation(caller, route, path, key, response.statusCode(), response.body(), acknowledged,
            floor));
        return response;
    }

    /** Invariants checked before the full historical-response comparison. */
    private static void assertConsistent(Observation observation, JsonNode body, long revision) {
        FinanceReadRoute route = observation.route();
        String path = observation.path();
        if (route == FinanceReadRoute.ACTORS) {
            return;
        }
        JsonNode items = body.get("items");
        if (route == FinanceReadRoute.BALANCES) {
            assertBalanceInvariants(body, path);
        } else if (route.list()) {
            long previous = Long.MAX_VALUE;
            for (JsonNode item : items) {
                long changed = revision(item.get("change").get("revision"));
                assertTrue(changed <= revision && changed < previous, path + ": " + body);
                previous = changed;
            }
        } else if (route.history()) {
            List<Long> revisions = new ArrayList<>();
            for (JsonNode item : items) {
                revisions.add(revision(item.get("revision")));
            }
            for (int index = 1; index < revisions.size(); index++) {
                assertTrue(revisions.get(index) < revisions.get(index - 1), path + ": " + body);
            }
            assertTrue(revisions.isEmpty() || revisions.getFirst() <= revision, path + ": " + body);
            if (route.entity()) {
                assertFalse(revisions.isEmpty(), path);
                for (JsonNode item : items) {
                    assertEquals(route.subject(), item.get("subject").asString(), path);
                    assertEquals(observation.key(), item.get(route.subject()).get("key").asString(), path);
                }
            } else {
                assertEquals(revision, revisions.size(), path + ": " + body);
            }
        } else {
            JsonNode entity = body.get(route.subject());
            assertEquals(observation.key(), entity.get("key").asString(), path);
            assertTrue(revision(entity.get("change").get("revision")) <= revision, path + ": " + body);
            if (route == FinanceReadRoute.EXPENSE) {
                long shares = 0;
                for (JsonNode allocation : entity.get("allocations")) {
                    shares += allocation.get("amountMinor").asLong();
                }
                assertEquals(entity.get("totalAmountMinor").asLong(), shares, path + ": " + body);
                assertEquals(entity.get("participantCount").asInt(), entity.get("allocations").size(), path);
            } else {
                assertTrue(entity.get("amountMinor").asInt() > 0, path + ": " + body);
                assertFalse(entity.get("senderId").equals(entity.get("recipientId")), path + ": " + body);
            }
        }
    }

    private static void assertBalanceInvariants(JsonNode body, String path) {
        BigInteger sum = BigInteger.ZERO;
        BigInteger positive = BigInteger.ZERO;
        Set<String> actors = new HashSet<>();
        for (JsonNode item : body.get("items")) {
            assertTrue(actors.add(item.get("userId").asString()), path);
            assertEquals("active", item.get("status").asString(), path);
            BigInteger amount = exactMoney(item.get("balance"));
            sum = sum.add(amount);
            positive = positive.add(amount.max(BigInteger.ZERO));
        }
        assertEquals(Set.copyOf(MEMBERS.stream().map(UUID::toString).toList()), actors, path);
        assertEquals(BigInteger.ZERO, sum, path);
        assertEquals(positive, exactMoney(body.get("remaining")), path);
        assertTrue(exactMoney(body.get("totalExpenses")).signum() >= 0, path);
    }

    private static BigInteger exactMoney(JsonNode money) {
        JsonNode value = money.get("amountMinor");
        assertTrue(value.isString(), money.toString());
        String text = value.asString();
        BigInteger integer = new BigInteger(text);
        assertEquals(integer.toString(), text);
        return integer;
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

    private static List<FinanceReadRoute> expenseRoutes() {
        return Arrays.stream(FinanceReadRoute.values()).filter(route -> !"settlement".equals(route.subject())).toList();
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
