package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Expense wire types under the application's configured JSON mapper (EXM-I03, I04, T21). */
@ComponentTest
@SpringBootTest(classes = ShareWiseApplication.class, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
class ExpenseRequestJsonTests {

    private static final String ALICE = "20000000-0000-4000-8000-000000000001";
    private static final String BOB = "20000000-0000-4000-8000-000000000002";
    private static final String CHARLIE = "20000000-0000-4000-8000-000000000003";

    @Autowired JsonMapper json;

    @Test
    void decodesTheFrontendPayloads() {
        assertEquals(new ExpenseRequest("Dinner", null, BigInteger.valueOf(1000), "equal",
            List.of(ALICE, BOB, CHARLIE), null), expense("""
            {"name":"Dinner","description":null,"totalAmountMinor":1000,"splitStrategy":"equal",
             "participantIds":["%s","%s","%s"]}""".formatted(ALICE, BOB, CHARLIE)));
        assertEquals(new CorrectExpenseRequest("0000000000000007", "Lunch", "Corrected allocation",
            BigInteger.valueOf(1000), "fixed", null, List.of(share(ALICE, 1000), share(BOB, 0))),
            json.readValue("""
                {"expectedRevision":"0000000000000007","name":"Lunch","description":"Corrected allocation",
                 "totalAmountMinor":1000,"splitStrategy":"fixed","allocations":[
                 {"participantId":"%s","amountMinor":1000},{"participantId":"%s","amountMinor":0}]}"""
                .formatted(ALICE, BOB), CorrectExpenseRequest.class));
    }

    @Test
    void encodesTheMutationResult() {
        assertEquals(json.readTree("""
            {"groupId":"%s","key":"%s","revision":"0000000000000007"}""".formatted(ALICE, BOB)),
            json.valueToTree(new MonetaryMutationResult(UUID.fromString(ALICE), UUID.fromString(BOB),
                "0000000000000007")));
    }

    @Test
    void integersOfAnySizeUpToTheParserLimitReachValidationExactly() {
        for (String integer : List.of("0", "-1", "2147483647", "2147483648", "9007199254740993",
                "9223372036854775808", "-9223372036854775809", "9".repeat(1000), "-" + "9".repeat(1000))) {
            assertEquals(new BigInteger(integer), expense("{\"totalAmountMinor\":" + integer + "}").totalAmountMinor());
            assertEquals(new BigInteger(integer),
                expense("{\"allocations\":[{\"amountMinor\":" + integer + "}]}").allocations().getFirst().amountMinor());
        }
        // The shared parser refuses longer numbers before any type is known; nothing is truncated.
        assertMalformedAmount("9".repeat(1001));
    }

    @Test
    void otherAmountTokensAreMalformed() {
        for (String token : List.of("1.0", "1.5", "1e3", "1E3", "1e0", "-0.0", "\"1000\"", "\"1e3\"", "\"\"", "\" \"", "\"\\t\"", "true",
                "false", "[1000]", "[]", "{}", "01", "+1", "NaN", "0x10")) {
            assertMalformedAmount(token);
        }
    }

    @Test
    void repeatedPropertiesAreMalformedEvenIfTheirValuesAgree() {
        for (String body : List.of("{\"totalAmountMinor\":1,\"totalAmountMinor\":1}",
                "{\"totalAmountMinor\":1,\"totalAmountMinor\":2}",
                "{\"splitStrategy\":\"equal\",\"splitStrategy\":\"fixed\"}",
                "{\"participantIds\":[],\"participantIds\":[\"" + ALICE + "\"]}",
                "{\"allocations\":[{\"amountMinor\":1,\"amountMinor\":2}]}",
                "{\"allocations\":[{\"participantId\":\"" + ALICE + "\",\"participantId\":\"" + BOB + "\"}]}")) {
            assertThrows(JacksonException.class, () -> expense(body), body);
        }
        // The same names in different objects are not repetitions.
        assertEquals(List.of(share(ALICE, 1), share(BOB, 1)), expense("""
            {"allocations":[{"participantId":"%s","amountMinor":1},{"participantId":"%s","amountMinor":1}]}"""
            .formatted(ALICE, BOB)).allocations());
    }

    @Test
    void missingValuesAndNullElementsReachValidation() {
        ExpenseRequest empty = new ExpenseRequest(null, null, null, null, null, null);
        assertEquals(empty, expense("{}"));
        assertEquals(empty, expense("""
            {"name":null,"description":null,"totalAmountMinor":null,"splitStrategy":null,"participantIds":null,
             "allocations":null}"""));
        assertEquals(Arrays.asList(null, ALICE), expense("{\"participantIds\":[null,\"" + ALICE + "\"]}")
            .participantIds());
        assertEquals(Arrays.asList(null, new ExpenseRequest.Share(null, null)),
            expense("{\"allocations\":[null,{}]}").allocations());
        ExpenseRequest both = expense("{\"participantIds\":[],\"allocations\":[]}");
        assertEquals(List.of(), both.participantIds());
        assertEquals(List.of(), both.allocations());
    }

    @Test
    void unknownPropertiesAndWrongStructuresAreMalformed() {
        for (String body : List.of("", "[]", "\"\"", "1", "{} {}", "{\"name\":\"a\",}",
                "{\"payerId\":\"" + ALICE + "\"}", "{\"Name\":\"a\"}", "{\"expectedRevision\":\"0000000000000007\"}",
                "{\"name\":1}", "{\"name\":true}", "{\"name\":[\"a\"]}", "{\"name\":{}}", "{\"splitStrategy\":0}",
                "{\"participantIds\":\"" + ALICE + "\"}", "{\"participantIds\":\"\"}", "{\"participantIds\":{}}",
                "{\"participantIds\":[1]}", "{\"participantIds\":[[\"" + ALICE + "\"]]}",
                "{\"participantIds\":[[\"" + ALICE + "\"],\"" + BOB + "\"]}", "{\"participantIds\":[{}]}",
                "{\"allocations\":{}}", "{\"allocations\":\"\"}", "{\"allocations\":[\"\"]}", "{\"allocations\":[1]}",
                "{\"allocations\":[[]]}", "{\"allocations\":[{\"share\":1}]}",
                "{\"allocations\":[{\"participantId\":1}]}")) {
            assertThrows(JacksonException.class, () -> expense(body), body);
        }
        assertThrows(JacksonException.class,
            () -> json.readValue("{\"expectedRevision\":7}", CorrectExpenseRequest.class));
    }

    private void assertMalformedAmount(String token) {
        assertThrows(JacksonException.class, () -> expense("{\"totalAmountMinor\":" + token + "}"), token);
        assertThrows(JacksonException.class, () -> expense("{\"allocations\":[{\"amountMinor\":" + token + "}]}"), token);
    }

    private ExpenseRequest expense(String body) {
        return json.readValue(body, ExpenseRequest.class);
    }

    private static ExpenseRequest.Share share(String participant, long amount) {
        return new ExpenseRequest.Share(participant, BigInteger.valueOf(amount));
    }
    @Test
    void settlementInputsUseTheSameStrictJsonMapper() {
        assertEquals(new SettlementRequests.Create(ALICE, BOB, new BigInteger("2147483648")), json.readValue(
            "{\"senderId\":\"" + ALICE + "\",\"recipientId\":\"" + BOB + "\",\"amountMinor\":2147483648}", SettlementRequests.Create.class));
        for (String token : List.of("1.0", "1e0", "\"1\"", "true", "9".repeat(1001))) {
            assertThrows(JacksonException.class, () -> json.readValue("{\"amountMinor\":" + token + "}", SettlementRequests.Create.class));
        }
        assertThrows(JacksonException.class, () -> json.readValue("{\"amountMinor\":1,\"amountMinor\":2}", SettlementRequests.Create.class));
        assertThrows(JacksonException.class, () -> json.readValue("{\"senderId\":\"" + ALICE + "\"}", SettlementRequests.Correct.class));
    }
}
