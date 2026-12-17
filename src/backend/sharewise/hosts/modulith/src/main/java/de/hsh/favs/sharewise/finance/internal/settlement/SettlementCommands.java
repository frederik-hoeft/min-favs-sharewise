package de.hsh.favs.sharewise.finance.internal.settlement;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.math.BigInteger;
import java.util.Objects;
import java.util.UUID;

/** Decoded monetary commands; semantic field errors are handled only after scoped admission. */
public final class SettlementCommands {
    private SettlementCommands() {}

    public record Create(UUID groupId, String senderId, String recipientId, BigInteger amountMinor) {
        public Create { Objects.requireNonNull(groupId, "groupId"); }
    }

    public record Correct(UUID groupId, UUID key, Result<FinancialRevision, ValidationError> expectedRevision,
            BigInteger amountMinor) {
        public Correct {
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(expectedRevision, "expectedRevision");
        }
    }

    public record Remove(UUID groupId, UUID key, Result<FinancialRevision, ValidationError> expectedRevision) {
        public Remove {
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(expectedRevision, "expectedRevision");
        }
    }
}
