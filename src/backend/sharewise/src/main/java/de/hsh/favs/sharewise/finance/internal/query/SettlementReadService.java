package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Reads of a group's effective Settlements at a revision bound, following the {@link FinancialReadProtocol}.
 * A member is admitted whether or not Finance knows an actor for them.
 */
@Component
@Scope("operation")
public class SettlementReadService {

    private final FinancialReadProtocol protocol;
    private final SettlementReader reads;
    private final JournalReader journal;

    SettlementReadService(FinancialReadProtocol protocol, SettlementReader reads, JournalReader journal) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    /** Every effective Settlement at the bound, newest change first, with the actors they refer to. */
    public Result<FinancialView<SettlementList>, FinancialReadFailure> list(GroupReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(), caller -> reads.settlements(query.groupId(), query.bound(), caller),
                Result::ok);
    }

    /**
     * The effective version of the Settlement at the bound; not found if it has none
     * there, including after its removal.
     */
    public Result<FinancialView<SettlementDetail>, FinancialReadFailure> detail(SettlementReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(),
                caller -> reads.settlement(query.groupId(), query.settlementKey(), query.bound(), caller),
                found -> Result.fromOptional(found, FinancialReadFailure.SettlementNotFound::new));
    }

    /** Journal entries of this report at the bound, including the complete deletion version. */
    public Result<FinancialView<Journal>, FinancialReadFailure> history(SettlementReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(), caller -> journal.settlementHistory(query.groupId(), query.settlementKey(),
                query.bound()), journal -> journal.entries().isEmpty()
                        ? Result.err(new FinancialReadFailure.SettlementNotFound())
                        : Result.ok(journal));
    }
}
