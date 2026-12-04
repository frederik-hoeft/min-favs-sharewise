package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.FinancialActorReader;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestScope;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/** Read snapshots and the current actor list on PostgreSQL, within one rollback-only segment. */
@Tag("integration")
class JooqFinancialActorReaderIT extends IntegrationTestBase {

    /** Canonical lexical order puts {@code 1…} first; Java's signed {@code UUID.compareTo} puts {@code 8…} first. */
    private static final UUID LOW = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID HIGH = UUID.fromString("80000000-0000-4000-8000-000000000001");

    @Test
    void currentActorsListsEveryRetainedActorOfTheGroupInCanonicalOrder() {
        runServiceTest(FinancialActorReader.class, (reads, scope) -> inSegment(scope, db -> {
            UUID group = seedRoot(db, GroupState.open, 0);
            UUID other = seedRoot(db, GroupState.open, 0);
            UUID removed = UUID.randomUUID();
            seedActor(db, group, HIGH, false);
            seedActor(db, group, LOW, false);
            seedActor(db, group, removed, true);
            UUID elsewhere = seedActor(db, other, UUID.randomUUID(), false);

            SnapshotRead<List<ActorReference>> read = reads.currentActors(group);

            assertEquals(Optional.of(new FinancialGroup(group, FinancialGroupState.OPEN, new FinancialRevision(0))),
                    read.root().group());
            FinancialView<List<ActorReference>> resolved = read.resolved().orElseThrow();
            assertEquals(new FinancialSnapshot(group, new FinancialRevision(0), FinancialGroupState.OPEN),
                    resolved.snapshot());
            // Canonical order is the lexical order of the lowercase spelling.
            List<ActorReference> expected = new ArrayList<>(List.of(
                    new ActorReference(LOW, MembershipState.ACTIVE),
                    new ActorReference(HIGH, MembershipState.ACTIVE),
                    new ActorReference(removed, MembershipState.REMOVED)));
            expected.sort(Comparator.comparing(reference -> reference.userId().toString()));
            assertEquals(expected, resolved.projection());
            assertEquals(List.of(new ActorReference(elsewhere, MembershipState.ACTIVE)),
                    reads.currentActors(other).resolved().orElseThrow().projection());
        }));
    }

    @Test
    void anActivatedGroupWithoutActorsIsAnEmptyResolution() {
        runServiceTest(FinancialActorReader.class, (reads, scope) -> inSegment(scope, db -> {
            UUID group = seedRoot(db, GroupState.open, 0);
            assertEquals(List.of(), reads.currentActors(group).resolved().orElseThrow().projection());
        }));
    }

    @Test
    void missingAndProvisioningRootsAreReportedWithoutAResolution() {
        runServiceTest(FinancialActorReader.class, (reads, scope) -> inSegment(scope, db -> {
            UUID provisioning = seedRoot(db, GroupState.provisioning, 0);
            seedActor(db, provisioning, UUID.randomUUID(), false);

            SnapshotRead<List<ActorReference>> pending = reads.currentActors(provisioning);
            assertEquals(Optional.of(new FinancialGroup(provisioning, FinancialGroupState.PROVISIONING,
                    new FinancialRevision(0))), pending.root().group());
            assertEquals(Optional.empty(), pending.resolved());

            SnapshotRead<List<ActorReference>> missing = reads.currentActors(UUID.randomUUID());
            assertEquals(Optional.empty(), missing.root().group());
            assertEquals(Optional.empty(), missing.resolved());
        }));
    }

    @Test
    void theCurrentLifecycleIsDerivedFromTheJournalAndEqualsTheRootState() {
        runServiceTest(FinancialActorReader.class, (reads, scope) -> inSegment(scope, db -> {
            UUID group = seedRoot(db, GroupState.closed, 2);
            UUID actor = seedActor(db, group, UUID.randomUUID(), false);
            seedExpense(db, group, 1, actor);
            seedTransition(db, group, 2, actor, GroupState.closed);

            FinancialSnapshot snapshot = reads.currentActors(group).resolved().orElseThrow().snapshot();

            assertEquals(new FinancialSnapshot(group, new FinancialRevision(2), FinancialGroupState.CLOSED), snapshot);
        }));
    }

