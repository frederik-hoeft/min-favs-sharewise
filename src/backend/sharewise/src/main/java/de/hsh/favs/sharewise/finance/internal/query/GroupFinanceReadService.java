package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.shared.result.Result;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Group-wide Finance reads, each following the {@link FinancialReadProtocol}: the complete journal at
 * a revision bound, exact balances and the current actors. A member is admitted whether or not Finance knows an actor
 * for them.
 */
@Component
@Scope("operation")
public class GroupFinanceReadService {

    private final FinancialReadProtocol protocol;
    private final FinancialActorReader reads;
    private final JournalReader journal;
    private final BalanceReader balanceReader;

    GroupFinanceReadService(FinancialReadProtocol protocol, FinancialActorReader reads, JournalReader journal,
            BalanceReader balanceReader) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.balanceReader = Objects.requireNonNull(balanceReader, "balanceReader");
    }

    /** Exact monetary positions and totals at the resolved revision. */
    public Result<FinancialView<Balances>, FinancialReadFailure> balances(GroupReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(), caller -> balanceReader.balances(query.groupId(), query.bound(), caller),
            Result::ok);
    }

    /** Every journal entry from the resolved revision down to one, newest first. */
    public Result<FinancialView<Journal>, FinancialReadFailure> journal(GroupReadQuery query) {
        Objects.requireNonNull(query, "query");
        return protocol.read(query.groupId(), caller -> journal.journal(query.groupId(), query.bound()), Result::ok);
    }

    /**
     * Every retained actor with its current state, at the current head and state. The read takes no
     * bound, so it is never above the head.
     */
    public Result<FinancialView<List<ActorReference>>, FinancialReadFailure> actors(UUID groupId) {
        Objects.requireNonNull(groupId, "groupId");
        return protocol.read(groupId, caller -> reads.currentActors(groupId), Result::ok);
    }
}
