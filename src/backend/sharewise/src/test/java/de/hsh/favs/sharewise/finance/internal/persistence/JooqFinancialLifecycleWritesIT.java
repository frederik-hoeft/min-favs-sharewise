package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.LifecycleChange;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestScope;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * The lifecycle write contracts of the root store and the ledger (P5.3 D4, D5, LC-09) within one
 * rollback-only segment: the state change of an advanced root and its single {@code group} journal
 * entry, and every snapshot or state contradiction rejected before anything is written.
 */
@Tag("integration")
class JooqFinancialLifecycleWritesIT extends IntegrationTestBase {

    @Test
    void closeAndReopenChangeTheStateAndRecordOneGroupEntryEach() {
        runServiceTest(FinancialLedgerStore.class, (ledger, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            UUID admin = actor(scope, root.id());
            FinancialGroupStore groups = scope.resolve(FinancialGroupStore.class);

            FinancialGroup closed = groups.transition(groups.advanceRevision(root), FinancialGroupState.CLOSED);
            assertEquals(new FinancialGroup(root.id(), FinancialGroupState.CLOSED, new FinancialRevision(1)), closed);
            ledger.append(closed, admin, new LifecycleChange(root.id(), closed.currentRevision(), closed.state()));
            FinancialGroup reopened = groups.transition(groups.advanceRevision(closed), FinancialGroupState.OPEN);
            ledger.append(reopened, admin, new LifecycleChange(root.id(), reopened.currentRevision(), reopened.state()));

            assertEquals(GroupState.open, db.select(GROUPS.STATE).from(GROUPS).where(GROUPS.ID.eq(root.id()))
                    .fetchSingle(GROUPS.STATE));
            assertEquals(2L, db.select(GROUPS.CURRENT_REVISION).from(GROUPS).where(GROUPS.ID.eq(root.id()))
                    .fetchSingle(GROUPS.CURRENT_REVISION));
            List<ChangeRecordsRecord> entries = db.selectFrom(CHANGE_RECORDS)
                    .where(CHANGE_RECORDS.GROUP_ID.eq(root.id())).orderBy(CHANGE_RECORDS.REVISION).fetch();
            assertEquals(List.of(1L, 2L), entries.stream().map(ChangeRecordsRecord::getRevision).toList());
            assertEquals(List.of(GroupState.closed, GroupState.open),
                    entries.stream().map(ChangeRecordsRecord::getNewState).toList());
            for (ChangeRecordsRecord entry : entries) {
                assertEquals(ChangeSubject.group, entry.getSubject());
                assertEquals(ChangeKind.update, entry.getKind());
                assertEquals(admin, entry.getActorId());
                assertNull(entry.getExpenseKey());
                assertNull(entry.getSettlementKey());
            }
        }));
    }

    @Test
    void transitionRejectsProvisioningUnchangedAndStaleSnapshotsBeforeWriting() {
        runServiceTest(FinancialGroupStore.class, (groups, scope) -> inSegment(scope, db -> {
            FinancialGroup provisioning = groups.ensureAndLock(UUID.randomUUID());
            assertTranslated(IllegalArgumentException.class,
                    () -> groups.transition(provisioning, FinancialGroupState.OPEN));
            FinancialGroup root = groups.activate(provisioning);
            FinancialGroup advanced = groups.advanceRevision(root);
            assertTranslated(IllegalArgumentException.class,
                    () -> groups.transition(advanced, FinancialGroupState.PROVISIONING));
            assertTranslated(IllegalArgumentException.class, () -> groups.transition(advanced, FinancialGroupState.OPEN));
            // The stored root moved on to revision 1, so the unadvanced snapshot is stale.
            assertTranslated(IllegalStateException.class, () -> groups.transition(root, FinancialGroupState.CLOSED));
            FinancialGroup foreign = new FinancialGroup(UUID.randomUUID(), FinancialGroupState.OPEN,
                    advanced.currentRevision());
            assertTranslated(IllegalStateException.class, () -> groups.transition(foreign, FinancialGroupState.CLOSED));
            assertEquals(GroupState.open, db.select(GROUPS.STATE).from(GROUPS).where(GROUPS.ID.eq(root.id()))
                    .fetchSingle(GROUPS.STATE));
        }));
    }

    @Test
    void lifecycleEntriesNeverContradictTheStoredRoot() {
        runServiceTest(FinancialLedgerStore.class, (ledger, scope) -> inSegment(scope, db -> {
            FinancialGroup root = openRoot(scope);
            UUID admin = actor(scope, root.id());
            FinancialGroup advanced = scope.resolve(FinancialGroupStore.class).advanceRevision(root);
            FinancialRevision one = advanced.currentRevision();
            // Not transitioned: the snapshot is still open, the entry claims closed.
            assertTranslated(IllegalArgumentException.class, () -> ledger.append(advanced, admin,
                    new LifecycleChange(root.id(), one, FinancialGroupState.CLOSED)));
            // A fabricated closed snapshot while the stored root is still open.
            FinancialGroup fabricated = new FinancialGroup(root.id(), FinancialGroupState.CLOSED, one);
            assertTranslated(IllegalStateException.class, () -> ledger.append(fabricated, admin,
                    new LifecycleChange(root.id(), one, FinancialGroupState.CLOSED)));
            // A revision the root has not allocated.
            FinancialGroup ahead = new FinancialGroup(root.id(), FinancialGroupState.OPEN, one.next());
            assertTranslated(IllegalArgumentException.class, () -> ledger.append(ahead, admin,
                    new LifecycleChange(root.id(), one.next(), FinancialGroupState.OPEN)));
            assertEquals(0, db.fetchCount(CHANGE_RECORDS, CHANGE_RECORDS.GROUP_ID.eq(root.id())));
        }));
    }

    @Test
    void transitionRequiresAnActiveSegment() {
        runServiceTest(FinancialGroupStore.class, (groups, scope) -> {
            FinancialGroup open = new FinancialGroup(UUID.randomUUID(), FinancialGroupState.OPEN, new FinancialRevision(1));
            InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class,
                    () -> groups.transition(open, FinancialGroupState.CLOSED));
            assertEquals("No active logical transaction segment",
                    assertInstanceOf(IllegalStateException.class, failure.getCause()).getMessage());
        });
    }

    private static FinancialGroup openRoot(IntegrationTestScope scope) {
        FinancialGroupStore roots = scope.resolve(FinancialGroupStore.class);
        return roots.activate(roots.ensureAndLock(UUID.randomUUID()));
    }

    private static UUID actor(IntegrationTestScope scope, UUID groupId) {
        UUID user = UUID.randomUUID();
        scope.resolve(FinancialActorStore.class).insert(new FinancialActor(groupId, user, MembershipState.ACTIVE, 1));
        return user;
    }

    private static void inSegment(IntegrationTestScope scope, Consumer<DSLContext> work) {
        scope.resolve(Transactions.class).execute(() -> {
            work.accept(scope.resolve(JooqAccess.class).dsl());
            return TransactionOutcome.abstain(null);
        });
    }

    /** The real {@code @Repository} proxy translates argument and state exceptions, keeping the original cause. */
    private static void assertTranslated(Class<? extends RuntimeException> expected, Executable operation) {
        InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class, operation);
        assertInstanceOf(expected, failure.getCause());
    }
}
