package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.query.FinancialReadFailure;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.function.Function;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * Answers the Finance read routes in the order of the failure table: a rejected request before its
 * operation runs, then the operation's own outcome. A success is the view's wire body, sent with
 * {@code Cache-Control: no-store}; problem responses keep the API security chain's non-cacheable
 * defaults. Every text is fixed and repeats nothing from the request or the group.
 */
final class FinancialReadResponses {

    private FinancialReadResponses() {
    }

    /**
     * Runs the operation for an accepted request and answers with its outcome.
     *
     * @param request the converted request; a rejection never reaches the operation
     * @param operation the read, dispatched through the request's ingress
     * @param body the wire body of a successful read
     */
    static <Q, T> ResponseEntity<?> answer(Result<Q, FinancialReadRequests.Rejection> request,
            Function<Q, Result<FinancialView<T>, FinancialReadFailure>> operation,
            Function<FinancialView<T>, ?> body) {
        return request.fold(query -> operation.apply(query).<ResponseEntity<?>>fold(
            view -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body.apply(view)),
            FinancialReadResponses::failure), FinancialReadResponses::rejected);
    }

    /**
     * The answer to a request rejected before its operation. Invalid identifiers become the shared
     * request validation failure, which the global handler renders with field errors.
     */
    static ResponseEntity<ProblemDetail> rejected(FinancialReadRequests.Rejection rejection) {
        return switch (rejection) {
            case FinancialReadRequests.Rejection.InvalidIdentifiers(ValidationErrors errors) ->
                throw RequestValidationException.from(errors);
            case FinancialReadRequests.Rejection.InvalidRevision() -> invalidRevision();
        };
    }

    static ResponseEntity<ProblemDetail> failure(FinancialReadFailure failure) {
        return switch (failure) {
            case FinancialReadFailure.NotAdmitted(GroupAuthorizationFailure cause) ->
                FinanceProblems.notAdmitted(cause);
            case FinancialReadFailure.GroupNotReady() -> FinanceProblems.groupNotReady();
            case FinancialReadFailure.RevisionAboveHead() -> invalidRevision();
            case FinancialReadFailure.ExpenseNotFound() -> FinanceProblems.expenseNotFound();
            case FinancialReadFailure.SettlementNotFound() -> FinanceProblems.settlementNotFound();
        };
    }

    /** One answer for a malformed bound and one above the head; only an admitted member can get the latter. */
    private static ResponseEntity<ProblemDetail> invalidRevision() {
        return ApiProblems.response(HttpStatus.BAD_REQUEST, "finance_invalid_revision", "Invalid Revision",
            "The requested financial revision is invalid.");
    }
}
