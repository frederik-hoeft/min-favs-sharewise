package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Reads of a group's expenses at a revision bound, each following the {@link FinancialReadProtocol}:
 * the effective expenses, the effective version of one expense with its shares, and the journal
 * entries of one expense. A member is admitted whether or not Finance knows an actor for them.
 */
@Component
@Scope("operation")
public class ExpenseReadService {

    private final FinancialReadProtocol protocol;
    private final ExpenseReader reads;
    private final JournalReader journal;

    ExpenseReadService(FinancialReadProtocol protocol, ExpenseReader reads, JournalReader journal) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    /** Every effective expense at the bound, newest change first, with the actors they refer to. */
    public Result<FinancialView<ExpenseList>, FinancialReadFailure> list(GroupReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(), caller -> reads.expenses(query.groupId(), query.bound(), caller),
                Result::ok);
    }

    /**
     * The effective version of the expense at the bound with its shares; not found if it has none
     * there, including after its removal.
     */
    public Result<FinancialView<ExpenseDetail>, FinancialReadFailure> detail(ExpenseReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(),
                caller -> reads.expense(query.groupId(), query.expenseKey(), query.bound(), caller),
                found -> Result.fromOptional(found, FinancialReadFailure.ExpenseNotFound::new));
    }

    /**
     * The journal entries of the expense at or before the bound, newest first, with the group's
     * snapshot; not found before its creation. Once created, the history remains, including the removal.
     */
    public Result<FinancialView<Journal>, FinancialReadFailure> history(ExpenseReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(), caller -> journal.expenseHistory(query.groupId(), query.expenseKey(),
                query.bound()), journal -> journal.entries().isEmpty()
                        ? Result.err(new FinancialReadFailure.ExpenseNotFound())
                        : Result.ok(journal));
    }
}
