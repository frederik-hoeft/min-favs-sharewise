package de.hsh.favs.sharewise.finance.internal.settlement;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.validation.CanonicalUuid;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Validated terms for a report or amount correction; no persistence or authorization. */
final class SettlementTerms {
    private SettlementTerms() {}

    record Creation(UUID senderId, UUID recipientId, ExpenseAmount amount) {}
    record Correction(FinancialRevision expectedRevision, ExpenseAmount amount) {}

    static Result<Creation, ValidationErrors> create(SettlementCommands.Create command) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> sender = party("senderId", command.senderId(), errors);
        Optional<UUID> recipient = party("recipientId", command.recipientId(), errors);
        if (sender.isPresent() && sender.equals(recipient)) {
            errors.add(new ValidationError("recipientId", "invalid", "Sender and recipient must be distinct."));
        }
        Optional<ExpenseAmount> amount = amount(command.amountMinor(), errors);
        return errors.isEmpty() ? Result.ok(new Creation(sender.orElseThrow(), recipient.orElseThrow(), amount.orElseThrow()))
            : Result.err(new ValidationErrors(errors));
    }

    static Result<Correction, ValidationErrors> correct(SettlementCommands.Correct command) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<FinancialRevision> revision = positiveRevision(command.expectedRevision()).fold(Optional::of, error -> {
            errors.add(error);
            return Optional.empty();
        });
        Optional<ExpenseAmount> amount = amount(command.amountMinor(), errors);
        return errors.isEmpty() ? Result.ok(new Correction(revision.orElseThrow(), amount.orElseThrow()))
            : Result.err(new ValidationErrors(errors));
    }

    static Result<FinancialRevision, ValidationErrors> removal(SettlementCommands.Remove command) {
        return positiveRevision(command.expectedRevision()).mapError(error -> new ValidationErrors(List.of(error)));
    }

    private static Result<FinancialRevision, ValidationError> positiveRevision(
            Result<FinancialRevision, ValidationError> expected) {
        return expected.flatMap(revision -> revision.value() > 0 ? Result.ok(revision)
            : Result.err(new ValidationError("expectedRevision", "invalid", "Expected a single positive revision token.")));
    }

    private static Optional<UUID> party(String field, String raw, List<ValidationError> errors) {
        Optional<UUID> id = CanonicalUuid.parse(raw);
        if (id.isEmpty()) {
            errors.add(new ValidationError(field, raw == null ? "required" : "invalid", "Select a valid party."));
        }
        return id;
    }

    private static Optional<ExpenseAmount> amount(BigInteger raw, List<ValidationError> errors) {
        if (raw == null) {
            errors.add(new ValidationError("amountMinor", "required", "Enter the settlement amount."));
            return Optional.empty();
        }
        Optional<ExpenseAmount> amount = ExpenseAmount.tryFromMoney(Money.ofMinor(raw))
            .fold(Optional::of, issue -> Optional.<ExpenseAmount>empty()).filter(value -> value.value() > 0);
        if (amount.isEmpty()) {
            errors.add(new ValidationError("amountMinor", "out_of_range",
                "Enter a positive amount of at most " + ExpenseAmount.MAX_VALUE + " cents."));
        }
        return amount;
    }
}
