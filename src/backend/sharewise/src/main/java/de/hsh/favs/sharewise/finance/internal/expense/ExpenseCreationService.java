package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Records an expense that the caller paid, following the {@link MonetaryMutationProtocol}. Under the
 * root lock, every participant must be an active actor of the group; then the expense receives a
 * new UUIDv7 key from the shared generator, and its first version and {@code create} journal entry are
 * committed at the next revision. The history store rejects a key that already exists.
 */
@Component
@Scope("operation")
public class ExpenseCreationService {

    private final MonetaryMutationProtocol protocol;
    private final ExpenseMutationRules rules;
    private final UuidV7Generator keys;
    private final ExpenseTermsFactory terms = new ExpenseTermsFactory();

    ExpenseCreationService(MonetaryMutationProtocol protocol, ExpenseMutationRules rules, UuidV7Generator keys) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.rules = Objects.requireNonNull(rules, "rules");
        this.keys = Objects.requireNonNull(keys, "keys");
    }

    public Result<CommittedMutation, MonetaryFailure> create(CreateExpenseCommand command) {
        Objects.requireNonNull(command, "command");
        return protocol.mutate(command.groupId(), () -> terms.createFrom(command.input()), (group, accepted) -> {
            Optional<MonetaryFailure> ineligible =
                    rules.creationFailure(group, accepted.split().participants());
            if (ineligible.isPresent()) {
                return Result.err(ineligible.get());
            }
            UUID key = keys.generate();
            return Result.ok(revision -> new ExpenseChange(
                    accepted.versionAt(group.root().id(), key, revision, group.caller()), ChangeKind.CREATE));
        });
    }
}
