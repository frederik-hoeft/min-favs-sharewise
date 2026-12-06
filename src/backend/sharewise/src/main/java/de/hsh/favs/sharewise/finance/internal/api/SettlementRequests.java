package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.settlement.SettlementCommands;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;

/** Wire requests and path conversion; semantic validation stays inside the admitted operation. */
final class SettlementRequests {
    private SettlementRequests() {}

    record Create(String senderId, String recipientId, BigInteger amountMinor) {}
    record Correct(String expectedRevision, BigInteger amountMinor) {}

    static Result<SettlementCommands.Create, ValidationErrors> create(String groupId, Create request) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        return errors.isEmpty() ? Result.ok(new SettlementCommands.Create(group.orElseThrow(), request.senderId(),
            request.recipientId(), request.amountMinor())) : Result.err(new ValidationErrors(errors));
    }

    static Result<SettlementCommands.Correct, ValidationErrors> correct(String groupId, String key, Correct request) {
        return withKey(groupId, key, (group, settlement) -> new SettlementCommands.Correct(group, settlement,
            ExpectedRevision.decode(request.expectedRevision(), "settlement"), request.amountMinor()));
    }

    static Result<SettlementCommands.Remove, ValidationErrors> remove(String groupId, String key, List<String> expected) {
        return withKey(groupId, key, (group, settlement) -> new SettlementCommands.Remove(group, settlement,
            ExpectedRevision.decode(expected, "settlement")));
    }

    private static <T> Result<T, ValidationErrors> withKey(String groupId, String key, BiFunction<UUID, UUID, T> command) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        Optional<UUID> settlement = PathIdentifiers.parse(PathIdentifiers.SETTLEMENT_KEY, key, errors);
        return errors.isEmpty() ? Result.ok(command.apply(group.orElseThrow(), settlement.orElseThrow()))
            : Result.err(new ValidationErrors(errors));
    }
}
