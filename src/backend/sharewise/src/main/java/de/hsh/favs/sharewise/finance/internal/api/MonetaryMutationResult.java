package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import java.util.UUID;

/** Wire acknowledgment of a committed creation, correction or removal. */
record MonetaryMutationResult(UUID groupId, UUID key, String revision) {

    static MonetaryMutationResult of(CommittedMutation mutation) {
        return new MonetaryMutationResult(mutation.groupId(), mutation.key(),
            FinancialRevisionCodec.encode(mutation.revision()));
    }
}
