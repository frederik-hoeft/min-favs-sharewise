package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.expense.CorrectExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.expense.CreateExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.expense.ExpenseInput;
import de.hsh.favs.sharewise.finance.internal.expense.RemoveExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Path identifiers are rejected at once; every other value travels in the command (EXM-A04, I06, I07). */
class ExpenseCommandsTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-4000-8000-00000000000a");
    private static final UUID KEY = UUID.fromString("30000000-0000-4000-8000-00000000000b");
    private static final String TOKEN = "00000000000000ff";
    private static final ExpenseRequest EMPTY = new ExpenseRequest(null, null, null, null, null, null);
    private static final List<String> NONCANONICAL = List.of("", " ", "x", "1-1-1-1-1",
        GROUP.toString().toUpperCase(Locale.ROOT), " " + GROUP, GROUP + " ", GROUP + "\n",
        "{" + GROUP + "}", GROUP.toString().replace("-", ""));

    @Test
    void invalidContentTravelsUnchangedInTheCommand() {
        List<String> participants = Arrays.asList("not-a-uuid", null);
        ExpenseRequest request = new ExpenseRequest(" \t", "\u0000", BigInteger.TEN.pow(40), "unknown", participants,
            new ArrayList<>(Arrays.asList(null, new ExpenseRequest.Share("X", BigInteger.ONE.negate()),
                new ExpenseRequest.Share(null, null))));
        ExpenseInput input = new ExpenseInput(" \t", "\u0000", BigInteger.TEN.pow(40), "unknown", participants,
            Arrays.asList(null, new ExpenseInput.Share("X", BigInteger.ONE.negate()),
                new ExpenseInput.Share(null, null)));

        assertEquals(Result.ok(new CreateExpenseCommand(GROUP, input)),
            ExpenseCommands.create(GROUP.toString(), request));
        assertEquals(Result.ok(new CorrectExpenseCommand(GROUP, KEY, Result.ok(new FinancialRevision(255)), input)),
            ExpenseCommands.correct(GROUP.toString(), KEY.toString(), correction(TOKEN, request)));
        assertEquals(Result.ok(new CreateExpenseCommand(GROUP, new ExpenseInput(null, null, null, null, null, null))),
            ExpenseCommands.create(GROUP.toString(), EMPTY));
    }

    @Test
    void noncanonicalPathIdentifiersAreRejectedTogether() {
        for (String invalid : NONCANONICAL) {
            assertEquals(rejected("groupId"), ExpenseCommands.create(invalid, EMPTY));
            assertEquals(rejected("groupId"),
                ExpenseCommands.correct(invalid, KEY.toString(), correction(TOKEN, EMPTY)));
            assertEquals(rejected("expenseKey"),
                ExpenseCommands.correct(GROUP.toString(), invalid, correction(TOKEN, EMPTY)));
            assertEquals(rejected("groupId"), ExpenseCommands.remove(invalid, KEY.toString(), List.of(TOKEN)));
            assertEquals(rejected("expenseKey"), ExpenseCommands.remove(GROUP.toString(), invalid, List.of(TOKEN)));
            assertEquals(rejected("groupId", "expenseKey"),
                ExpenseCommands.correct(invalid, invalid, correction(null, EMPTY)));
            assertEquals(rejected("groupId", "expenseKey"), ExpenseCommands.remove(invalid, invalid, List.of()));
        }
    }

    @Test
    void unusableExpectedRevisionTravelsAsAFieldErrorInsteadOfRejectingTheRequest() {
        assertEquals(Result.ok(new FinancialRevision(Long.MAX_VALUE)), bothRoutes("7fffffffffffffff"));
        assertEquals(Result.ok(new FinancialRevision(1)), bothRoutes("0000000000000001"));
        for (String invalid : List.of("", "0000000000000000", "1", "255", "00000000000000FF", "8000000000000000",
                " 00000000000000ff", "00000000000000ff\n", "00000000000000ff,00000000000000ff")) {
            assertEquals(unusable("invalid"), code(bothRoutes(invalid)), invalid);
        }
        assertEquals(unusable("required"), code(correctionRevision(null)));
        assertEquals(unusable("required"), code(removalRevision(List.of())));
    }

    @Test
    void repeatedExpectedRevisionIsNotInterpretedEvenIfTheValuesAgree() {
        assertEquals(unusable("invalid"), code(removalRevision(List.of(TOKEN, TOKEN))));
        assertEquals(unusable("invalid"), code(removalRevision(List.of(TOKEN, "0000000000000001"))));
    }

    @Test
    void resultUsesTheCanonicalRevisionEncoding() {
        assertEquals(new MonetaryMutationResult(GROUP, KEY, "0000000100000000"),
            MonetaryMutationResult.of(new CommittedMutation(GROUP, KEY, new FinancialRevision(4294967296L))));
    }

    private static Result<FinancialRevision, ValidationError> bothRoutes(String token) {
        Result<FinancialRevision, ValidationError> body = correctionRevision(token);
        assertEquals(body, removalRevision(List.of(token)));
        return body;
    }

    private static Result<FinancialRevision, ValidationError> correctionRevision(String token) {
        return ExpenseCommands.correct(GROUP.toString(), KEY.toString(), correction(token, EMPTY))
            .fold(CorrectExpenseCommand::expectedRevision, errors -> {
                throw new AssertionError(errors);
            });
    }

    private static Result<FinancialRevision, ValidationError> removalRevision(List<String> values) {
        return ExpenseCommands.remove(GROUP.toString(), KEY.toString(), values)
            .fold(RemoveExpenseCommand::expectedRevision, errors -> {
                throw new AssertionError(errors);
            });
    }

    private static Result<FinancialRevision, String> code(Result<FinancialRevision, ValidationError> revision) {
        return revision.mapError(error -> error.field() + " " + error.code());
    }

    private static Result<FinancialRevision, String> unusable(String code) {
        return Result.err("expectedRevision " + code);
    }

    private static <T> Result<T, ValidationErrors> rejected(String... fields) {
        return Result.err(new ValidationErrors(Arrays.stream(fields)
            .map(field -> new ValidationError(field, "invalid", "Expected a canonical UUID.")).toList()));
    }

    private static CorrectExpenseRequest correction(String token, ExpenseRequest request) {
        return new CorrectExpenseRequest(token, request.name(), request.description(), request.totalAmountMinor(),
            request.splitStrategy(), request.participantIds(), request.allocations());
    }
}
