package de.hsh.favs.sharewise.messaging;

import java.util.Objects;

/**
 * Delivery decision returned by {@link ProjectionDeliveryService} (D1, D5).
 */
public sealed interface DeliveryDecision
        permits DeliveryDecision.Acknowledge, DeliveryDecision.RetryTransient, DeliveryDecision.DeadLetter {

    record Acknowledge(int httpStatus, String outcome) implements DeliveryDecision {
        public Acknowledge {
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    record RetryTransient(Integer httpStatus, String reason) implements DeliveryDecision {
        public RetryTransient {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record DeadLetter(Integer httpStatus, String reason) implements DeliveryDecision {
        public DeadLetter {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
