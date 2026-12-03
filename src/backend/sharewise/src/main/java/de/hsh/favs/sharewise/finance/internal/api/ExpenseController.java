package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.CommittedExpense;
import de.hsh.favs.sharewise.finance.internal.expense.CorrectExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.expense.CreateExpenseCommand;
import de.hsh.favs.sharewise.finance.internal.expense.ExpenseCorrectionService;
import de.hsh.favs.sharewise.finance.internal.expense.ExpenseCreationService;
import de.hsh.favs.sharewise.finance.internal.expense.ExpenseFailure;
import de.hsh.favs.sharewise.finance.internal.expense.ExpenseRemovalService;
import de.hsh.favs.sharewise.finance.internal.expense.RemoveExpenseCommand;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Creation, correction and removal of expenses.
 *
 * <p>Route admission requires a verified primary IAM bearer before a handler runs. Each handler
 * rejects a noncanonical path identifier, then dispatches exactly one operation through the request's
 * ingress; membership evidence, input validation and every state-dependent decision belong to that
 * operation, in the order of the failure table. The controller only converts requests and maps
 * results. Every response of these routes is non-cacheable: successes say so here, and problem
 * responses through the API security chain's default headers or their own protocol writers.
 */
@RestController
@ApiAccess
@RequestMapping(ExpenseController.EXPENSES)
final class ExpenseController {

    static final String EXPENSES = "/api/finance/v1/groups/{groupId}/expenses";

    private static final String EXPECTED_REVISION = "expectedRevision";

    private final OperationIngressDispatcher ingress;

    ExpenseController(OperationIngressDispatcher ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(@PathVariable String groupId, @RequestBody ExpenseRequest request) {
        CreateExpenseCommand command = valid(ExpenseCommands.create(groupId, request));
        Result<CommittedExpense, ExpenseFailure> result =
            ingress.dispatch(ExpenseCreationService.class, service -> service.create(command));
        return result.fold(expense -> ResponseEntity.created(location(expense)).cacheControl(CacheControl.noStore())
            .body(ExpenseMutationResult.of(expense)), ExpenseProblems::response);
    }

    @PutMapping(value = "/{expenseKey}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> correct(@PathVariable String groupId, @PathVariable String expenseKey,
            @RequestBody CorrectExpenseRequest request) {
        CorrectExpenseCommand command = valid(ExpenseCommands.correct(groupId, expenseKey, request));
        return acknowledged(ingress.dispatch(ExpenseCorrectionService.class, service -> service.correct(command)));
    }

    /**
     * Reads the raw query values: a list-typed parameter would split a single value at commas, so a
     * repeated parameter could not be told apart from one containing a comma. The parameters of a
     * DELETE are its query parameters only, because the application disables Spring's form content
     * filter ({@code spring.mvc.formcontent.filter.enabled}); a form-encoded body is ignored.
     */
    @DeleteMapping("/{expenseKey}")
    ResponseEntity<?> remove(@PathVariable String groupId, @PathVariable String expenseKey,
            @RequestParam MultiValueMap<String, String> parameters) {
        List<String> expectedRevision = parameters.getOrDefault(EXPECTED_REVISION, List.of());
        RemoveExpenseCommand command = valid(ExpenseCommands.remove(groupId, expenseKey, expectedRevision));
        return acknowledged(ingress.dispatch(ExpenseRemovalService.class, service -> service.remove(command)));
    }

    private static ResponseEntity<?> acknowledged(Result<CommittedExpense, ExpenseFailure> result) {
        return result.fold(expense -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ExpenseMutationResult.of(expense)), ExpenseProblems::response);
    }

    /** The expense resource that P4.3a makes readable, derived from this controller's route. */
    private static URI location(CommittedExpense expense) {
        return UriComponentsBuilder.fromPath(EXPENSES).pathSegment("{expenseKey}")
            .buildAndExpand(expense.groupId(), expense.key()).toUri();
    }

    private static <T> T valid(Result<T, ValidationErrors> command) {
        return command.fold(value -> value, errors -> {
            throw RequestValidationException.from(errors);
        });
    }
}
