package de.hsh.favs.sharewise.finance.internal.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The allowed lifecycle transitions (specification D3, LC-01; archival P5.3b). */
class LifecyclePolicyTests {

    @Test
    void closeReopenAndArchivalAreTheAvailableTransitions() {
        assertEquals(Optional.empty(), LifecyclePolicy.check(FinancialGroupState.OPEN, FinancialGroupState.CLOSED));
        assertEquals(Optional.empty(), LifecyclePolicy.check(FinancialGroupState.CLOSED, FinancialGroupState.OPEN));
        for (FinancialGroupState state : new FinancialGroupState[] {FinancialGroupState.OPEN, FinancialGroupState.CLOSED}) {
            assertEquals(Optional.of(new LifecycleFailure.InvalidTransition()), LifecyclePolicy.check(state, state),
                "A no-op is not a transition");
            assertEquals(Optional.empty(), LifecyclePolicy.check(state, FinancialGroupState.ARCHIVED),
                "Archival is available from open and closed; its other conditions belong to the operation");
        }
    }

    @ParameterizedTest
    @EnumSource(value = FinancialGroupState.class, names = {"OPEN", "CLOSED", "ARCHIVED"})
    void anArchivedGroupHasNoTransitions(FinancialGroupState target) {
        assertEquals(Optional.of(new LifecycleFailure.GroupArchived()),
            LifecyclePolicy.check(FinancialGroupState.ARCHIVED, target));
    }

    @ParameterizedTest
    @EnumSource(FinancialGroupState.class)
    void provisioningIsNeitherSourceNorTarget(FinancialGroupState other) {
        assertThrows(IllegalArgumentException.class, () -> LifecyclePolicy.check(FinancialGroupState.PROVISIONING, other));
        assertThrows(IllegalArgumentException.class, () -> LifecyclePolicy.check(other, FinancialGroupState.PROVISIONING));
    }
}