    @Test
    void everyBoundResolvesToItsRevisionAndTheLifecycleAtIt() {
        runIntegrationTest(scope -> inSegment(scope, db -> {
            UUID group = seedRoot(db, GroupState.archived, 6);
            UUID actor = seedActor(db, group, UUID.randomUUID(), false);
            // Other subjects' entries must not affect the lifecycle; the entry at 3, after a closing, stands in
            // for the settlements a closed group permits, so a lookup that ignored the subject would yield open.
            seedExpense(db, group, 1, actor);
            seedTransition(db, group, 2, actor, GroupState.closed);
            seedExpense(db, group, 3, actor);
            seedTransition(db, group, 4, actor, GroupState.open);
            seedTransition(db, group, 5, actor, GroupState.closed);
            seedTransition(db, group, 6, actor, GroupState.archived);
            List<FinancialGroupState> expected = List.of(FinancialGroupState.OPEN, FinancialGroupState.OPEN,
                    FinancialGroupState.CLOSED, FinancialGroupState.CLOSED, FinancialGroupState.OPEN,
                    FinancialGroupState.CLOSED, FinancialGroupState.ARCHIVED);

            for (int revision = 0; revision <= 6; revision++) {
                SnapshotRead<String> read = snapshotAt(db, group, RevisionBound.at(new FinancialRevision(revision)));
                assertEquals(new FinancialSnapshot(group, new FinancialRevision(revision), expected.get(revision)),
                        read.resolved().orElseThrow().snapshot(), "bound " + revision);
                assertEquals("projection", read.resolved().orElseThrow().projection());
            }
            assertEquals(new FinancialSnapshot(group, new FinancialRevision(6), FinancialGroupState.ARCHIVED),
                    snapshotAt(db, group, RevisionBound.current()).resolved().orElseThrow().snapshot());

            SnapshotRead<String> beyond = snapshotAt(db, group, RevisionBound.at(new FinancialRevision(7)));
            assertEquals(Optional.of(new FinancialGroup(group, FinancialGroupState.ARCHIVED, new FinancialRevision(6))),
                    beyond.root().group());
            assertEquals(Optional.empty(), beyond.resolved());
            assertEquals(Optional.empty(), snapshotAt(db, group, RevisionBound.at(new FinancialRevision(Long.MAX_VALUE)))
                    .resolved());
        }));
    }

    @Test
    void theLifecycleOfOneGroupIgnoresTransitionsOfAnother() {
        runIntegrationTest(scope -> inSegment(scope, db -> {
            UUID group = seedRoot(db, GroupState.open, 1);
            UUID other = seedRoot(db, GroupState.closed, 1);
            seedExpense(db, group, 1, seedActor(db, group, UUID.randomUUID(), false));
            seedTransition(db, other, 1, seedActor(db, other, UUID.randomUUID(), false), GroupState.closed);

            assertEquals(FinancialGroupState.OPEN,
                    snapshotAt(db, group, RevisionBound.current()).resolved().orElseThrow().snapshot().state());
        }));
    }

    @Test
    void everyReadIsOneStatement() {
        runIntegrationTest(scope -> inSegment(scope, db -> {
            JooqStatementCapture capture = new JooqStatementCapture();
            FinancialActorReader reads = capturedBy(capture, scope);
            UUID ready = seedRoot(db, GroupState.open, 0);
            UUID provisioning = seedRoot(db, GroupState.provisioning, 0);
            for (int index = 0; index < 50; index++) {
                seedActor(db, ready, UUID.randomUUID(), index % 2 == 0);
            }

            List<Captured<SnapshotRead<List<ActorReference>>>> captured = List.of(
                    capture.run(() -> reads.currentActors(ready)),
                    capture.run(() -> reads.currentActors(provisioning)),
                    capture.run(() -> reads.currentActors(UUID.randomUUID())));

            assertEquals(50, captured.getFirst().value().resolved().orElseThrow().projection().size());
            for (Captured<SnapshotRead<List<ActorReference>>> read : captured) {
                assertEquals(1, read.sql().size(), () -> read.sql().size() + " statements: " + read.sql());
                assertTrue(read.sql().getFirst().startsWith("select"), read.sql().getFirst());
                assertFalse(read.sql().getFirst().contains("for update"), "A read takes no lock");
            }
        }));
    }

