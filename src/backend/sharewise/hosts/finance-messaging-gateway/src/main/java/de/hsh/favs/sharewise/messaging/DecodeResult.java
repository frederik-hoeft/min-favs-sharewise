package de.hsh.favs.sharewise.messaging;

import java.util.Objects;

/**
 * Typed outcome of {@link StrictGroupFactDecoder#decode(IncomingGroupMessage)}.
 */
public sealed interface DecodeResult permits DecodeResult.Decoded, DecodeResult.Invalid {

    record Decoded(GroupFact fact) implements DecodeResult {
        public Decoded {
            Objects.requireNonNull(fact, "fact");
        }
    }

    record Invalid(String reason) implements DecodeResult {
        public Invalid {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
