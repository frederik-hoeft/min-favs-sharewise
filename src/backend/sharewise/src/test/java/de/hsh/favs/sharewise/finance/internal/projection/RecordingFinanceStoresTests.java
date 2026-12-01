package de.hsh.favs.sharewise.finance.internal.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The recording segment owner reproduces the production segment disposition it substitutes. */
class RecordingFinanceStoresTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID USER = UUID.fromString("20000000-0000-0000-0000-000000000001");

    private final RecordingFinanceStores stores = new RecordingFinanceStores();

    @Test
    void committingARollbackOnlySegmentFailsLikeSpringTransactionsAndRestoresTheStartState() {
        FinancialGroup seeded = new FinancialGroup(GROUP, FinancialGroupState.PROVISIONING, new FinancialRevision(6));
        stores.seedRoot(seeded);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> stores.transactions().execute(() -> {
                    stores.groups().activate(stores.groups().ensureAndLock(GROUP));
                    stores.actors().insert(new FinancialActor(GROUP, USER, MembershipState.ACTIVE, 1));
                    stores.transactions().markRollbackOnly();
                    return TransactionOutcome.commit("must not be returned");
                }));

        assertEquals("Cannot commit a rollback-only transaction segment", failure.getMessage());
        assertEquals(List.of("begin", "groups.ensureAndLock", "groups.activate", "actors.insert", "failed"),
                stores.journal());
        assertEquals(Optional.of(seeded), stores.root(GROUP));
        assertEquals(0, stores.actorCount());
    }

    @Test
    void findStatesIsGroupLocalAndRequiresTheRootLock() {
        UUID otherGroup = UUID.fromString("10000000-0000-0000-0000-000000000002");
        UUID removed = UUID.fromString("20000000-0000-0000-0000-000000000002");
        UUID elsewhere = UUID.fromString("20000000-0000-0000-0000-000000000003");
        for (UUID group : List.of(GROUP, otherGroup)) {
            stores.seedRoot(new FinancialGroup(group, FinancialGroupState.OPEN, new FinancialRevision(0)));
        }
        stores.seedActor(new FinancialActor(GROUP, USER, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, removed, MembershipState.REMOVED, 2));
        stores.seedActor(new FinancialActor(otherGroup, elsewhere, MembershipState.ACTIVE, 1));
        Set<UUID> users = Set.of(USER, removed, elsewhere);

        assertThrows(IllegalStateException.class, () -> stores.actors().findStates(GROUP, users));
        assertThrows(IllegalStateException.class, () -> stores.transactions().execute(() ->
                TransactionOutcome.abstain(stores.actors().findStates(GROUP, users))));
        stores.resetJournal();
        assertEquals(Map.of(USER, MembershipState.ACTIVE, removed, MembershipState.REMOVED),
                stores.transactions().execute(() -> {
                    stores.groups().lockExisting(GROUP);
                    return TransactionOutcome.abstain(stores.actors().findStates(GROUP, users));
                }));
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "ABSTAIN"), stores.journal());
    }
}
