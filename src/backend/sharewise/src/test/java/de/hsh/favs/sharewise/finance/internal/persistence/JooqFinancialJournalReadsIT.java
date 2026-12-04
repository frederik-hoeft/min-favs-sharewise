package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadStore;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.GroupJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.finance.internal.query.SettlementJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestScope;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import java.sql.Connection;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * The group journal and the Expense history on PostgreSQL (QRY-T10 to T12 at store level): complete
 * descending prefixes with payloads from exactly the referenced versions, the key restriction, and the
 * completeness check, each read in one statement within one rollback-only segment.
 */
@Tag("integration")
class JooqFinancialJournalReadsIT extends IntegrationTestBase {

    private static final UUID PAYER = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final UUID AUTHOR = UUID.fromString("a0000000-0000-4000-8000-000000000001");
    private static final UUID A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000001");

    @Test
    void theJournalIsTheCompletePrefixWithExactPayloadsAtEveryBound() {
        History history = new History();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(history::seed);
            inSegment(scope, () -> {
                for (int revision = 0; revision <= History.HEAD; revision++) {
                    FinancialView<Journal> read = reads.journal(history.group, at(revision)).resolved()
                            .orElseThrow();
                    assertEquals(new FinancialSnapshot(history.group, new FinancialRevision(revision),
                            History.stateAt(revision)), read.snapshot(), "bound " + revision);
                    assertEquals(history.entriesAt(revision, null), read.projection().entries(), "bound " + revision);
                }
                assertEquals(history.entriesAt(History.HEAD, null), reads.journal(history.group,
                        RevisionBound.current()).resolved().orElseThrow().projection().entries());
            });
        });
    }

    @Test
    void anExpenseHistoryHoldsOnlyThatKeysEntriesAndTheGroupSnapshot() {
        History history = new History();
        UUID other = UUID.randomUUID();
        UUID foreignKey = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                history.seed(connection);
                FinanceTestFixture.seedRoot(connection, other, FinancialGroupState.OPEN, 1);
                FinanceTestFixture.seedActor(connection, new FinancialActor(other, A, MembershipState.ACTIVE, 1));
                FinanceTestFixture.seedExpense(connection, version(other, foreignKey, 1, A, "Foreign",
                        List.of(share(A, 5))), ChangeKind.CREATE);
            });
            inSegment(scope, () -> {
                for (int revision = 0; revision <= History.HEAD; revision++) {
                    for (UUID key : List.of(history.key, history.otherKey)) {
                        FinancialView<Journal> read = reads.expenseHistory(history.group, key, at(revision))
                                .resolved().orElseThrow();
                        // The snapshot is the group's, even when the key's latest entry is older.
                        assertEquals(new FinancialSnapshot(history.group, new FinancialRevision(revision),
                                History.stateAt(revision)), read.snapshot());
                        assertEquals(history.entriesAt(revision, key), read.projection().entries(),
                                key + " at " + revision);
                    }
                }
                // Before creation, at and after the removal.
                assertEquals(List.of(), entryRevisions(reads.expenseHistory(history.group, history.key, at(1))));
                assertEquals(List.of(7L, 6L, 5L, 2L), entryRevisions(reads.expenseHistory(history.group,
                        history.key, at(7))));
                assertEquals(List.of(7L, 6L, 5L, 2L), entryRevisions(reads.expenseHistory(history.group,
                        history.key, RevisionBound.current())));
                assertEquals(List.of(), entryRevisions(reads.expenseHistory(history.group, UUID.randomUUID(),
                        RevisionBound.current())));
                assertEquals(List.of(), entryRevisions(reads.expenseHistory(history.group, foreignKey,
                        RevisionBound.current())));
            });
        });
    }

    @Test
    void aJournalWithAGapFailsWhileTheCompletePrefixBelowItIsReadable() {
        UUID group = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 3);
                FinanceTestFixture.seedActor(connection, new FinancialActor(group, A, MembershipState.ACTIVE, 1));
                FinanceTestFixture.seedExpense(connection, version(group, UUID.randomUUID(), 1, A, "First",
                        List.of(share(A, 1))), ChangeKind.CREATE);
                // Revision 2 has no entry.
                FinanceTestFixture.seedExpense(connection, version(group, key, 3, A, "Third", List.of(share(A, 3))),
                        ChangeKind.CREATE);
            });
            inSegment(scope, () -> {
                assertIncomplete(() -> reads.journal(group, RevisionBound.current()));
                assertIncomplete(() -> reads.journal(group, at(2)));
                assertEquals(List.of(1L), entryRevisions(reads.journal(group, at(1))));
                // An entity history has no completeness requirement.
                assertEquals(List.of(3L), entryRevisions(reads.expenseHistory(group, key, RevisionBound.current())));
            });
        });
    }

    /** Identical logical keys in two subjects and another group must not mix their histories. */
    @Test
    void mixedJournalAndRestrictedPrefixesUseExactlyTheReferencedVersions() {
        UUID group = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        OffsetDateTime recorded = OffsetDateTime.parse("2026-12-03T10:15:30.123456Z");
        SettlementVersion first = new SettlementVersion(group, key, new FinancialRevision(2), A, B,
            new ExpenseAmount(50), false);
        SettlementVersion corrected = first.correctedAt(new FinancialRevision(5), new ExpenseAmount(75));
        SettlementVersion removed = corrected.tombstoneAt(new FinancialRevision(6));
        runServiceTest(FinancialReadStore.class, (unused, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.CLOSED, 6);
                FinanceTestFixture.seedRoot(connection, elsewhere, FinancialGroupState.OPEN, 1);
                for (UUID id : List.of(group, elsewhere)) {
                    FinanceTestFixture.seedActor(connection, new FinancialActor(id, A, MembershipState.ACTIVE, 1));
                    FinanceTestFixture.seedActor(connection, new FinancialActor(id, B, MembershipState.ACTIVE, 1));
                }
                FinanceTestFixture.seedExpense(connection, version(group, key, 1, A, "First", List.of(share(A, 1))),
                    ChangeKind.CREATE);
                FinanceTestFixture.seedSettlement(connection, first, ChangeKind.CREATE, A, recorded);
                FinanceTestFixture.seedExpense(connection, version(group, key, 3, A, "Third", List.of(share(A, 3))),
                    ChangeKind.UPDATE);
                FinanceTestFixture.seedTransition(connection, group, 4, A, FinancialGroupState.CLOSED, recorded);
                FinanceTestFixture.seedSettlement(connection, corrected, ChangeKind.UPDATE, B, recorded.plusSeconds(1));
                FinanceTestFixture.seedSettlement(connection, removed, ChangeKind.DELETE, A, recorded.plusSeconds(2));
                FinanceTestFixture.seedSettlement(connection, new SettlementVersion(elsewhere, key, new FinancialRevision(1),
                    A, B, new ExpenseAmount(99), false), ChangeKind.CREATE, A, recorded);
            });
            JooqStatementCapture capture = new JooqStatementCapture();
            FinancialReadStore reads = capturedBy(capture, scope);
            inSegment(scope, () -> {
                List<JournalEntry> settlementEntries = List.of(
                    new SettlementJournalEntry(new ChangeMetadata(A, new FinancialRevision(6), recorded.plusSeconds(2).toInstant()),
                        ChangeKind.DELETE, new SettlementPayload(key, A, B, new ExpenseAmount(75))),
                    new SettlementJournalEntry(new ChangeMetadata(B, new FinancialRevision(5), recorded.plusSeconds(1).toInstant()),
                        ChangeKind.UPDATE, new SettlementPayload(key, A, B, new ExpenseAmount(75))),
                    new SettlementJournalEntry(new ChangeMetadata(A, new FinancialRevision(2), recorded.toInstant()),
                        ChangeKind.CREATE, new SettlementPayload(key, A, B, new ExpenseAmount(50))));
                for (int revision = 0; revision <= 6; revision++) {
                    long maximum = revision;
                    RevisionBound bound = at(revision);
                    Captured<SnapshotRead<Journal>> complete = capture.run(() -> reads.journal(group, bound));
                    Captured<SnapshotRead<Journal>> restricted = capture.run(() -> reads.settlementHistory(group, key, bound));
                    for (Captured<SnapshotRead<Journal>> read : List.of(complete, restricted)) {
                        assertEquals(1, read.sql().size());
                        assertFalse(read.sql().getFirst().contains("for update"));
                    }
                    assertEquals(revision, complete.value().resolved().orElseThrow().projection().entries().size());
                    List<JournalEntry> expected = settlementEntries.stream()
                        .filter(entry -> entry.change().revision().compareTo(new FinancialRevision(maximum)) <= 0).toList();
                    assertEquals(expected, restricted.value().resolved().orElseThrow().projection().entries());
                    assertEquals(expected, complete.value().resolved().orElseThrow().projection().entries().stream()
                        .filter(SettlementJournalEntry.class::isInstance).toList());
                }
                assertEquals(List.of(3L, 1L), entryRevisions(reads.expenseHistory(group, key, RevisionBound.current())));
                assertEquals(List.of(6L, 5L, 2L), entryRevisions(reads.settlementHistory(group, key, RevisionBound.current())));
                assertEquals(List.of(1L), entryRevisions(reads.settlementHistory(elsewhere, key, RevisionBound.current())));
                assertEquals(List.of(), entryRevisions(reads.settlementHistory(group, UUID.randomUUID(), RevisionBound.current())));
            });
        });
    }

    @Test
    void anActivatedGroupAtRevisionZeroHasAnEmptyJournal() {
        UUID group = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 0));
            inSegment(scope, () -> {
                for (RevisionBound bound : List.of(RevisionBound.current(), at(0))) {
                    FinancialView<Journal> read = reads.journal(group, bound).resolved().orElseThrow();
                    assertEquals(new FinancialSnapshot(group, new FinancialRevision(0), FinancialGroupState.OPEN),
                            read.snapshot());
                    assertEquals(List.of(), read.projection().entries());
                    assertEquals(List.of(), entryRevisions(reads.expenseHistory(group, UUID.randomUUID(), bound)));
                }
            });
        });
    }

    @Test
    void missingProvisioningAndExceededReadsHaveNoResolution() {
        UUID provisioning = UUID.randomUUID();
        UUID ready = UUID.randomUUID();
        runServiceTest(FinancialReadStore.class, (reads, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, provisioning, FinancialGroupState.PROVISIONING, 0);
                FinanceTestFixture.seedRoot(connection, ready, FinancialGroupState.OPEN, 0);
            });
            inSegment(scope, () -> {
                UUID missing = UUID.randomUUID();
                assertEquals(Optional.empty(), reads.journal(missing, RevisionBound.current()).root().group());
                assertEquals(Optional.empty(), reads.expenseHistory(missing, A, RevisionBound.current()).root()
                        .group());
                for (SnapshotRead<Journal> read : List.of(
                        reads.journal(provisioning, RevisionBound.current()),
                        reads.expenseHistory(provisioning, A, RevisionBound.current()),
                        reads.journal(ready, at(1)),
                        reads.expenseHistory(ready, A, at(1)))) {
                    assertTrue(read.root().group().isPresent());
                    assertEquals(Optional.empty(), read.resolved());
                }
                assertEquals(Optional.of(new FinancialGroup(ready, FinancialGroupState.OPEN, new FinancialRevision(0))),
                        reads.journal(ready, at(Long.MAX_VALUE)).root().group());
            });
        });
    }

    @Test
    void everyJournalReadIsOneStatementWithoutALock() {
        History history = new History();
        UUID provisioning = UUID.randomUUID();
        runIntegrationTest(scope -> {
            scope.seed(connection -> {
                history.seed(connection);
                FinanceTestFixture.seedRoot(connection, provisioning, FinancialGroupState.PROVISIONING, 0);
            });
            JooqStatementCapture capture = new JooqStatementCapture();
            FinancialReadStore reads = capturedBy(capture, scope);
            inSegment(scope, () -> {
                Captured<SnapshotRead<Journal>> current = capture.run(() ->
                        reads.journal(history.group, RevisionBound.current()));
                assertEquals(History.HEAD, current.value().resolved().orElseThrow().projection().entries().size());
                List<Captured<SnapshotRead<Journal>>> captured = List.of(current,
                        capture.run(() -> reads.expenseHistory(history.group, history.key, RevisionBound.current())),
                        capture.run(() -> reads.expenseHistory(history.group, UUID.randomUUID(), at(4))),
                        capture.run(() -> reads.journal(history.group, at(History.HEAD + 1))),
                        capture.run(() -> reads.expenseHistory(history.group, history.key, at(History.HEAD + 1))),
                        capture.run(() -> reads.journal(provisioning, RevisionBound.current())),
                        capture.run(() -> reads.expenseHistory(UUID.randomUUID(), history.key,
                                RevisionBound.current())));
                for (Captured<SnapshotRead<Journal>> read : captured) {
                    assertEquals(1, read.sql().size(), () -> read.sql().size() + " statements: " + read.sql());
                    assertTrue(read.sql().getFirst().startsWith("select"), read.sql().getFirst());
                    assertFalse(read.sql().getFirst().contains("for update"), "A read takes no lock");
                }
            });
        });
    }

    /**
     * Revision 1 creates another expense, 2 creates the key, 3 closes and 4 reopens the group, 5
     * renames the key (by another author), 6 changes its shares, 7 removes it and 8 renames the other
     * expense. Every entry has its own time with microsecond precision and a non-UTC offset.
     */
    private static final class History {

        static final int HEAD = 8;

        final UUID group = UUID.randomUUID();
        final UUID key = UUID.randomUUID();
        final UUID otherKey = UUID.randomUUID();
        final ExpenseVersion other = version(group, otherKey, 1, B, "Other", List.of(share(B, 5)));
        final ExpenseVersion created = version(group, key, 2, PAYER, "Old name", List.of(share(A, 60), share(B, 40)));
        final ExpenseVersion renamed = version(group, key, 5, PAYER, "New name", List.of(share(A, 60), share(B, 40)));
        final ExpenseVersion reshared = version(group, key, 6, PAYER, "New name", List.of(share(A, 100)));
        final ExpenseVersion removal = reshared.tombstoneAt(new FinancialRevision(7));
        final ExpenseVersion otherRenamed = version(group, otherKey, 8, B, "Other renamed", List.of(share(B, 5)));

        void seed(Connection connection) {
            FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, HEAD);
            for (UUID user : List.of(PAYER, AUTHOR, A, B)) {
                FinanceTestFixture.seedActor(connection, new FinancialActor(group, user, MembershipState.ACTIVE, 1));
            }
            seed(connection, other, ChangeKind.CREATE);
            seed(connection, created, ChangeKind.CREATE);
            FinanceTestFixture.seedTransition(connection, group, 3, PAYER, FinancialGroupState.CLOSED, recordedAt(3));
            FinanceTestFixture.seedTransition(connection, group, 4, B, FinancialGroupState.OPEN, recordedAt(4));
            seed(connection, renamed, ChangeKind.UPDATE);
            seed(connection, reshared, ChangeKind.UPDATE);
            seed(connection, removal, ChangeKind.DELETE);
            seed(connection, otherRenamed, ChangeKind.UPDATE);
        }

        private void seed(Connection connection, ExpenseVersion version, ChangeKind kind) {
            long revision = version.revision().value();
            FinanceTestFixture.seedExpense(connection, version, kind, author(revision), recordedAt(revision));
        }

        /** The expected entries at the bound, newest first, of one key if given. */
        List<JournalEntry> entriesAt(long bound, UUID onlyKey) {
            List<JournalEntry> all = List.of(
                    expense(otherRenamed, ChangeKind.UPDATE),
                    expense(removal, ChangeKind.DELETE),
                    expense(reshared, ChangeKind.UPDATE),
                    expense(renamed, ChangeKind.UPDATE),
                    new GroupJournalEntry(change(4), FinancialGroupState.OPEN),
                    new GroupJournalEntry(change(3), FinancialGroupState.CLOSED),
                    expense(created, ChangeKind.CREATE),
                    expense(other, ChangeKind.CREATE));
            List<JournalEntry> selected = new ArrayList<>();
            for (JournalEntry entry : all) {
                boolean ofKey = onlyKey == null
                        || entry instanceof ExpenseJournalEntry expense && expense.expense().key().equals(onlyKey);
                if (entry.change().revision().value() <= bound && ofKey) {
                    selected.add(entry);
                }
            }
            return selected;
        }

        static FinancialGroupState stateAt(long revision) {
            return revision == 3 ? FinancialGroupState.CLOSED : FinancialGroupState.OPEN;
        }

        private ExpenseJournalEntry expense(ExpenseVersion version, ChangeKind kind) {
            return new ExpenseJournalEntry(change(version.revision().value()), kind, new ExpenseJournalEntry.Payload(
                    version.key(), version.name(), version.payerId(), version.total()));
        }

        private ChangeMetadata change(long revision) {
            return new ChangeMetadata(author(revision), new FinancialRevision(revision),
                    recordedAt(revision).toInstant());
        }

        private UUID author(long revision) {
            return switch ((int) revision) {
                case 1, 4, 8 -> B;
                case 5 -> AUTHOR;
                default -> PAYER;
            };
        }

        private static OffsetDateTime recordedAt(long revision) {
            return OffsetDateTime.of(2026, 3, 4, 5, 6, (int) revision, 123_456_000 + (int) revision * 1_000,
                    ZoneOffset.ofHours(-5));
        }
    }

    private static List<Long> entryRevisions(SnapshotRead<Journal> read) {
        List<Long> revisions = new ArrayList<>();
        for (JournalEntry entry : read.resolved().orElseThrow().projection().entries()) {
            revisions.add(entry.change().revision().value());
        }
        return revisions;
    }

    /** An incomplete journal reaches the caller translated, with the completeness violation as its cause. */
    private static void assertIncomplete(Supplier<?> read) {
        InvalidDataAccessApiUsageException failure = assertThrows(InvalidDataAccessApiUsageException.class, read::get);
        assertTrue(failure.getCause() instanceof IllegalStateException cause
                && cause.getMessage().contains("entries"), () -> String.valueOf(failure.getCause()));
    }

    private static void inSegment(IntegrationTestScope scope, Runnable work) {
        scope.resolve(Transactions.class).execute(() -> {
            work.run();
            return TransactionOutcome.abstain(null);
        });
    }

    /** The production adapter on the segment's own connection, additionally observed by the capture. */
    private static FinancialReadStore capturedBy(JooqStatementCapture capture, IntegrationTestScope scope) {
        JooqAccess access = scope.resolve(JooqAccess.class);
        return new JooqFinancialReadStore(() -> access.dsl().configuration()
                .deriveAppending(new DefaultExecuteListenerProvider(capture)).dsl());
    }

    private static ExpenseVersion version(UUID group, UUID key, long revision, UUID payer, String name,
            List<Allocation> shares) {
        int total = 0;
        for (Allocation share : shares) {
            total += share.amount().value();
        }
        return new ExpenseVersion(group, key, new FinancialRevision(revision), payer, name, null,
                new ExpenseAmount(total), SplitStrategy.EQUAL, false, shares);
    }

    private static RevisionBound at(long revision) {
        return RevisionBound.at(new FinancialRevision(revision));
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }
}
