package de.hsh.favs.sharewise.finance.internal.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseDetail;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseList;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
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

    @Test
    void currentActorsNeedsASegmentButNoLockAndResolvesOnlyReadyRoots() {
        UUID provisioning = UUID.fromString("10000000-0000-0000-0000-000000000002");
        UUID removed = UUID.fromString("00000000-0000-0000-0000-000000000002");
        FinancialGroup closed = new FinancialGroup(GROUP, FinancialGroupState.CLOSED, new FinancialRevision(3));
        stores.seedRoot(closed);
        stores.seedRoot(new FinancialGroup(provisioning, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        stores.seedActor(new FinancialActor(GROUP, USER, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, removed, MembershipState.REMOVED, 2));

        assertThrows(IllegalStateException.class, () -> stores.actorReader().currentActors(GROUP));
        SnapshotRead<List<ActorReference>> read = stores.transactions().execute(() ->
                TransactionOutcome.abstain(stores.actorReader().currentActors(GROUP)));

        assertEquals(Optional.of(closed), read.root().group());
        assertEquals(Optional.of(new FinancialView<>(
                new FinancialSnapshot(GROUP, new FinancialRevision(3), FinancialGroupState.CLOSED),
                List.of(new ActorReference(removed, MembershipState.REMOVED),
                        new ActorReference(USER, MembershipState.ACTIVE)))), read.resolved());
        assertEquals(Optional.empty(), stores.transactions().execute(() ->
                TransactionOutcome.abstain(stores.actorReader().currentActors(provisioning))).resolved());
        assertEquals(Optional.empty(), stores.transactions().execute(() -> TransactionOutcome.abstain(
                stores.actorReader().currentActors(UUID.randomUUID()))).root().group());
    }

    @Test
    void expenseReadsSelectEffectiveVersionsAtTheBoundAndResolveOnlyBoundsWithinTheHead() {
        UUID key = UUID.fromString("30000000-0000-0000-0000-000000000001");
        UUID other = UUID.fromString("30000000-0000-0000-0000-000000000002");
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(3)));
        stores.seedActor(new FinancialActor(GROUP, USER, MembershipState.ACTIVE, 1));
        ExpenseVersion created = version(key, new FinancialRevision(1));
        stores.seedVersion(created, ChangeKind.CREATE);
        stores.seedVersion(version(other, new FinancialRevision(2)), ChangeKind.CREATE);
        stores.seedVersion(created.tombstoneAt(new FinancialRevision(3)), ChangeKind.DELETE);

        assertThrows(IllegalStateException.class, () -> stores.expenseReader().expenses(GROUP, RevisionBound.current(), USER));
        SnapshotRead<ExpenseList> atTwo = read(() -> stores.expenseReader().expenses(GROUP, at(2), USER));
        assertEquals(List.of(new FinancialRevision(2), new FinancialRevision(1)), atTwo.resolved().orElseThrow()
                .projection().items().stream().map(item -> item.change().revision()).toList());
        assertEquals(List.of(new ActorReference(USER, MembershipState.ACTIVE)),
                atTwo.resolved().orElseThrow().projection().actors());
        assertEquals(new FinancialRevision(2), atTwo.resolved().orElseThrow().snapshot().revision());

        ExpenseDetail detail = read(() -> stores.expenseReader().expense(GROUP, key, at(1), USER)).resolved().orElseThrow()
                .projection().orElseThrow();
        assertEquals(new ChangeMetadata(USER, new FinancialRevision(1), RecordingFinanceStores.RECORDED_AT),
                detail.expense().change());
        assertEquals(created.shares(), detail.shares());
        // The removal at 3 leaves no effective version, and the earlier live version is not substituted.
        assertEquals(Optional.empty(), read(() -> stores.expenseReader().expense(GROUP, key, RevisionBound.current(), USER))
                .resolved().orElseThrow().projection());
        assertEquals(Optional.empty(), read(() -> stores.expenseReader().expenses(GROUP, at(4), USER)).resolved());
        assertEquals(List.of("begin", "reads.expenses", "ABSTAIN", "begin", "reads.expense", "ABSTAIN", "begin",
                "reads.expense", "ABSTAIN", "begin", "reads.expenses", "ABSTAIN"), stores.journal());
    }

    @Test
    void journalReadsReturnExactPayloadsNewestFirstAndRequireACompleteJournal() {
        UUID key = UUID.fromString("30000000-0000-0000-0000-000000000001");
        UUID other = UUID.fromString("30000000-0000-0000-0000-000000000002");
        UUID gap = UUID.fromString("10000000-0000-0000-0000-000000000003");
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(3)));
        stores.seedRoot(new FinancialGroup(gap, FinancialGroupState.OPEN, new FinancialRevision(1)));
        stores.seedActor(new FinancialActor(GROUP, USER, MembershipState.ACTIVE, 1));
        ExpenseVersion created = version(key, new FinancialRevision(1));
        stores.seedVersion(created, ChangeKind.CREATE);
        stores.seedVersion(version(other, new FinancialRevision(2)), ChangeKind.CREATE);
        stores.seedVersion(created.tombstoneAt(new FinancialRevision(3)), ChangeKind.DELETE);

        Journal journal = read(() -> stores.journalReader().journal(GROUP, RevisionBound.current())).resolved()
                .orElseThrow().projection();
        assertEquals(List.of(new FinancialRevision(3), new FinancialRevision(2), new FinancialRevision(1)),
                journal.entries().stream().map(entry -> entry.change().revision()).toList());
        assertEquals(new ExpenseJournalEntry(new ChangeMetadata(USER, new FinancialRevision(3),
                RecordingFinanceStores.RECORDED_AT), ChangeKind.DELETE, new ExpenseJournalEntry.Payload(key, "Pizza",
                USER, new ExpenseAmount(10))), journal.entries().getFirst());
        assertEquals(List.of(new FinancialRevision(1)), read(() -> stores.journalReader().expenseHistory(GROUP, key, at(2)))
                .resolved().orElseThrow().projection().entries().stream().map(entry -> entry.change().revision())
                .toList());
        assertEquals(List.of(), read(() -> stores.journalReader().expenseHistory(GROUP, UUID.randomUUID(),
                RevisionBound.current())).resolved().orElseThrow().projection().entries());
        assertThrows(IllegalStateException.class, () -> read(() -> stores.journalReader().journal(gap, RevisionBound.current())));
    }

    private <T> T read(Supplier<T> read) {
        return stores.transactions().execute(() -> TransactionOutcome.abstain(read.get()));
    }

    private static RevisionBound at(long revision) {
        return RevisionBound.at(new FinancialRevision(revision));
    }

    @Test
    void advancingRequiresTheLockAndTheCurrentSnapshotAndRollsBackWithTheSegment() {
        FinancialGroup open = new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(4));
        stores.seedRoot(open);

        assertThrows(IllegalStateException.class, () -> stores.transactions().execute(() ->
                TransactionOutcome.commit(stores.groups().advanceRevision(open))));
        assertThrows(IllegalArgumentException.class, () -> stores.transactions().execute(() -> {
            stores.groups().lockExisting(GROUP);
            return TransactionOutcome.commit(stores.groups().advanceRevision(
                    new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(3))));
        }));
        FinancialGroup advanced = stores.transactions().execute(() -> TransactionOutcome.rollback(
                stores.groups().advanceRevision(stores.groups().lockExisting(GROUP).group().orElseThrow())));

        assertEquals(new FinancialRevision(5), advanced.currentRevision());
        assertEquals(Optional.of(open), stores.root(GROUP));
    }

    @Test
    void appendEnforcesTheAdvancedSnapshotAndKeyLifecycleAndRollsBackWithTheSegment() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, new FinancialRevision(0)));
        UUID key = UUID.fromString("30000000-0000-0000-0000-000000000001");

        ExpenseVersion created = stores.transactions().execute(() -> {
            FinancialGroup advanced = stores.groups().advanceRevision(
                    stores.groups().lockExisting(GROUP).group().orElseThrow());
            ExpenseVersion version = version(key, advanced.currentRevision());
            stores.history().append(advanced, USER, new ExpenseChange(version, ChangeKind.CREATE));
            return TransactionOutcome.commit(version);
        });
        assertEquals(List.of(created), stores.versions());
        assertEquals(List.of(new RecordingFinanceStores.ChangeRecord(GROUP, new FinancialRevision(1),
                ChangeKind.CREATE, USER, key)), stores.changeRecords());

        // Not advanced: the root is still at revision 1.
        assertThrows(IllegalArgumentException.class, () -> stores.transactions().execute(() -> {
            FinancialGroup root = stores.groups().lockExisting(GROUP).group().orElseThrow();
            stores.history().append(root, USER, new ExpenseChange(created.tombstoneAt(new FinancialRevision(2)),
                    ChangeKind.DELETE));
            return TransactionOutcome.commit(null);
        }));
        assertThrows(IllegalStateException.class, () -> appendAtNextRevision(version(key, new FinancialRevision(2)),
                ChangeKind.CREATE));
        assertThrows(IllegalStateException.class, () -> appendAtNextRevision(
                version(UUID.fromString("30000000-0000-0000-0000-000000000002"), new FinancialRevision(2)),
                ChangeKind.UPDATE));
        appendAtNextRevision(created.tombstoneAt(new FinancialRevision(2)), ChangeKind.DELETE);
        assertThrows(IllegalStateException.class, () -> appendAtNextRevision(version(key, new FinancialRevision(3)),
                ChangeKind.UPDATE));

        assertThrows(IllegalStateException.class, () -> stores.transactions().execute(() -> {
            FinancialGroup advanced = stores.groups().advanceRevision(
                    stores.groups().lockExisting(GROUP).group().orElseThrow());
            stores.history().append(advanced, USER, new ExpenseChange(
                    version(UUID.fromString("30000000-0000-0000-0000-000000000003"), advanced.currentRevision()),
                    ChangeKind.CREATE));
            throw new IllegalStateException("after append");
        }));
        assertEquals(2, stores.versions().size());
        assertEquals(2, stores.changeRecords().size());
        assertEquals(new FinancialRevision(2), stores.root(GROUP).orElseThrow().currentRevision());
    }

    private void appendAtNextRevision(ExpenseVersion version, ChangeKind kind) {
        stores.transactions().execute(() -> {
            FinancialGroup advanced = stores.groups().advanceRevision(
                    stores.groups().lockExisting(GROUP).group().orElseThrow());
            stores.history().append(advanced, USER, new ExpenseChange(version, kind));
            return TransactionOutcome.commit(null);
        });
    }

    private static ExpenseVersion version(UUID key, FinancialRevision revision) {
        return new ExpenseVersion(GROUP, key, revision, USER, "Pizza", null, new ExpenseAmount(10),
                SplitStrategy.EQUAL, false, List.of(new Allocation(USER, new ExpenseAmount(10))));
    }
}
