package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.shared.infra.health.ReadinessIndicator;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestConfiguration;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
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
 * The three expense routes through the production servlet stack, API security chain and bearer
 * ingress (EXM-T21 at route level, EXM-A04). Finance state lives in recording stores and membership
 * evidence comes from the test fixture; PostgreSQL and the real attestation protocol are covered by
 * {@code ExpenseHttpE2E}. Each case checks the exact wire shape, that the response is non-cacheable,
 * and which requests never reach a transaction.
 */
@ComponentTest
@SpringBootTest(classes = {ShareWiseApplication.class, ExpenseControllerTests.Stores.class}, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
class ExpenseControllerTests {

    private static final AtomicReference<RecordingFinanceStores> STORES = new AtomicReference<>();

    private static final UUID CALLER = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be401");
    private static final UUID BOB = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be402");
    private static final UUID LEFT = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be403");
    private static final UUID GROUP = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be410");
    private static final UUID KEY = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be420");
    private static final String EXPENSES = "/api/finance/v1/groups/" + GROUP + "/expenses";
    private static final String EXPENSE = EXPENSES + "/" + KEY;
    private static final String LATEST = "0000000000000003";
    /** The frontend's creation payload, with participants of this fixture. */
    private static final String FRONTEND_INPUT = """
        {"name":"Dinner","description":null,"totalAmountMinor":1000,"participantIds":["%s","%s"],\
        "splitStrategy":"equal"}""".formatted(CALLER, BOB);

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @MockitoBean(name = "dataSourceReadinessIndicator", enforceOverride = true)
    ReadinessIndicator readiness;

    private RecordingFinanceStores stores;

    @BeforeEach
    void seed() {
        stores = new RecordingFinanceStores();
        STORES.set(stores);
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(4)));
        stores.seedActor(new FinancialActor(GROUP, CALLER, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, BOB, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, LEFT, MembershipState.REMOVED, 2));
        stores.seedVersion(new ExpenseVersion(GROUP, KEY, new FinancialRevision(3), CALLER, "Dinner", null,
            new ExpenseAmount(1000), SplitStrategy.EQUAL, false, List.of(new Allocation(CALLER, new ExpenseAmount(500)),
                new Allocation(BOB, new ExpenseAmount(500)))), ChangeKind.CREATE);
    }

    @Test
    void creationAnswersWithTheCommittedIdentityAndTheExpenseLocation() throws Exception {
        MockHttpServletResponse response = member(post(EXPENSES).contentType(MediaType.APPLICATION_JSON)
            .content(FRONTEND_INPUT));

        assertEquals(201, response.getStatus(), response.getContentAsString());
        assertNonCacheable(response);
        String key = stores.changeRecords().getLast().key().toString();
        assertEquals(EXPENSES + "/" + key, response.getHeader(HttpHeaders.LOCATION));
        assertEquals(json.readTree("""
            {"groupId":"%s","key":"%s","revision":"0000000000000005"}""".formatted(GROUP, key)), body(response));
        assertEquals(ChangeKind.CREATE, stores.changeRecords().getLast().kind());
    }

    @Test
    void correctionAndRemovalAnswerWithTheCommittedIdentityOnly() throws Exception {
        MockHttpServletResponse corrected = member(put(EXPENSE).contentType(MediaType.APPLICATION_JSON)
            .content(correction(LATEST)));
        assertEquals(200, corrected.getStatus(), corrected.getContentAsString());
        assertNonCacheable(corrected);
        assertNull(corrected.getHeader(HttpHeaders.LOCATION));
        assertEquals(json.readTree("""
            {"groupId":"%s","key":"%s","revision":"0000000000000005"}""".formatted(GROUP, KEY)), body(corrected));

        MockHttpServletResponse removed = member(delete(EXPENSE).queryParam("expectedRevision", "0000000000000005"));
        assertEquals(200, removed.getStatus(), removed.getContentAsString());
        assertNonCacheable(removed);
        assertEquals(json.readTree("""
            {"groupId":"%s","key":"%s","revision":"0000000000000006"}""".formatted(GROUP, KEY)), body(removed));
        assertEquals(List.of(ChangeKind.CREATE, ChangeKind.UPDATE, ChangeKind.DELETE),
            stores.changeRecords().stream().map(RecordingFinanceStores.ChangeRecord::kind).toList());
    }

    @Test
    void everyDomainRejectionHasItsContractStatusAndCodeAndChangesNothing() throws Exception {
        UUID unknownGroup = UUID.randomUUID();
        UUID closed = UUID.randomUUID();
        stores.seedRoot(new FinancialGroup(closed, FinancialGroupState.CLOSED, new FinancialRevision(1)));
        stores.seedActor(new FinancialActor(closed, CALLER, MembershipState.ACTIVE, 1));
        UUID provisioning = UUID.randomUUID();
        stores.seedRoot(new FinancialGroup(provisioning, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        UUID withoutCaller = UUID.randomUUID();
        stores.seedRoot(new FinancialGroup(withoutCaller, FinancialGroupState.OPEN, new FinancialRevision(0)));
        UUID callerLeft = UUID.randomUUID();
        stores.seedRoot(new FinancialGroup(callerLeft, FinancialGroupState.OPEN, new FinancialRevision(0)));
        stores.seedActor(new FinancialActor(callerLeft, CALLER, MembershipState.REMOVED, 2));
        UUID foreignKey = UUID.randomUUID();
        stores.seedVersion(new ExpenseVersion(GROUP, foreignKey, new FinancialRevision(4), BOB, "Taxi", null,
            new ExpenseAmount(10), SplitStrategy.FIXED, false, List.of(new Allocation(BOB, new ExpenseAmount(10)))),
            ChangeKind.CREATE);
        int changes = stores.changeRecords().size();

        assertProblem(create(unknownGroup, FRONTEND_INPUT), 409, "finance_group_not_ready");
        assertProblem(create(provisioning, FRONTEND_INPUT), 409, "finance_group_not_ready");
        assertProblem(create(closed, FRONTEND_INPUT), 409, "finance_group_not_open");
        assertProblem(create(withoutCaller, FRONTEND_INPUT), 409, "finance_actor_not_ready");
        assertProblem(create(callerLeft, FRONTEND_INPUT), 409, "finance_actor_inactive");
        assertProblem(create(GROUP, input(UUID.randomUUID())), 409, "finance_actor_not_ready");
        assertProblem(create(GROUP, input(LEFT)), 409, "finance_actor_inactive");
        assertProblem(member(put(EXPENSES + "/" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
            .content(correction(LATEST))), 404, "finance_expense_not_found");
        assertProblem(member(put(EXPENSES + "/" + foreignKey).contentType(MediaType.APPLICATION_JSON)
            .content(correction("0000000000000004"))), 403, "finance_payer_required");
        assertProblem(member(put(EXPENSE).contentType(MediaType.APPLICATION_JSON)
            .content(correction("0000000000000004"))), 409, "finance_expense_version_conflict");
        assertProblem(member(delete(EXPENSE).queryParam("expectedRevision", "0000000000000002")), 409,
            "finance_expense_version_conflict");
        assertProblem(member(delete(EXPENSES + "/" + foreignKey).queryParam("expectedRevision", "0000000000000004")),
            403, "finance_payer_required");

        assertEquals(changes, stores.changeRecords().size());
        assertEquals(new FinancialRevision(4), stores.root(GROUP).orElseThrow().currentRevision());
    }

    @Test
    void invalidFieldValuesAreReportedTogetherWithTheirRequestNames() throws Exception {
        MockHttpServletResponse response = member(post(EXPENSES).contentType(MediaType.APPLICATION_JSON).content("""
            {"name":" ","totalAmountMinor":%s,"splitStrategy":"equal","participantIds":["%s",null,"%s"]}"""
            .formatted("9".repeat(40), CALLER, CALLER.toString().toUpperCase())));

        assertProblem(response, 400, "validation_failed");
        assertEquals(List.of("name|required", "totalAmountMinor|out_of_range", "participantIds[1]|required",
            "participantIds[2]|invalid"), fieldErrors(response));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void revisionTokensMustBeASinglePositiveCanonicalValue() throws Exception {
        for (String token : List.of("7", "0000000000000000", "000000000000000A", "000000000000000g",
                "0000000000000003 ", "-000000000000003")) {
            assertEquals(List.of("expectedRevision|invalid"), fieldErrors(assertProblem(member(put(EXPENSE)
                .contentType(MediaType.APPLICATION_JSON).content(correction(token))), 400, "validation_failed")));
            assertEquals(List.of("expectedRevision|invalid"), fieldErrors(assertProblem(member(delete(EXPENSE)
                .queryParam("expectedRevision", token)), 400, "validation_failed")));
        }
        assertEquals(List.of("expectedRevision|required"), fieldErrors(assertProblem(member(delete(EXPENSE)), 400,
            "validation_failed")));
        assertEquals(List.of("expectedRevision|required"), fieldErrors(assertProblem(member(put(EXPENSE)
            .contentType(MediaType.APPLICATION_JSON).content(FRONTEND_INPUT)), 400, "validation_failed")));
        // Repeated, or a single value that a list binding would split at the comma.
        for (MockHttpServletRequestBuilder repeated : List.of(
                delete(EXPENSE).queryParam("expectedRevision", LATEST, LATEST),
                delete(EXPENSE).queryParam("expectedRevision", LATEST + ","))) {
            assertEquals(List.of("expectedRevision|invalid"), fieldErrors(assertProblem(member(repeated), 400,
                "validation_failed")));
        }
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void malformedRequestsAndNoncanonicalPathIdentifiersAreRejectedBeforeMembershipIsChecked() throws Exception {
        for (String body : List.of("", "null", "[]", "{\"name\":\"Dinner\",\"payerId\":\"" + CALLER + "\"}",
                "{\"totalAmountMinor\":1.0}", "{\"totalAmountMinor\":1e3}", "{\"totalAmountMinor\":\"1000\"}",
                "{\"participantIds\":\"" + CALLER + "\"}", "{\"name\":\"a\",\"name\":\"b\"}", "{")) {
            assertProblem(nonMember(post(EXPENSES).contentType(MediaType.APPLICATION_JSON).content(body)), 400,
                "malformed_request");
            assertProblem(nonMember(put(EXPENSE).contentType(MediaType.APPLICATION_JSON).content(body)), 400,
                "malformed_request");
        }
        assertProblem(nonMember(post(EXPENSES).contentType(MediaType.TEXT_PLAIN).content(FRONTEND_INPUT)), 415,
            "unsupported_media_type");

        String upper = GROUP.toString().toUpperCase();
        assertEquals(List.of("groupId|invalid"), fieldErrors(assertProblem(nonMember(post(
            "/api/finance/v1/groups/" + upper + "/expenses").contentType(MediaType.APPLICATION_JSON)
            .content(FRONTEND_INPUT)), 400, "validation_failed")));
        assertEquals(List.of("groupId|invalid", "expenseKey|invalid"), fieldErrors(assertProblem(nonMember(put(
            "/api/finance/v1/groups/" + upper + "/expenses/" + KEY.toString().toUpperCase())
            .contentType(MediaType.APPLICATION_JSON).content(correction(LATEST))), 400, "validation_failed")));
        assertEquals(List.of("expenseKey|invalid"), fieldErrors(assertProblem(nonMember(delete(
            EXPENSES + "/{key}", "not-a-key").queryParam("expectedRevision", LATEST)), 400, "validation_failed")));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void membershipIsCheckedBeforeInputAndStateAndAnsweredWithThePathAffineChallenge() throws Exception {
        UUID unknownGroup = UUID.randomUUID();
        Map<MockHttpServletRequestBuilder, UUID> requests = Map.of(
            post(EXPENSES).contentType(MediaType.APPLICATION_JSON).content(FRONTEND_INPUT), GROUP,
            post(EXPENSES).contentType(MediaType.APPLICATION_JSON).content("{}"), GROUP,
            put(EXPENSE).contentType(MediaType.APPLICATION_JSON).content(correction("7")), GROUP,
            delete(EXPENSE), GROUP,
            post("/api/finance/v1/groups/" + unknownGroup + "/expenses").contentType(MediaType.APPLICATION_JSON)
                .content(FRONTEND_INPUT), unknownGroup);
        for (Map.Entry<MockHttpServletRequestBuilder, UUID> request : requests.entrySet()) {
            MockHttpServletResponse response = assertProblem(nonMember(request.getKey()), 401, "attestation_required");
            assertEquals("Bearer", response.getHeader(HttpHeaders.WWW_AUTHENTICATE));
            String body = response.getContentAsString();
            assertEquals("group-membership", JsonPath.read(body, "$.authorization.requirementId"));
            assertEquals(Map.of("authority", "groups", "kind", "membership", "scope", request.getValue().toString()),
                JsonPath.read(body, "$.authorization.credential"));
            assertEquals("path_affine", JsonPath.read(body, "$.authorization.cache.policy"));
        }
        // Evidence for another group does not admit the caller to this one.
        MockHttpServletResponse elsewhere = GroupEvidenceTestFixture.withRole(unknownGroup, GroupRole.ADMIN,
            () -> perform(bearer(post(EXPENSES).contentType(MediaType.APPLICATION_JSON).content(FRONTEND_INPUT))));
        assertProblem(elsewhere, 401, "attestation_required");
        assertEquals(GROUP.toString(), JsonPath.read(elsewhere.getContentAsString(),
            "$.authorization.credential.scope"));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void requestsWithoutAVerifiedBearerNeverReachAnOperation() throws Exception {
        for (String authorization : List.of("", "Bearer " + TestAccessTokens.expiredAccessToken(CALLER),
                "Bearer " + TestAccessTokens.wrongProfileAccessToken(CALLER))) {
            MockHttpServletRequestBuilder request = post(EXPENSES).contentType(MediaType.APPLICATION_JSON)
                .content(FRONTEND_INPUT);
            if (!authorization.isEmpty()) {
                request.header(HttpHeaders.AUTHORIZATION, authorization);
            }
            MockHttpServletResponse response = GroupEvidenceTestFixture.withRole(GROUP, GroupRole.ADMIN,
                () -> perform(request));
            assertEquals(401, response.getStatus(), response.getContentAsString());
            assertNonCacheable(response);
        }
        assertEquals(List.of(), stores.journal());
    }

    private MockHttpServletResponse create(UUID group, String body) {
        return GroupEvidenceTestFixture.withMembership(group, () -> perform(bearer(post(
            "/api/finance/v1/groups/" + group + "/expenses").contentType(MediaType.APPLICATION_JSON).content(body))));
    }

    private MockHttpServletResponse member(MockHttpServletRequestBuilder request) {
        return GroupEvidenceTestFixture.withMembership(GROUP, () -> perform(bearer(request)));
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

    private static String input(UUID participant) {
        return """
            {"name":"Dinner","totalAmountMinor":1000,"splitStrategy":"equal","participantIds":["%s","%s"]}"""
            .formatted(CALLER, participant);
    }

    private static String correction(String expectedRevision) {
        return FRONTEND_INPUT.replaceFirst("\\{", "{\"expectedRevision\":\"" + expectedRevision + "\",");
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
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
        FinancialGroupStore recordingGroupStore() {
            return STORES.get().groups();
        }

        @Bean @Primary @Scope("operation")
        FinancialActorStore recordingActorStore() {
            return STORES.get().actors();
        }

        @Bean @Primary @Scope("operation")
        FinancialHistoryStore recordingHistoryStore() {
            return STORES.get().history();
        }
    }
}
