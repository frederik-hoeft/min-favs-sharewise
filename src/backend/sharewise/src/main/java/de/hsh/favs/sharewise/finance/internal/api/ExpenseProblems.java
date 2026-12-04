package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.expense.ExpenseFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * Maps typed expense mutation failures to problem responses; those shared with the read routes come
 * from {@link FinanceProblems}. Every text is fixed: no response repeats request values or describes
 * the group, its members or the expense.
 */
final class ExpenseProblems {

    private ExpenseProblems() {
    }

    /**
     * The problem response for a failure. Invalid input becomes the shared request validation failure
     * instead, which the global handler renders with field errors.
     */
    static ResponseEntity<ProblemDetail> response(ExpenseFailure failure) {
        return switch (failure) {
            case ExpenseFailure.NotAdmitted(GroupAuthorizationFailure cause) -> FinanceProblems.notAdmitted(cause);
            case ExpenseFailure.InvalidInput(ValidationErrors errors) -> throw RequestValidationException.from(errors);
            case ExpenseFailure.GroupNotReady() -> FinanceProblems.groupNotReady();
            case ExpenseFailure.GroupNotOpen() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_group_not_open",
                "Group Not Open", "The finances of this group are not open for changes.");
            case ExpenseFailure.ActorNotReady() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_actor_not_ready",
                "Actor Not Ready", "You or a participant are not known to the finances of this group yet.");
            case ExpenseFailure.ActorInactive() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_actor_inactive",
                "Actor Inactive", "You or a participant are no longer active in this group.");
            case ExpenseFailure.ExpenseNotFound() -> FinanceProblems.expenseNotFound();
            case ExpenseFailure.PayerRequired() -> ApiProblems.response(HttpStatus.FORBIDDEN, "finance_payer_required",
                "Payer Required", "Only the payer can change this expense.");
            case ExpenseFailure.VersionConflict() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_expense_version_conflict", "Expense Version Conflict",
                "The expense has changed since you last read it.");
        };
    }
}
