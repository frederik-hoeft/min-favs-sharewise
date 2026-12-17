package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.BalancePosition;
import de.hsh.favs.sharewise.finance.internal.query.BalanceReader;
import de.hsh.favs.sharewise.finance.internal.query.Balances;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseReader;
import de.hsh.favs.sharewise.finance.internal.query.FinancialActorReader;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.GroupJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.JournalReader;
import de.hsh.favs.sharewise.finance.internal.query.SettlementReader;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.shared.infra.health.ReadinessIndicator;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestConfiguration;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Arrays;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Finance read routes through the production servlet stack, API security chain, bearer ingress and
 * JSON mapper (QRY-T02 and T16 at route level, the HTTP part of T09). Finance state lives in recording
 * stores and membership evidence comes from the test fixture; PostgreSQL and the real attestation
 * protocol are covered by {@code FinancialReadHttpE2E}. Each case checks the exact body or problem
 * code, that the response is non-cacheable, and which requests never reach a transaction.
 */
@ComponentTest
@SpringBootTest(classes = {ShareWiseApplication.class, FinancialReadControllerTests.Stores.class}, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
class FinancialReadControllerTests {

    private static final AtomicReference<RecordingFinanceStores> STORES = new AtomicReference<>();

    private static final UUID CALLER = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    private static final UUID BOB = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be402");
    private static final UUID LEFT = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be403");
    private static final UUID GROUP = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be410");
    private static final UUID KEY = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be420");
    private static final UUID TAXI = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be421");
    private static final String BASE = "/api/finance/v1/groups/";
    private static final String GROUP_PATH = BASE + GROUP;
    private static final String EXPENSES = GROUP_PATH + "/expenses";
    private static final String HEAD = "0000000000000003";
    /** Bounds that are not one canonical token; each is rejected before membership is checked. */
    private static final List<List<String>> MALFORMED_BOUNDS = List.of(List.of(""), List.of("000000000000000A"),
        List.of("000000000000001"), List.of("00000000000000001"), List.of("8000000000000000"),
        List.of("-000000000000001"), List.of(" 0000000000000001"), List.of("0000000000000001,"),
        List.of("0000000000000001", "0000000000000001"));

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @MockitoBean(name = "dataSourceReadinessIndicator", enforceOverride = true)
    ReadinessIndicator readiness;

    private RecordingFinanceStores stores;

    /** Dinner created at 1 and corrected at 3, and a taxi at 2 whose only participant has left the group. */
    @BeforeEach
    void seed() {
        stores = new RecordingFinanceStores();
        STORES.set(stores);
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(3)));
        stores.seedActor(new FinancialActor(GROUP, CALLER, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, BOB, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, LEFT, MembershipState.REMOVED, 2));
        stores.seedVersion(new ExpenseVersion(GROUP, KEY, new FinancialRevision(1), CALLER, "Dinner", null,
            new ExpenseAmount(1000), SplitStrategy.EQUAL, false, List.of(new Allocation(CALLER, new ExpenseAmount(500)),
                new Allocation(BOB, new ExpenseAmount(500)))), ChangeKind.CREATE);
        stores.seedVersion(new ExpenseVersion(GROUP, TAXI, new FinancialRevision(2), BOB, "Taxi", null,
            new ExpenseAmount(10), SplitStrategy.FIXED, false, List.of(new Allocation(LEFT, new ExpenseAmount(10)))),
            ChangeKind.CREATE);
        stores.seedVersion(new ExpenseVersion(GROUP, KEY, new FinancialRevision(3), CALLER, "Lunch", "With dessert",
            new ExpenseAmount(1200), SplitStrategy.EQUAL, false, List.of(new Allocation(CALLER, new ExpenseAmount(600)),
                new Allocation(BOB, new ExpenseAmount(600)))), ChangeKind.UPDATE);
    }

    @Test
    void balancesUseExactMoneyStringsAndTheResolvedSnapshot() throws Exception {
        Money huge = Money.ofMinor(new BigInteger("922337203685477580812345"));
        ActorReference caller = new ActorReference(CALLER, MembershipState.ACTIVE);
        ActorReference bob = new ActorReference(BOB, MembershipState.ACTIVE);
        ActorReference left = new ActorReference(LEFT, MembershipState.REMOVED);
        stores.seedBalances(GROUP, new FinancialRevision(3), CALLER, new Balances(huge, huge, List.of(
            new BalancePosition(caller, huge), new BalancePosition(bob, Money.ZERO),
            new BalancePosition(left, huge.negate()))));
        stores.seedBalances(GROUP, new FinancialRevision(0), CALLER, new Balances(Money.ZERO, Money.ZERO, List.of(
            new BalancePosition(caller, Money.ZERO), new BalancePosition(bob, Money.ZERO))));
        assertBody(member(get(GROUP_PATH + "/balances")), """
            {"groupId":"{GROUP}","revision":"0000000000000003","state":"open",
             "totalExpenses":{"amountMinor":"922337203685477580812345"},
             "remaining":{"amountMinor":"922337203685477580812345"},"items":[
              {"userId":"{CALLER}","status":"active","balance":{"amountMinor":"922337203685477580812345"}},
              {"userId":"{BOB}","status":"active","balance":{"amountMinor":"0"}},
              {"userId":"{LEFT}","status":"inactive","balance":{"amountMinor":"-922337203685477580812345"}}]}""");
        assertBody(member(get(GROUP_PATH + "/balances").queryParam("maxRevision", "0000000000000000")), """
            {"groupId":"{GROUP}","revision":"0000000000000000","state":"open",
             "totalExpenses":{"amountMinor":"0"},"remaining":{"amountMinor":"0"},"items":[
              {"userId":"{CALLER}","status":"active","balance":{"amountMinor":"0"}},
              {"userId":"{BOB}","status":"active","balance":{"amountMinor":"0"}}]}""");
        assertEquals(List.of("begin", "reads.balances", "ABSTAIN", "begin", "reads.balances", "ABSTAIN"),
            stores.journal());
    }

    @Test
    void theExpenseListAndDetailAnswerWithTheContractBodies() throws Exception {
        assertBody(member(get(EXPENSES)), """
            {"groupId":"{GROUP}","revision":"0000000000000003","state":"open","items":[
              {"key":"{KEY}","change":{"actorId":"{CALLER}","revision":"0000000000000003","createdAt":"{AT}"},
               "payerId":"{CALLER}","name":"Lunch","description":"With dessert","totalAmountMinor":1200,
               "splitStrategy":"equal","participantCount":2},
              {"key":"{TAXI}","change":{"actorId":"{BOB}","revision":"0000000000000002","createdAt":"{AT}"},
               "payerId":"{BOB}","name":"Taxi","description":null,"totalAmountMinor":10,
               "splitStrategy":"fixed","participantCount":1}],
             "actors":[{"userId":"{CALLER}","status":"active"},{"userId":"{BOB}","status":"active"}]}""");
        // The version selected at the bound, with its own change metadata and shares.
        assertBody(member(get(EXPENSES + "/" + KEY).queryParam("maxRevision", "0000000000000001")), """
            {"groupId":"{GROUP}","revision":"0000000000000001","state":"open","expense":
              {"key":"{KEY}","change":{"actorId":"{CALLER}","revision":"0000000000000001","createdAt":"{AT}"},
               "payerId":"{CALLER}","name":"Dinner","description":null,"totalAmountMinor":1000,
               "splitStrategy":"equal","participantCount":2,"allocations":[
                 {"participantId":"{CALLER}","amountMinor":500},{"participantId":"{BOB}","amountMinor":500}]},
             "actors":[{"userId":"{CALLER}","status":"active"},{"userId":"{BOB}","status":"active"}]}""");
        // A former participant keeps its current status; the caller is added as an uninvolved actor.
        assertBody(member(get(EXPENSES + "/" + TAXI)), """
            {"groupId":"{GROUP}","revision":"0000000000000003","state":"open","expense":
              {"key":"{TAXI}","change":{"actorId":"{BOB}","revision":"0000000000000002","createdAt":"{AT}"},
               "payerId":"{BOB}","name":"Taxi","description":null,"totalAmountMinor":10,
               "splitStrategy":"fixed","participantCount":1,
               "allocations":[{"participantId":"{LEFT}","amountMinor":10}]},
             "actors":[{"userId":"{CALLER}","status":"active"},{"userId":"{BOB}","status":"active"},
               {"userId":"{LEFT}","status":"inactive"}]}""");
        assertEquals(List.of("begin", "reads.expenses", "ABSTAIN", "begin", "reads.expense", "ABSTAIN",
            "begin", "reads.expense", "ABSTAIN"), stores.journal());
    }

    @Test
    void theJournalsAndActorsAnswerWithTheContractBodies() throws Exception {
        assertBody(member(get(EXPENSES + "/" + KEY + "/history")), """
            {"groupId":"{GROUP}","revision":"0000000000000003","state":"open","items":[
              {"actorId":"{CALLER}","revision":"0000000000000003","createdAt":"{AT}","subject":"expense",
               "kind":"update","expense":{"key":"{KEY}","name":"Lunch","payerId":"{CALLER}","totalAmountMinor":1200}},
              {"actorId":"{CALLER}","revision":"0000000000000001","createdAt":"{AT}","subject":"expense",
               "kind":"create",
               "expense":{"key":"{KEY}","name":"Dinner","payerId":"{CALLER}","totalAmountMinor":1000}}]}""");
        assertBody(member(get(GROUP_PATH + "/history").queryParam("maxRevision", "0000000000000002")), """
            {"groupId":"{GROUP}","revision":"0000000000000002","state":"open","items":[
              {"actorId":"{BOB}","revision":"0000000000000002","createdAt":"{AT}","subject":"expense",
               "kind":"create","expense":{"key":"{TAXI}","name":"Taxi","payerId":"{BOB}","totalAmountMinor":10}},
              {"actorId":"{CALLER}","revision":"0000000000000001","createdAt":"{AT}","subject":"expense",
               "kind":"create",
               "expense":{"key":"{KEY}","name":"Dinner","payerId":"{CALLER}","totalAmountMinor":1000}}]}""");
        // The actor list takes no bound: a maxRevision, even a malformed one, is ignored like any unknown parameter.
        assertBody(member(get(GROUP_PATH + "/actors").queryParam("maxRevision", "0000000000000001", "x")
            .queryParam("unknown", "1")), """
            {"groupId":"{GROUP}","revision":"0000000000000003","state":"open","items":[
              {"userId":"{CALLER}","status":"active"},{"userId":"{BOB}","status":"active"},
              {"userId":"{LEFT}","status":"inactive"}]}""");
        assertBody(member(get(GROUP_PATH + "/history").queryParam("maxRevision", "0000000000000000")
            .queryParam("unknown", "1")), """
            {"groupId":"{GROUP}","revision":"0000000000000000","state":"open","items":[]}""");
    }

    @Test
    void settlementListAndDetailUseExactVersionProvenanceAndCurrentActors() throws Exception {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(5)));
        SettlementVersion created = new SettlementVersion(GROUP, KEY, new FinancialRevision(4), LEFT,
            BOB, new ExpenseAmount(50), false);
        stores.seedSettlement(created, ChangeKind.CREATE, BOB);
        stores.seedSettlement(created.tombstoneAt(new FinancialRevision(5)), ChangeKind.DELETE, BOB);
        String route = GROUP_PATH + "/settlements";
        assertBody(member(get(route).queryParam("maxRevision", "0000000000000004")), """
            {"groupId":"{GROUP}","revision":"0000000000000004","state":"open","items":[
              {"key":"{KEY}","senderId":"{LEFT}","recipientId":"{BOB}","amountMinor":50,
               "change":{"actorId":"{BOB}","revision":"0000000000000004","createdAt":"{AT}"}}],
             "actors":[{"userId":"{CALLER}","status":"active"},{"userId":"{BOB}","status":"active"},
                       {"userId":"{LEFT}","status":"inactive"}]}""");
        assertBody(member(get(route + "/" + KEY).queryParam("maxRevision", "0000000000000004")), """
            {"groupId":"{GROUP}","revision":"0000000000000004","state":"open",
             "settlement":{"key":"{KEY}","senderId":"{LEFT}","recipientId":"{BOB}","amountMinor":50,
               "change":{"actorId":"{BOB}","revision":"0000000000000004","createdAt":"{AT}"}},
             "actors":[{"userId":"{CALLER}","status":"active"},{"userId":"{BOB}","status":"active"},
                       {"userId":"{LEFT}","status":"inactive"}]}""");
        assertBody(member(get(route)), """
            {"groupId":"{GROUP}","revision":"0000000000000005","state":"open","items":[],
             "actors":[{"userId":"{CALLER}","status":"active"}]}""");
        assertProblem(member(get(route + "/" + KEY)), 404, "finance_settlement_not_found");
        assertProblem(member(get(route + "/" + KEY).queryParam("maxRevision", "0000000000000000")),
            404, "finance_settlement_not_found");
        assertBody(member(get(route + "/" + KEY + "/history")), """
            {"groupId":"{GROUP}","revision":"0000000000000005","state":"open","items":[
              {"actorId":"{BOB}","revision":"0000000000000005","createdAt":"{AT}","subject":"settlement",
               "kind":"delete","settlement":{"key":"{KEY}","senderId":"{LEFT}","recipientId":"{BOB}","amountMinor":50}},
              {"actorId":"{BOB}","revision":"0000000000000004","createdAt":"{AT}","subject":"settlement",
               "kind":"create","settlement":{"key":"{KEY}","senderId":"{LEFT}","recipientId":"{BOB}","amountMinor":50}}]}""");
        assertProblem(member(get(route + "/" + KEY + "/history").queryParam("maxRevision", "0000000000000003")),
            404, "finance_settlement_not_found");
        String mixed = member(get(GROUP_PATH + "/history")).getContentAsString();
        assertEquals(List.of("settlement", "settlement", "expense", "expense", "expense"),
            JsonPath.read(mixed, "$.items[*].subject"));
        String expenseHistory = member(get(EXPENSES + "/" + KEY + "/history")).getContentAsString();
        assertEquals(List.of("expense", "expense"), JsonPath.read(expenseHistory, "$.items[*].subject"));
    }

    /** Lifecycle entries and sub-second instants cannot be seeded in the recording stores. */
    @Test
    void journalVariantsAndInstantsUseTheWireFormatOfTheApplicationMapper() {
        Journal journal = new Journal(List.<JournalEntry>of(
            new GroupJournalEntry(new ChangeMetadata(BOB, new FinancialRevision(2),
                Instant.parse("2026-12-03T10:15:30.123456Z")), FinancialGroupState.ARCHIVED),
            new ExpenseJournalEntry(new ChangeMetadata(CALLER, new FinancialRevision(1),
                OffsetDateTime.parse("2026-12-03T11:15:30+01:00").toInstant()), ChangeKind.DELETE,
                new ExpenseJournalEntry.Payload(KEY, "Dinner", CALLER, new ExpenseAmount(2147483647)))));
        FinancialView<Journal> view = new FinancialView<>(new FinancialSnapshot(GROUP, new FinancialRevision(2),
            FinancialGroupState.CLOSED), journal);

        assertEquals(expected("""
            {"groupId":"{GROUP}","revision":"0000000000000002","state":"closed","items":[
              {"actorId":"{BOB}","revision":"0000000000000002","createdAt":"2026-12-03T10:15:30.123456Z",
               "subject":"group","kind":"update","newState":"archived"},
              {"actorId":"{CALLER}","revision":"0000000000000001","createdAt":"2026-12-03T10:15:30Z",
               "subject":"expense","kind":"delete",
               "expense":{"key":"{KEY}","name":"Dinner","payerId":"{CALLER}","totalAmountMinor":2147483647}}]}"""),
            json.readTree(json.writeValueAsString(FinancialReadBodies.JournalViewDto.of(view))));
    }

    @Test
    void stateDependentFailuresFollowTheFailureTableForAdmittedMembers() throws Exception {
        UUID provisioning = UUID.randomUUID();
        stores.seedRoot(new FinancialGroup(provisioning, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        for (UUID notReady : List.of(provisioning, UUID.randomUUID())) {
            for (String route : routes(notReady, KEY)) {
                assertProblem(memberOf(notReady, get(route).queryParam("maxRevision", "0000000000000009")), 409,
                    "finance_group_not_ready");
            }
        }
        for (String route : boundedRoutes(GROUP, UUID.randomUUID())) {
            assertProblem(member(get(route).queryParam("maxRevision", "0000000000000004")), 400,
                "finance_invalid_revision");
        }
        UUID unknown = UUID.randomUUID();
        for (String route : List.of(EXPENSES + "/" + unknown, EXPENSES + "/" + unknown + "/history")) {
            assertProblem(member(get(route)), 404, "finance_expense_not_found");
        }
        // Detail and history before the expense's creation.
        assertProblem(member(get(EXPENSES + "/" + TAXI).queryParam("maxRevision", "0000000000000001")), 404,
            "finance_expense_not_found");
        assertProblem(member(get(EXPENSES + "/" + TAXI + "/history").queryParam("maxRevision", "0000000000000000")),
            404, "finance_expense_not_found");
        assertTrue(stores.journal().stream().noneMatch("ABSTAIN"::equals), String.valueOf(stores.journal()));
    }

    @Test
    void malformedBoundsAndIdentifiersAreRejectedBeforeMembershipIsChecked() throws Exception {
        for (UUID group : List.of(GROUP, UUID.randomUUID())) {
            for (String route : boundedRoutes(group, KEY)) {
                for (List<String> bound : MALFORMED_BOUNDS) {
                    String[] values = bound.toArray(String[]::new);
                    assertProblem(nonMember(get(route).queryParam("maxRevision", values)), 400,
                        "finance_invalid_revision");
                    assertProblem(memberOf(group, get(route).queryParam("maxRevision", values)), 400,
                        "finance_invalid_revision");
                }
            }
        }

        String upper = BASE + GROUP.toString().toUpperCase();
        for (String route : List.of(upper + "/expenses", upper + "/history", upper + "/actors", upper + "/balances")) {
            assertEquals(List.of("groupId|invalid"), fieldErrors(assertProblem(nonMember(get(route)
                .queryParam("maxRevision", "x")), 400, "validation_failed")));
        }
        for (String suffix : List.of("", "/history")) {
            assertEquals(List.of("expenseKey|invalid"), fieldErrors(assertProblem(member(get(
                EXPENSES + "/" + KEY.toString().toUpperCase() + suffix)), 400, "validation_failed")));
            assertEquals(List.of("groupId|invalid", "expenseKey|invalid"), fieldErrors(assertProblem(nonMember(get(
                upper + "/expenses/not-a-key" + suffix).queryParam("maxRevision", "x")), 400, "validation_failed")));
        }
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void membershipIsCheckedBeforeAnyStateAndAnsweredWithTheChallengeOfTheMutationRoutes() throws Exception {
        UUID provisioning = UUID.randomUUID();
        stores.seedRoot(new FinancialGroup(provisioning, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        for (UUID group : List.of(GROUP, provisioning, UUID.randomUUID())) {
            String challenge = answer(nonMember(post(BASE + group + "/expenses").contentType(MediaType.APPLICATION_JSON)
                .content("{}")));
            for (String route : routes(group, UUID.randomUUID())) {
                MockHttpServletResponse response = assertProblem(nonMember(get(route)
                    .queryParam("maxRevision", "0000000000000009")), 401, "attestation_required");
                assertEquals(challenge, answer(response), route);
                assertEquals("group-membership", JsonPath.read(response.getContentAsString(),
                    "$.authorization.requirementId"));
                assertEquals("path_affine", JsonPath.read(response.getContentAsString(),
                    "$.authorization.cache.policy"));
            }
        }
        // Evidence for another group does not admit the caller to this one.
        for (String route : routes(GROUP, KEY)) {
            MockHttpServletResponse elsewhere = assertProblem(memberOf(provisioning, get(route)), 401,
                "attestation_required");
            assertEquals(GROUP.toString(), JsonPath.read(elsewhere.getContentAsString(),
                "$.authorization.credential.scope"));
        }
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void requestsWithoutAVerifiedBearerNeverReachAnOperation() throws Exception {
        for (String authorization : List.of("", "Bearer " + TestAccessTokens.expiredAccessToken(CALLER),
                "Bearer " + TestAccessTokens.wrongProfileAccessToken(CALLER))) {
            for (String route : routes(GROUP, KEY)) {
                MockHttpServletRequestBuilder request = get(route);
                if (!authorization.isEmpty()) {
                    request.header(HttpHeaders.AUTHORIZATION, authorization);
                }
                MockHttpServletResponse response = GroupEvidenceTestFixture.withRole(GROUP, GroupRole.ADMIN,
                    () -> perform(request));
                assertEquals(401, response.getStatus(), response.getContentAsString());
                assertNonCacheable(response);
            }
        }
        assertEquals(List.of(), stores.journal());
    }

    private static List<String> routes(UUID group, UUID key) {
        return Arrays.stream(FinanceReadRoute.values()).map(route -> route.path(group, key)).toList();
    }

    private static List<String> boundedRoutes(UUID group, UUID key) {
        return Arrays.stream(FinanceReadRoute.values()).filter(FinanceReadRoute::bounded)
            .map(route -> route.path(group, key)).toList();
    }

    private void assertBody(MockHttpServletResponse response, String expected) throws Exception {
        String body = response.getContentAsString();
        assertEquals(200, response.getStatus(), body);
        assertEquals(MediaType.APPLICATION_JSON_VALUE, response.getContentType(), body);
        assertEquals("no-store", response.getHeader(HttpHeaders.CACHE_CONTROL));
        assertEquals(expected(expected), json.readTree(body));
    }

    private JsonNode expected(String template) {
        return json.readTree(template.replace("{GROUP}", GROUP.toString()).replace("{KEY}", KEY.toString())
            .replace("{TAXI}", TAXI.toString()).replace("{CALLER}", CALLER.toString())
            .replace("{BOB}", BOB.toString()).replace("{LEFT}", LEFT.toString())
            .replace("{AT}", RecordingFinanceStores.RECORDED_AT.toString()));
    }

    private MockHttpServletResponse member(MockHttpServletRequestBuilder request) {
        return memberOf(GROUP, request);
    }

    private MockHttpServletResponse memberOf(UUID group, MockHttpServletRequestBuilder request) {
        return GroupEvidenceTestFixture.withMembership(group, () -> perform(bearer(request)));
    }

    private MockHttpServletResponse nonMember(MockHttpServletRequestBuilder request) {
        return perform(bearer(request));
    }

    private static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION, TestAccessTokens.bearer(CALLER));
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) {
        try {
            return mvc.perform(request).andReturn().getResponse();
        } catch (Exception failure) {
            throw new IllegalStateException("Request failed", failure);
        }
    }

    /** Status, the headers a client may observe, and the body. */
    private static String answer(MockHttpServletResponse response) throws Exception {
        return response.getStatus() + "|" + response.getContentType()
            + "|" + response.getHeader(HttpHeaders.CACHE_CONTROL)
            + "|" + response.getHeaders(HttpHeaders.WWW_AUTHENTICATE)
            + "|" + response.getContentAsString();
    }

    private static MockHttpServletResponse assertProblem(MockHttpServletResponse response, int status, String code)
            throws Exception {
        String body = response.getContentAsString();
        assertEquals(status, response.getStatus(), body);
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON_VALUE, response.getContentType(), body);
        assertEquals(code, JsonPath.read(body, "$.code"));
        assertNonCacheable(response);
        return response;
    }

    private static List<String> fieldErrors(MockHttpServletResponse response) throws Exception {
        List<Map<String, String>> errors = JsonPath.read(response.getContentAsString(), "$.fieldErrors");
        return errors.stream().map(error -> error.get("field") + "|" + error.get("code")).toList();
    }

    private static void assertNonCacheable(MockHttpServletResponse response) {
        String cacheControl = response.getHeader(HttpHeaders.CACHE_CONTROL);
        assertTrue(cacheControl != null && cacheControl.contains("no-store"), String.valueOf(cacheControl));
    }

    /** Operation-scoped views of the current test's recording stores, in place of the PostgreSQL adapters. */
    @TestConfiguration(proxyBeanMethods = false)
    @Import({TestAccessTokenConfiguration.class, GroupEvidenceTestConfiguration.class})
    static class Stores {

        @Bean @Primary @Scope("operation")
        Transactions recordingTransactions() {
            return STORES.get().transactions();
        }

        @Bean @Primary @Scope("operation")
        FinancialActorReader recordingFinancialActorReader() {
            return STORES.get().actorReader();
        }

        @Bean @Primary @Scope("operation")
        BalanceReader recordingBalanceReader() {
            return STORES.get().balanceReader();
        }

        @Bean @Primary @Scope("operation")
        ExpenseReader recordingExpenseReader() {
            return STORES.get().expenseReader();
        }

        @Bean @Primary @Scope("operation")
        SettlementReader recordingSettlementReader() {
            return STORES.get().settlementReader();
        }

        @Bean @Primary @Scope("operation")
        JournalReader recordingJournalReader() {
            return STORES.get().journalReader();
        }

        // The mutation routes, whose membership challenge the read routes share.
        @Bean @Primary @Scope("operation")
        FinancialGroupStore recordingGroupStore() {
            return STORES.get().groups();
        }

        @Bean @Primary @Scope("operation")
        FinancialActorStore recordingActorStore() {
            return STORES.get().actors();
        }

        @Bean @Primary @Scope("operation")
        FinancialLedgerStore recordingHistoryStore() {
            return STORES.get().history();
        }
    }
}
