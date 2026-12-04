package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Inputs, stored versions and result accessors shared by the expense operation tests. */
final class ExpenseTestValues {

    private ExpenseTestValues() {
    }

    static CommittedMutation success(Result<CommittedMutation, MonetaryFailure> result) {
        return result.fold(committed -> committed, failure -> {
            throw new AssertionError("Unexpected failure: " + failure);
        });
    }

    static MonetaryFailure failure(Result<CommittedMutation, MonetaryFailure> result) {
        return result.fold(committed -> {
            throw new AssertionError("Unexpected success: " + committed);
        }, failure -> failure);
    }

    /** The field and code of each reported error, in order. */
    static List<String> fieldErrors(Result<CommittedMutation, MonetaryFailure> result) {
        if (!(failure(result) instanceof MonetaryFailure.InvalidInput(ValidationErrors errors))) {
            throw new AssertionError("Expected invalid input: " + result);
        }
        List<String> reported = new ArrayList<>();
        for (ValidationError error : errors.errors()) {
            reported.add(error.field() + ":" + error.code());
        }
        return reported;
    }

    static ExpenseInput equal(long total, List<UUID> participants) {
        return equal("Lunch", null, total, participants);
    }

    static ExpenseInput equal(String name, String description, long total, List<UUID> participants) {
        List<String> ids = new ArrayList<>(participants.size());
        for (UUID participant : participants) {
            ids.add(participant.toString());
        }
        return new ExpenseInput(name, description, integer(total), "equal", ids, null);
    }

    static ExpenseInput fixed(long total, List<Allocation> shares) {
        List<ExpenseInput.Share> requested = new ArrayList<>(shares.size());
        for (Allocation share : shares) {
            requested.add(new ExpenseInput.Share(share.participantId().toString(), integer(share.amount().value())));
        }
        return new ExpenseInput("Lunch", null, integer(total), "fixed", null, requested);
    }

    /** A stored live version named "Lunch" without description. */
    static ExpenseVersion version(UUID group, UUID key, long revision, UUID payer, SplitStrategy strategy,
            List<Allocation> shares) {
        long total = 0;
        for (Allocation share : shares) {
            total += share.amount().value();
        }
        return new ExpenseVersion(group, key, new FinancialRevision(revision), payer, "Lunch", null,
                new ExpenseAmount(Math.toIntExact(total)), strategy, false, shares);
    }

    static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    static BigInteger integer(long value) {
        return BigInteger.valueOf(value);
    }
}
