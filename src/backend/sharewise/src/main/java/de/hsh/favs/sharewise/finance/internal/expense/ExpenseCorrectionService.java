package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Replaces the complete content of an expense, following the {@link ExpenseMutationProtocol}. Under
 * the root lock, the caller must have paid the latest version and expected exactly that version.
 * Participants of that version may stay in any state; every other participant must be active. If
 * strategy, total and split input are equivalent to that version, its stored shares are kept
 * exactly; otherwise they are calculated from the request. Key and payer never change.
 */
@Component
@Scope("operation")
public class ExpenseCorrectionService {

    private final ExpenseMutationProtocol protocol;
    private final ExpenseTermsFactory terms = new ExpenseTermsFactory();

    ExpenseCorrectionService(ExpenseMutationProtocol protocol) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
    }

    public Result<CommittedExpense, ExpenseFailure> correct(CorrectExpenseCommand command) {
        Objects.requireNonNull(command, "command");
        UUID key = command.expenseKey();
        return protocol.mutate(command.groupId(),
                () -> terms.correctionFrom(command.expectedRevision(), command.input()),
                (group, correction) -> protocol.editableVersion(group, key, correction.expectedRevision())
                        .flatMap(latest -> {
                            ExpenseSplit preceding = ExpenseSplit.storedIn(latest);
                            ExpenseSplit requested = correction.terms().split();
                            Optional<ExpenseFailure> ineligible = protocol.ineligibleParticipants(group,
                                    requested.participants(), preceding.participants());
                            if (ineligible.isPresent()) {
                                return Result.err(ineligible.get());
                            }
                            ExpenseTerms stored = correction.terms().withSplit(requested.retaining(preceding));
                            return Result.ok(revision -> new ExpenseChange(
                                    stored.versionAt(latest.groupId(), key, revision, latest.payerId()),
                                    ChangeKind.UPDATE));
                        }));
    }
}
