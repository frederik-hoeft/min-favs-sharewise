package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * Maps typed monetary mutation failures to problem responses; those shared with the read routes come
 * from {@link FinanceProblems}. Every text is fixed: no response repeats request values or describes
 * the group, its members or the expense.
 */
final class MonetaryProblems {

    private MonetaryProblems() {
    }

    /**
     * The problem response for a failure. Invalid input becomes the shared request validation failure
     * instead, which the global handler renders with field errors.
     */
    static ResponseEntity<ProblemDetail> response(MonetaryFailure failure) {
        return switch (failure) {
            case MonetaryFailure.NotAdmitted(GroupAuthorizationFailure cause) -> FinanceProblems.notAdmitted(cause);
            case MonetaryFailure.InvalidInput(ValidationErrors errors) -> throw RequestValidationException.from(errors);
            case MonetaryFailure.GroupNotReady() -> FinanceProblems.groupNotReady();
            case MonetaryFailure.GroupNotOpen() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_group_not_open",
                "Group Not Open", "The finances of this group are not open for changes.");
            case MonetaryFailure.ActorNotReady() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_actor_not_ready",
                "Actor Not Ready", "You or a participant are not known to the finances of this group yet.");
            case MonetaryFailure.ActorInactive() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_actor_inactive",
                "Actor Inactive", "You or a participant are no longer active in this group.");
            case MonetaryFailure.ExpenseNotFound() -> FinanceProblems.expenseNotFound();
            case MonetaryFailure.PayerRequired() -> ApiProblems.response(HttpStatus.FORBIDDEN, "finance_payer_required",
                "Payer Required", "Only the payer can change this expense.");
            case MonetaryFailure.GroupArchived() -> ApiProblems.response(HttpStatus.CONFLICT, "finance_group_archived",
                "Group Archived", "The finances of this group are archived and cannot be changed.");
            case MonetaryFailure.SettlementNotFound() -> FinanceProblems.settlementNotFound();
            case MonetaryFailure.SettlementPartyRequired() -> ApiProblems.response(HttpStatus.FORBIDDEN,
                "finance_settlement_party_required", "Settlement Party Required",
                "Only the sender or recipient can change this settlement.");
            case MonetaryFailure.SettlementVersionConflict() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_settlement_version_conflict", "Settlement Version Conflict",
                "The settlement has changed since you last read it.");
            case MonetaryFailure.ExpenseVersionConflict() -> ApiProblems.response(HttpStatus.CONFLICT,
                "finance_expense_version_conflict", "Expense Version Conflict",
                "The expense has changed since you last read it.");
        };
    }
}
