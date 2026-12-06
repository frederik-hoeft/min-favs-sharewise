package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.query.ExpenseReadQuery;
import de.hsh.favs.sharewise.finance.internal.query.GroupReadQuery;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SettlementReadQuery;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.util.MultiValueMap;

/**
 * Converts read requests into queries. Only what the request alone decides is checked here, before
 * the operation and therefore before admission: the canonical spelling of the path identifiers, then
 * the syntax of the revision bound. Neither reveals anything about the group. Whether a bound lies
 * above the head depends on the group and is decided by the operation after admission.
 */
final class FinancialReadRequests {

    static final String MAX_REVISION = "maxRevision";

    private FinancialReadRequests() {
    }

    /** Why a read request was rejected before its operation. */
    sealed interface Rejection {

        /** A noncanonical path identifier, reported with all others as field errors. */
        record InvalidIdentifiers(ValidationErrors errors) implements Rejection {
        }

        /** A bound that is not one canonical revision token: empty, malformed, out of domain or repeated. */
        record InvalidRevision() implements Rejection {
        }
    }

    /**
     * All values of the bound in the query, read from the raw parameters: a list-typed parameter would
     * split a single value at commas, so a repeated parameter could not be told apart from one
     * containing a comma.
     */
    static List<String> maxRevision(MultiValueMap<String, String> parameters) {
        return parameters.getOrDefault(MAX_REVISION, List.of());
    }

    /** @param maxRevision all values of the query parameter, so that a repeated one is detected */
    static Result<GroupReadQuery, Rejection> group(String groupId, List<String> maxRevision) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        return query(errors, maxRevision, bound -> new GroupReadQuery(group.orElseThrow(), bound));
    }

    /** @param maxRevision all values of the query parameter, so that a repeated one is detected */
    static Result<ExpenseReadQuery, Rejection> expense(String groupId, String expenseKey, List<String> maxRevision) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        Optional<UUID> key = PathIdentifiers.parse(PathIdentifiers.EXPENSE_KEY, expenseKey, errors);
        return query(errors, maxRevision, bound -> new ExpenseReadQuery(group.orElseThrow(), key.orElseThrow(), bound));
    }

    /** A Settlement detail or history query; the same bound rules apply as for Expenses. */
    static Result<SettlementReadQuery, Rejection> settlement(String groupId, String settlementKey, List<String> maxRevision) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        Optional<UUID> key = PathIdentifiers.parse(PathIdentifiers.SETTLEMENT_KEY, settlementKey, errors);
        return query(errors, maxRevision, bound -> new SettlementReadQuery(group.orElseThrow(), key.orElseThrow(), bound));
    }

    /** The group of a read that takes no bound; its query parameters are ignored like unknown ones. */
    static Result<UUID, Rejection> unbounded(String groupId) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        return errors.isEmpty() ? Result.ok(group.orElseThrow()) : identifiers(errors);
    }

    private static <Q> Result<Q, Rejection> query(List<ValidationError> errors, List<String> maxRevision,
            Function<RevisionBound, Q> query) {
        return errors.isEmpty() ? bound(maxRevision).map(query) : identifiers(errors);
    }

    private static Result<RevisionBound, Rejection> bound(List<String> values) {
        return switch (values.size()) {
            case 0 -> Result.ok(RevisionBound.current());
            case 1 -> decode(values.getFirst());
            default -> Result.err(new Rejection.InvalidRevision());
        };
    }

    /** Zero is a valid bound: the activated group before its first change. */
    private static Result<RevisionBound, Rejection> decode(String token) {
        try {
            return Result.ok(RevisionBound.at(FinancialRevisionCodec.decode(token)));
        } catch (IllegalArgumentException noncanonical) {
            return Result.err(new Rejection.InvalidRevision());
        }
    }

    private static <Q> Result<Q, Rejection> identifiers(List<ValidationError> errors) {
        return Result.err(new Rejection.InvalidIdentifiers(new ValidationErrors(errors)));
    }
}
