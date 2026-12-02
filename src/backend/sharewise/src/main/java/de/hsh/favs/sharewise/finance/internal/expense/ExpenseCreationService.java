package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Records an expense that the caller paid, following the {@link ExpenseMutationProtocol}. Under the
 * root lock, every participant must be an active actor of the group; then the expense receives a
 * new key, and its first version and {@code create} journal entry are committed at the next revision.
 */
@Component
@Scope("operation")
public class ExpenseCreationService {

    private final ExpenseMutationProtocol protocol;
    private final FinancialHistoryStore history;
    private final ExpenseTermsFactory terms = new ExpenseTermsFactory();

    ExpenseCreationService(ExpenseMutationProtocol protocol, FinancialHistoryStore history) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.history = Objects.requireNonNull(history, "history");
    }

    public Result<CommittedExpense, ExpenseFailure> create(CreateExpenseCommand command) {
        Objects.requireNonNull(command, "command");
        return protocol.mutate(command.groupId(), () -> terms.createFrom(command.input()), (group, accepted) -> {
            Optional<ExpenseFailure> ineligible =
                    protocol.ineligibleParticipants(group, participants(accepted), Set.of());
            if (ineligible.isPresent()) {
                return Result.err(ineligible.get());
            }
            UUID key = history.newExpenseKey();
            return Result.ok(revision -> new ExpenseChange(
                    accepted.versionAt(group.root().id(), key, revision, group.caller()), ChangeKind.CREATE));
        });
    }

    private static Set<UUID> participants(ExpenseTerms accepted) {
        Set<UUID> participants = new HashSet<>();
        for (Allocation share : accepted.split().shares()) {
            participants.add(share.participantId());
        }
        return participants;
    }
}