    @Test
    void rejectsNullArgumentsAndRequiresAnActiveSegment() {
        runServiceTest(FinancialActorReader.class, (reads, scope) -> {
            InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class,
                    () -> reads.currentActors(UUID.randomUUID()));
            assertTrue(failure.getCause() instanceof IllegalStateException, () -> String.valueOf(failure.getCause()));
            inSegment(scope, db -> assertThrows(NullPointerException.class, () -> reads.currentActors(null)));
        });
    }

    private static SnapshotRead<String> snapshotAt(DSLContext db, UUID group, RevisionBound bound) {
        Field<String> projection = DSL.inline("projection");
        return SnapshotQuery.at(bound).fetch(db, group, List.of(projection), (resolved, row) -> row.get(projection));
    }

    private static void inSegment(IntegrationTestScope scope, Consumer<DSLContext> work) {
        scope.resolve(Transactions.class).execute(() -> {
            work.accept(scope.resolve(JooqAccess.class).dsl());
            return TransactionOutcome.abstain(null);
        });
    }

    /** The production adapter on the segment's own connection, additionally observed by the capture. */
    private static FinancialActorReader capturedBy(JooqStatementCapture capture, IntegrationTestScope scope) {
        JooqAccess access = scope.resolve(JooqAccess.class);
        return new JooqFinancialActorReader(() -> access.dsl().configuration()
                .deriveAppending(new DefaultExecuteListenerProvider(capture)).dsl());
    }

    private static UUID seedRoot(DSLContext db, GroupState state, long revision) {
        UUID id = UUID.randomUUID();
        db.insertInto(GROUPS).set(GROUPS.ID, id).set(GROUPS.STATE, state).set(GROUPS.CURRENT_REVISION, revision)
                .execute();
        return id;
    }

    private static UUID seedActor(DSLContext db, UUID group, UUID user, boolean deleted) {
        db.insertInto(ACTORS).set(ACTORS.GROUP_ID, group).set(ACTORS.USER_ID, user).set(ACTORS.DELETED, deleted)
                .set(ACTORS.UPSTREAM_REVISION, 1L).execute();
        return user;
    }

    /** A complete expense creation at the revision: version, single share and journal entry. */
    private static void seedExpense(DSLContext db, UUID group, long revision, UUID payer) {
        UUID key = UUID.randomUUID();
        db.insertInto(EXPENSES).set(EXPENSES.GROUP_ID, group).set(EXPENSES.KEY, key).set(EXPENSES.REVISION, revision)
                .set(EXPENSES.PAYER_ID, payer).set(EXPENSES.NAME, "Expense " + revision)
                .set(EXPENSES.TOTAL_AMOUNT_MINOR, 100L).set(EXPENSES.SPLIT_STRATEGY, SplitStrategy.equal).execute();
        db.insertInto(ALLOCATIONS).set(ALLOCATIONS.GROUP_ID, group).set(ALLOCATIONS.EXPENSE_KEY, key)
                .set(ALLOCATIONS.EXPENSE_REVISION, revision).set(ALLOCATIONS.PARTICIPANT_ID, payer)
                .set(ALLOCATIONS.AMOUNT_MINOR, 100L).execute();
        db.insertInto(CHANGE_RECORDS).set(CHANGE_RECORDS.GROUP_ID, group).set(CHANGE_RECORDS.REVISION, revision)
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.expense).set(CHANGE_RECORDS.KIND, ChangeKind.create)
                .set(CHANGE_RECORDS.ACTOR_ID, payer).set(CHANGE_RECORDS.EXPENSE_KEY, key).execute();
    }

    private static void seedTransition(DSLContext db, UUID group, long revision, UUID actor, GroupState state) {
        db.insertInto(CHANGE_RECORDS).set(CHANGE_RECORDS.GROUP_ID, group).set(CHANGE_RECORDS.REVISION, revision)
                .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.group).set(CHANGE_RECORDS.KIND, ChangeKind.update)
                .set(CHANGE_RECORDS.ACTOR_ID, actor).set(CHANGE_RECORDS.NEW_STATE, state).execute();
    }
}
