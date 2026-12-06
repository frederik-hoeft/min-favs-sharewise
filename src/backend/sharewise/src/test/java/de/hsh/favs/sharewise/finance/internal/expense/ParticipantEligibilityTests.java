package de.hsh.favs.sharewise.finance.internal.expense;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** EXM-O03 and EXM-O05: who may participate in a created or corrected expense. */
class ParticipantEligibilityTests {

    private static final UUID ACTIVE = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID OTHER_ACTIVE = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID FORMER = UUID.fromString("20000000-0000-4000-8000-000000000003");
    private static final UUID OTHER_FORMER = UUID.fromString("20000000-0000-4000-8000-000000000004");
    /** Without a state in this group, like the actor of another group. */
    private static final UUID UNKNOWN = UUID.fromString("20000000-0000-4000-8000-000000000005");

    private static final Map<UUID, MembershipState> STATES = Map.of(ACTIVE, MembershipState.ACTIVE,
        OTHER_ACTIVE, MembershipState.ACTIVE, FORMER, MembershipState.REMOVED, OTHER_FORMER, MembershipState.REMOVED);

    @Test
    void creationRequiresEveryParticipantToBeActive() {
        assertEquals(ParticipantEligibility.ELIGIBLE, creation(ACTIVE, OTHER_ACTIVE));
        assertEquals(ParticipantEligibility.INACTIVE, creation(ACTIVE, FORMER));
        assertEquals(ParticipantEligibility.NOT_READY, creation(ACTIVE, UNKNOWN));
    }

    @Test
    void participantsOfThePrecedingVersionStayOrLeaveWhateverTheirState() {
        Set<UUID> preceding = Set.of(ACTIVE, FORMER, OTHER_FORMER);
        assertEquals(ParticipantEligibility.ELIGIBLE, correction(preceding, ACTIVE, FORMER, OTHER_FORMER));
        assertEquals(ParticipantEligibility.ELIGIBLE, correction(preceding, FORMER, OTHER_FORMER));
        assertEquals(ParticipantEligibility.ELIGIBLE, correction(preceding, ACTIVE));
    }

    @Test
    void onlyParticipantsThePrecedingVersionDidNotHaveMustBeActive() {
        assertEquals(Set.of(ACTIVE, UNKNOWN), ParticipantEligibility.mustBeActive(Set.of(ACTIVE, UNKNOWN), Set.of()));
        assertEquals(Set.of(UNKNOWN), ParticipantEligibility.mustBeActive(Set.of(FORMER, UNKNOWN),
            Set.of(FORMER, OTHER_FORMER)));
        assertEquals(Set.of(), ParticipantEligibility.mustBeActive(Set.of(FORMER), Set.of(FORMER, ACTIVE)));
    }

    @Test
    void introducedParticipantsMustBeActive() {
        Set<UUID> preceding = Set.of(ACTIVE, FORMER);
        assertEquals(ParticipantEligibility.ELIGIBLE, correction(preceding, ACTIVE, FORMER, OTHER_ACTIVE));
        assertEquals(ParticipantEligibility.INACTIVE, correction(preceding, ACTIVE, FORMER, OTHER_FORMER));
        assertEquals(ParticipantEligibility.NOT_READY, correction(preceding, ACTIVE, FORMER, UNKNOWN));
    }

    @Test
    void formerParticipantDroppedByThePrecedingVersionCannotBeAddedAgain() {
        Set<UUID> first = Set.of(ACTIVE, FORMER);
        Set<UUID> second = Set.of(ACTIVE);
        assertEquals(ParticipantEligibility.ELIGIBLE, ParticipantEligibility.of(second, first, STATES));
        assertEquals(ParticipantEligibility.INACTIVE, ParticipantEligibility.of(first, second, STATES));
    }

    @Test
    void unknownTakesPrecedenceOverInactiveInAnyOrder() {
        assertEquals(ParticipantEligibility.NOT_READY, creation(FORMER, UNKNOWN, ACTIVE));
        assertEquals(ParticipantEligibility.NOT_READY, creation(UNKNOWN, FORMER, ACTIVE));
        assertEquals(ParticipantEligibility.INACTIVE, creation(FORMER, ACTIVE));
        assertEquals(ParticipantEligibility.INACTIVE, creation(ACTIVE, FORMER));
    }

    private static ParticipantEligibility creation(UUID... requested) {
        return correction(Set.of(), requested);
    }

    /** Iterates the participants in the given order. */
    private static ParticipantEligibility correction(Set<UUID> preceding, UUID... requested) {
        return ParticipantEligibility.of(new LinkedHashSet<>(List.of(requested)), preceding, STATES);
    }
}
