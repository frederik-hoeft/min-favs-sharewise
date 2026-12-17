package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/** A complete immutable report of a transfer, including its terminal deletion version. */
public record SettlementVersion(UUID groupId, UUID key, FinancialRevision revision, UUID senderId,
        UUID recipientId, ExpenseAmount amount, boolean deleted) {

    public SettlementVersion {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(revision, "revision").requirePositive();
        Objects.requireNonNull(senderId, "senderId");
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(amount, "amount");
        if (senderId.equals(recipientId)) {
            throw new IllegalArgumentException("Settlement parties must be distinct");
        }
        if (amount.value() == 0) {
            throw new IllegalArgumentException("Settlement amount must be positive");
        }
    }

    public boolean isParty(UUID actorId) {
        return senderId.equals(actorId) || recipientId.equals(actorId);
    }

    public SettlementVersion correctedAt(FinancialRevision next, ExpenseAmount correctedAmount) {
        requireSuccessor(next);
        return new SettlementVersion(groupId, key, next, senderId, recipientId, correctedAmount, false);
    }

    public SettlementVersion tombstoneAt(FinancialRevision next) {
        requireSuccessor(next);
        return new SettlementVersion(groupId, key, next, senderId, recipientId, amount, true);
    }

    private void requireSuccessor(FinancialRevision next) {
        if (deleted) {
            throw new IllegalStateException("Settlement version is already deleted: " + key);
        }
        if (Objects.requireNonNull(next, "next").compareTo(revision) <= 0) {
            throw new IllegalArgumentException("Successor must follow revision " + revision.value());
        }
    }
}
