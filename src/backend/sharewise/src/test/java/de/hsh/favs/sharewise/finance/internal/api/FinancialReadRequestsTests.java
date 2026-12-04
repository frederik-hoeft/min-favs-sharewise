package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseReadQuery;
import de.hsh.favs.sharewise.finance.internal.query.GroupReadQuery;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** The request-only checks of the read routes (QRY-A04, A05): identifiers first, then the bound's syntax. */
class FinancialReadRequestsTests {

    private static final UUID GROUP = UUID.fromString("1a000000-0000-4000-8000-00000000000b");
    private static final UUID KEY = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final FinancialReadRequests.Rejection INVALID_REVISION =
        new FinancialReadRequests.Rejection.InvalidRevision();

    @Test
    void anAbsentBoundIsTheCurrentRevisionAndEveryCanonicalTokenIsExactlyThatRevision() {
        assertEquals(Result.ok(new GroupReadQuery(GROUP, RevisionBound.current())),
            FinancialReadRequests.group(GROUP.toString(), List.of()));
        assertEquals(Result.ok(new GroupReadQuery(GROUP, at(0))),
            FinancialReadRequests.group(GROUP.toString(), List.of("0000000000000000")));
        assertEquals(Result.ok(new ExpenseReadQuery(GROUP, KEY, at(Long.MAX_VALUE))),
            FinancialReadRequests.expense(GROUP.toString(), KEY.toString(), List.of("7fffffffffffffff")));
        assertEquals(Result.ok(new ExpenseReadQuery(GROUP, KEY, at(26))),
            FinancialReadRequests.expense(GROUP.toString(), KEY.toString(), List.of("000000000000001a")));
    }

    @Test
    void aBoundThatIsNotOneCanonicalTokenIsAnInvalidRevision() {
        for (List<String> bound : List.of(List.of(""), List.of("000000000000001A"), List.of("000000000000001"),
                List.of("00000000000000001"), List.of("8000000000000000"), List.of("ffffffffffffffff"),
                List.of("-000000000000001"), List.of("+000000000000001"), List.of("0x00000000000001"),
                List.of("0000000000000001 "), List.of("0000000000000001,"), List.of("1"),
                List.of("0000000000000001", "0000000000000001"), List.of("0000000000000001", ""))) {
            assertEquals(Result.err(INVALID_REVISION), FinancialReadRequests.group(GROUP.toString(), bound),
                String.valueOf(bound));
            assertEquals(Result.err(INVALID_REVISION),
                FinancialReadRequests.expense(GROUP.toString(), KEY.toString(), bound), String.valueOf(bound));
        }
    }

    @Test
    void noncanonicalIdentifiersAreReportedTogetherAndBeforeTheBound() {
        String upper = GROUP.toString().toUpperCase();
        List<String> malformed = List.of("x");

        assertEquals(rejected("groupId"), FinancialReadRequests.group(upper, malformed));
        assertEquals(rejected("groupId"), FinancialReadRequests.unbounded(upper));
        assertEquals(rejected("expenseKey"), FinancialReadRequests.expense(GROUP.toString(), "not-a-key", malformed));
        assertEquals(rejected("groupId", "expenseKey"),
            FinancialReadRequests.expense(upper, KEY.toString().replace("-", ""), malformed));
        assertEquals(Result.ok(GROUP), FinancialReadRequests.unbounded(GROUP.toString()));
    }

    @Test
    void theBoundIsReadFromAllRawValuesOfItsParameter() {
        MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        assertEquals(List.of(), FinancialReadRequests.maxRevision(parameters));
        parameters.add("unknown", "1");
        parameters.add("maxRevision", "0000000000000001,0000000000000002");
        parameters.add("maxRevision", "0000000000000003");
        assertEquals(List.of("0000000000000001,0000000000000002", "0000000000000003"),
            FinancialReadRequests.maxRevision(parameters));
    }

    private static RevisionBound at(long revision) {
        return RevisionBound.at(new FinancialRevision(revision));
    }

    private static Result<Object, FinancialReadRequests.Rejection> rejected(String... fields) {
        return Result.err(new FinancialReadRequests.Rejection.InvalidIdentifiers(new ValidationErrors(List.of(fields)
            .stream().map(field -> new ValidationError(field, "invalid", "Expected a canonical UUID.")).toList())));
    }
}
