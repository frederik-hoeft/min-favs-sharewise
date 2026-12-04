package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Allocations.ALLOCATIONS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.GroupsRecord;
import de.hsh.favs.sharewise.shared.infra.di.ServiceScopeFactory;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestHarness;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * Committed atomicity of the shared history write with the caller's revision allocation: a version,
 * its shares, its journal entry and the revision increment commit together or not at all, and the
 * store never commits on its own.
 */
@Tag("e2e")
class JooqFinancialLedgerStoreE2E extends E2ETestBase {

    private static final UuidV7Generator IDENTIFIERS = new UuidV7Generator(Clock.systemUTC());

    /** One committed group's history and head, compared as a whole. */
    private record Committed(long revision, int versions, int allocations, int journalEntries) {
        static final Committed EMPTY = new Committed(0, 0, 0, 0);
    }

    /** The stores of one operation scope, resolved inside the caller-owned segment. */
    private record Stores(FinancialGroupStore roots, FinancialLedgerStore history, DSLContext db) {
    }

    @Test
    void appendCommitsOnlyWithTheCallersSegmentAndUsesOnlyHistoryStatements() {
        runTest(fixture -> {
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            Seeded group = seed(fixture);
            inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = stores.roots().advanceRevision(stores.roots().lockExisting(group.id())
                        .group().orElseThrow());
                ExpenseChange change = new ExpenseChange(version(group, advanced, UUID.randomUUID()), ChangeKind.CREATE);
                Captured<Void> append = capture.run(() -> {
                    stores.history().append(advanced, group.payer(), change);
                    return null;
                });
                assertHistoryStatements(append.sql());
                // Written in the open segment but invisible to an independent connection: nothing committed yet.
                assertEquals(Committed.EMPTY, committed(fixture, group.id()));
                return TransactionOutcome.commit(null);
            });
            assertEquals(new Committed(1, 1, 2, 1), committed(fixture, group.id()));
        }, ProductionEntityScanConfiguration.class, JooqStatementCapture.CaptureConfiguration.class);
    }

    @Test
    void allocationsAreWrittenInBoundedStatements() {
        runTest(fixture -> {
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            Seeded group = seed(fixture);
            int count = JooqFinancialLedgerStore.ALLOCATION_ROWS_PER_STATEMENT + 1;
            List<UUID> participants = new ArrayList<>();
            IntegrationTestContext.seedCommitted(fixture.database(), connection -> participants.addAll(
                    DSL.using(connection, SQLDialect.POSTGRES).fetch("""
                            insert into finance.actors (group_id, user_id, deleted, upstream_revision)
                            select ?::uuid, gen_random_uuid(), false, 1 from generate_series(1, ?::int)
                            returning user_id""", group.id(), count).getValues(0, UUID.class)));
            List<Allocation> shares = participants.stream().map(participant -> share(participant, 1)).toList();
            inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                ExpenseVersion version = new ExpenseVersion(group.id(), UUID.randomUUID(), advanced.currentRevision(),
                        group.payer(), "Festival", null, new ExpenseAmount(count), SplitStrategy.EQUAL, false, shares);
                Captured<Void> append = capture.run(() -> {
                    stores.history().append(advanced, group.payer(), new ExpenseChange(version, ChangeKind.CREATE));
                    return null;
                });
                List<String> sql = append.sql();
                assertEquals(5, sql.size(), "One allocation insert per started block of rows");
                assertTrue(sql.get(0).startsWith("select "), sql::toString);
                assertTrue(sql.get(1).startsWith("insert into \"finance\".\"expenses\""), sql::toString);
                assertTrue(sql.get(2).startsWith("insert into \"finance\".\"allocations\""), sql::toString);
                assertTrue(sql.get(3).startsWith("insert into \"finance\".\"allocations\""), sql::toString);
                assertTrue(sql.get(4).startsWith("insert into \"finance\".\"change_records\""), sql::toString);
                return TransactionOutcome.commit(null);
            });
            assertEquals(new Committed(1, 1, count, 1), committed(fixture, group.id()));
        }, ProductionEntityScanConfiguration.class, JooqStatementCapture.CaptureConfiguration.class);
    }

    @Test
    void rollbackAbstentionAndFailureAfterAppendLeaveNoHistoryOrRevision() {
        runFinanceTest(fixture -> {
            Seeded group = seed(fixture);
            inSegment(fixture, (stores, db) -> TransactionOutcome.rollback(appendCreate(stores, group)));
            assertEquals(Committed.EMPTY, committed(fixture, group.id()));
            inSegment(fixture, (stores, db) -> TransactionOutcome.abstain(appendCreate(stores, group)));
            assertEquals(Committed.EMPTY, committed(fixture, group.id()));
            IllegalStateException failure = new IllegalStateException("injected failure after append");
            assertSame(failure, assertThrows(IllegalStateException.class, () -> inSegment(fixture, (stores, db) -> {
                appendCreate(stores, group);
                throw failure;
            })));
            assertEquals(Committed.EMPTY, committed(fixture, group.id()));

            UUID key = inSegment(fixture, (stores, db) -> TransactionOutcome.commit(appendCreate(stores, group)));
            assertEquals(new Committed(1, 1, 2, 1), committed(fixture, group.id()), "The next success reuses revision 1");
            assertEquals(1L, committedRevisionOf(fixture, group.id(), key));
        });
    }

    @Test
    void failingAllocationOrJournalInsertRollsBackTheWholeMutation() {
        runFinanceTest(fixture -> {
            Seeded group = seed(fixture);
            UUID stranger = UUID.randomUUID();
            // The expense row is written first; the allocation of a non-actor then fails its reference.
            assertThrows(DataIntegrityViolationException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                ExpenseVersion version = new ExpenseVersion(group.id(), UUID.randomUUID(), advanced.currentRevision(),
                        group.payer(), "Pizza", null, new ExpenseAmount(2), SplitStrategy.EQUAL, false,
                        List.of(share(group.payer(), 1), share(stranger, 1)));
                stores.history().append(advanced, group.payer(), new ExpenseChange(version, ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            }));
            assertEquals(Committed.EMPTY, committed(fixture, group.id()));
            // Expense and allocations are written; the journal entry of a non-actor then fails its reference.
            assertThrows(DataIntegrityViolationException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                stores.history().append(advanced, stranger,
                        new ExpenseChange(version(group, advanced, UUID.randomUUID()), ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            }));
            assertEquals(Committed.EMPTY, committed(fixture, group.id()));

            inSegment(fixture, (stores, db) -> TransactionOutcome.commit(appendCreate(stores, group)));
            assertEquals(new Committed(1, 1, 2, 1), committed(fixture, group.id()));
        });
    }

    @Test
    void occupiedLifecycleRevisionRejectsExpenseAppendAndRollsBackPartialWrites() {
        runFinanceTest(fixture -> {
            Seeded group = seed(fixture);
            // Seed a valid close/reopen prefix using the existing schema, not a second production writer.
            IntegrationTestContext.seedCommitted(fixture.database(), connection -> {
                DSLContext db = DSL.using(connection, SQLDialect.POSTGRES);
                db.insertInto(CHANGE_RECORDS)
                        .set(CHANGE_RECORDS.GROUP_ID, group.id())
                        .set(CHANGE_RECORDS.REVISION, 1L)
                        .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.group)
                        .set(CHANGE_RECORDS.KIND, de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.update)
                        .set(CHANGE_RECORDS.ACTOR_ID, group.payer())
                        .set(CHANGE_RECORDS.NEW_STATE, GroupState.closed)
                        .execute();
                db.insertInto(CHANGE_RECORDS)
                        .set(CHANGE_RECORDS.GROUP_ID, group.id())
                        .set(CHANGE_RECORDS.REVISION, 2L)
                        .set(CHANGE_RECORDS.SUBJECT, ChangeSubject.group)
                        .set(CHANGE_RECORDS.KIND, de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.update)
                        .set(CHANGE_RECORDS.ACTOR_ID, group.payer())
                        .set(CHANGE_RECORDS.NEW_STATE, GroupState.open)
                        .execute();
                db.update(GROUPS).set(GROUPS.CURRENT_REVISION, 2L).where(GROUPS.ID.eq(group.id())).execute();
            });
            GroupsRecord originalRoot = FinanceTestFixture.rootRow(fixture, group.id()).orElseThrow();
            List<ChangeRecordsRecord> originalJournal = journal(fixture, group.id());
            assertEquals(new Committed(2, 0, 0, 2), committed(fixture, group.id()));
            UUID attemptedKey = IDENTIFIERS.generate();
            DataIntegrityViolationException failure = assertThrows(DataIntegrityViolationException.class,
                    () -> inSegment(fixture, (stores, db) -> {
                        // Deliberately skip allocation: a matching current snapshot is not proof of allocation.
                        FinancialGroup occupied = stores.roots().lockExisting(group.id()).group().orElseThrow();
                        stores.history().append(occupied, group.payer(),
                                new ExpenseChange(version(group, occupied, attemptedKey), ChangeKind.CREATE));
                        return TransactionOutcome.commit(null);
                    }));
            assertJournalCoordinateCollision(failure);
            assertEquals(new Committed(2, 0, 0, 2), committed(fixture, group.id()));
            assertEquals(originalRoot, FinanceTestFixture.rootRow(fixture, group.id()).orElseThrow());
            assertEquals(originalJournal, journal(fixture, group.id()));

            UUID key = inSegment(fixture, (stores, db) -> TransactionOutcome.commit(appendCreate(stores, group)));
            assertEquals(new Committed(3, 1, 2, 3), committed(fixture, group.id()));
            assertEquals(3L, committedRevisionOf(fixture, group.id(), key));
            List<ChangeRecordsRecord> after = journal(fixture, group.id());
            // A jOOQ Result equals only another Result, so compare plain lists of the records.
            assertEquals(List.copyOf(originalJournal), after.subList(0, 2));
            assertEquals(ChangeSubject.expense, after.getLast().getSubject());
            assertEquals(key, after.getLast().getExpenseKey());
            assertEquals(3L, after.getLast().getRevision());
        });
    }

    private static List<ChangeRecordsRecord> journal(IntegrationTestContext fixture, UUID groupId) {
        // jOOQ Result equality is type-specific; use standard List equality for prefix comparisons.
        return read(fixture, db -> List.copyOf(db.selectFrom(CHANGE_RECORDS)
                .where(CHANGE_RECORDS.GROUP_ID.eq(groupId))
                .orderBy(CHANGE_RECORDS.REVISION).fetch()));
    }

    @Test
    void committedVersionsOfOneKeyFormItsHistoryAndOtherGroupsStayUnchanged() {
        runFinanceTest(fixture -> {
            Seeded group = seed(fixture);
            Seeded other = seed(fixture);
            UUID key = inSegment(fixture, (stores, db) -> TransactionOutcome.commit(appendCreate(stores, group)));
            ExpenseVersion corrected = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                ExpenseVersion version = new ExpenseVersion(group.id(), key, advanced.currentRevision(), group.payer(),
                        "Pizza Friday", "With drinks", new ExpenseAmount(4), SplitStrategy.FIXED, false,
                        List.of(share(group.payer(), 1), share(group.participant(), 3)));
                stores.history().append(advanced, group.payer(), new ExpenseChange(version, ChangeKind.UPDATE));
                return TransactionOutcome.commit(version);
            });
            ExpenseVersion tombstone = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                ExpenseVersion latest = stores.history().latestExpenseVersion(group.id(), key).orElseThrow();
                assertEquals(corrected, latest);
                ExpenseVersion deleted = latest.tombstoneAt(advanced.currentRevision());
                stores.history().append(advanced, group.payer(), new ExpenseChange(deleted, ChangeKind.DELETE));
                return TransactionOutcome.commit(deleted);
            });
            assertEquals(new Committed(3, 3, 6, 3), committed(fixture, group.id()));
            assertEquals(Committed.EMPTY, committed(fixture, other.id()));
            assertEquals(tombstone, inSegment(fixture, (stores, db) -> TransactionOutcome.abstain(
                    stores.history().latestExpenseVersion(group.id(), key).orElseThrow())));
        });
    }

    @Test
    void latestVersionProjectsOnlyItsExactCompositeFkSharesInOneStatement() {
        runTest(fixture -> {
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            Seeded group = seed(fixture);
            Seeded other = seed(fixture);
            UUID key = IDENTIFIERS.generate();
            // Same logical key and revision in two different groups, with distinct actors.
            for (Seeded seeded : List.of(group, other)) {
                inSegment(fixture, (stores, db) -> {
                    FinancialGroup advanced = advance(stores, seeded);
                    stores.history().append(advanced, seeded.payer(),
                            new ExpenseChange(version(seeded, advanced, key), ChangeKind.CREATE));
                    return TransactionOutcome.commit(null);
                });
            }
            // Both groups now also have a version at revision 2. The target's shares differ
            // from its previous version and from those of the same key/revision in the other group.
            ExpenseVersion corrected = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                ExpenseVersion value = new ExpenseVersion(group.id(), key, advanced.currentRevision(),
                        group.payer(), "Corrected", "Changed split", new ExpenseAmount(7), SplitStrategy.FIXED,
                        false, List.of(share(group.participant(), 7)));
                stores.history().append(advanced, group.payer(), new ExpenseChange(value, ChangeKind.UPDATE));
                return TransactionOutcome.commit(value);
            });
            inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, other);
                stores.history().append(advanced, other.payer(),
                        new ExpenseChange(version(other, advanced, key), ChangeKind.UPDATE));
                return TransactionOutcome.commit(null);
            });
            inSegment(fixture, (stores, db) -> {
                stores.roots().lockExisting(group.id());
                Captured<Optional<ExpenseVersion>> result = capture.run(() ->
                        stores.history().latestExpenseVersion(group.id(), key));
                assertEquals(Optional.of(corrected), result.value());
                assertLatestVersionStatement(result.sql());
                Captured<Optional<ExpenseVersion>> missing = capture.run(() ->
                        stores.history().latestExpenseVersion(group.id(), IDENTIFIERS.generate()));
                assertEquals(Optional.empty(), missing.value());
                assertLatestVersionStatement(missing.sql());
                return TransactionOutcome.abstain(null);
            });
            ExpenseVersion tombstone = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                ExpenseVersion value = corrected.tombstoneAt(advanced.currentRevision());
                stores.history().append(advanced, group.payer(), new ExpenseChange(value, ChangeKind.DELETE));
                return TransactionOutcome.commit(value);
            });
            inSegment(fixture, (stores, db) -> {
                stores.roots().lockExisting(group.id());
                Captured<Optional<ExpenseVersion>> result = capture.run(() ->
                        stores.history().latestExpenseVersion(group.id(), key));
                assertEquals(Optional.of(tombstone), result.value());
                assertLatestVersionStatement(result.sql());
                return TransactionOutcome.abstain(null);
            });
        }, ProductionEntityScanConfiguration.class, JooqStatementCapture.CaptureConfiguration.class);
    }

    @Test
    void settlementVersionsAndExactJournalReferencesShareTheAppendGuard() {
        runTest(fixture -> {
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            Seeded group = seed(fixture);
            Seeded other = seed(fixture);
            UUID key = IDENTIFIERS.generate();
            SettlementVersion created = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                SettlementVersion version = settlement(group, advanced, key);
                Captured<Void> append = capture.run(() -> {
                    stores.history().append(advanced, group.participant(), new SettlementChange(version, ChangeKind.CREATE));
                    return null;
                });
                assertEquals(3, append.sql().size(), append.sql()::toString);
                assertTrue(append.sql().getFirst().contains("join"), append.sql()::toString);
                assertTrue(append.sql().get(1).startsWith("insert into \"finance\".\"settlements\""), append.sql()::toString);
                return TransactionOutcome.commit(version);
            });
            assertEquals(List.of(created), FinanceTestFixture.settlementVersions(fixture, group.id()));
            SettlementVersion corrected = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                Captured<Optional<SettlementVersion>> latest = capture.run(() -> stores.history().latestSettlementVersion(group.id(), key));
                assertEquals(Optional.of(created), latest.value());
                assertEquals(1, latest.sql().size());
                assertTrue(!latest.sql().getFirst().contains("for update"));
                SettlementVersion next = created.correctedAt(advanced.currentRevision(), new ExpenseAmount(42));
                stores.history().append(advanced, group.payer(), new SettlementChange(next, ChangeKind.UPDATE));
                return TransactionOutcome.commit(next);
            });
            SettlementVersion removed = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                SettlementVersion next = corrected.tombstoneAt(advanced.currentRevision());
                stores.history().append(advanced, group.participant(), new SettlementChange(next, ChangeKind.DELETE));
                return TransactionOutcome.commit(next);
            });
            assertEquals(List.of(created, corrected, removed), FinanceTestFixture.settlementVersions(fixture, group.id()));
            assertEquals(List.of(group.participant(), group.payer(), group.participant()),
                    journal(fixture, group.id()).stream().map(ChangeRecordsRecord::getActorId).toList());
            assertTrue(journal(fixture, group.id()).stream().allMatch(row -> row.getSubject() == ChangeSubject.settlement
                    && key.equals(row.getSettlementKey()) && row.getExpenseKey() == null));
            inSegment(fixture, (stores, db) -> {
                stores.roots().lockExisting(group.id());
                assertEquals(Optional.of(removed), stores.history().latestSettlementVersion(group.id(), key));
                stores.roots().lockExisting(other.id());
                assertEquals(Optional.empty(), stores.history().latestSettlementVersion(other.id(), key));
                return TransactionOutcome.abstain(null);
            });
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(fixture);
            assertThrows(InvalidDataAccessApiUsageException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                stores.history().append(advanced, group.payer(), new SettlementChange(settlement(group, advanced, key), ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            }));
            assertEquals(before, FinanceTestFixture.committedState(fixture));
            // Deliberately append a different subject at an occupied group revision: the journal PK rejects it.
            assertJournalCoordinateCollision(assertThrows(DataIntegrityViolationException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup occupied = stores.roots().lockExisting(group.id()).group().orElseThrow();
                stores.history().append(occupied, group.payer(), new ExpenseChange(version(group, occupied, UUID.randomUUID()), ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            })));
            assertEquals(before, FinanceTestFixture.committedState(fixture));
            inSegment(fixture, (stores, db) -> TransactionOutcome.commit(appendCreate(stores, group)));
            FinanceTestFixture.CommittedState expenseHead = FinanceTestFixture.committedState(fixture);
            UUID nextKey = IDENTIFIERS.generate();
            assertJournalCoordinateCollision(assertThrows(DataIntegrityViolationException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup occupied = stores.roots().lockExisting(group.id()).group().orElseThrow();
                stores.history().append(occupied, group.participant(), new SettlementChange(settlement(group, occupied, nextKey), ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            })));
            assertEquals(expenseHead, FinanceTestFixture.committedState(fixture));
            SettlementVersion next = inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                SettlementVersion version = settlement(group, advanced, nextKey);
                stores.history().append(advanced, group.participant(), new SettlementChange(version, ChangeKind.CREATE));
                return TransactionOutcome.commit(version);
            });
            assertEquals(5L, next.revision().value());
            assertEquals(List.of(created, corrected, removed, next), FinanceTestFixture.settlementVersions(fixture, group.id())
                .stream().sorted(Comparator.comparingLong(version -> version.revision().value())).toList());
            ChangeRecordsRecord newest = journal(fixture, group.id()).getLast();
            assertEquals(nextKey, newest.getSettlementKey());
            assertEquals(5L, newest.getRevision());
        }, ProductionEntityScanConfiguration.class, JooqStatementCapture.CaptureConfiguration.class);
    }

    @Test
    void settlementPartialWritesAndWrongGroupReferencesRollBack() {
        runFinanceTest(fixture -> {
            Seeded group = seed(fixture);
            Seeded other = seed(fixture);
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(fixture);
            assertThrows(DataIntegrityViolationException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                SettlementVersion invalid = new SettlementVersion(group.id(), UUID.randomUUID(), advanced.currentRevision(),
                        group.payer(), other.participant(), new ExpenseAmount(1), false);
                stores.history().append(advanced, group.payer(), new SettlementChange(invalid, ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            }));
            assertEquals(before, FinanceTestFixture.committedState(fixture));
            assertThrows(DataIntegrityViolationException.class, () -> inSegment(fixture, (stores, db) -> {
                FinancialGroup advanced = advance(stores, group);
                stores.history().append(advanced, other.payer(), new SettlementChange(settlement(group, advanced, UUID.randomUUID()), ChangeKind.CREATE));
                return TransactionOutcome.commit(null);
            }));
            assertEquals(before, FinanceTestFixture.committedState(fixture));
        });
    }

    private static void assertJournalCoordinateCollision(DataIntegrityViolationException failure) {
        PSQLException sql = assertInstanceOf(PSQLException.class, failure.getMostSpecificCause());
        assertEquals("23505", sql.getSQLState());
        assertEquals("change_records_pkey", sql.getServerErrorMessage().getConstraint());
    }

    private static SettlementVersion settlement(Seeded group, FinancialGroup advanced, UUID key) {
        return new SettlementVersion(group.id(), key, advanced.currentRevision(), group.payer(), group.participant(),
                new ExpenseAmount(5), false);
    }

    private static void assertLatestVersionStatement(List<String> statements) {
        assertEquals(1, statements.size(), statements::toString);
        String sql = statements.getFirst();
        assertTrue(sql.startsWith("select "), statements::toString);
        assertTrue(sql.contains("\"finance\".\"expenses\""), statements::toString);
        assertTrue(sql.contains("\"finance\".\"allocations\""), statements::toString);
        assertTrue(!sql.contains("for update"), statements::toString);
    }

    private record Seeded(UUID id, UUID payer, UUID participant) {
    }

    private static Seeded seed(IntegrationTestContext fixture) throws SQLException {
        Seeded group = new Seeded(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        FinanceTestFixture.seedRoot(fixture, group.id(), FinancialGroupState.OPEN, 0);
        FinanceTestFixture.seedActor(fixture, new FinancialActor(group.id(), group.payer(), MembershipState.ACTIVE, 1));
        FinanceTestFixture.seedActor(fixture,
                new FinancialActor(group.id(), group.participant(), MembershipState.ACTIVE, 1));
        return group;
    }

    private static FinancialGroup advance(Stores stores, Seeded group) {
        return stores.roots().advanceRevision(stores.roots().lockExisting(group.id()).group().orElseThrow());
    }

    /** Lock, allocate and append a new two-share expense; returns its key. */
    private static UUID appendCreate(Stores stores, Seeded group) {
        FinancialGroup advanced = advance(stores, group);
        UUID key = IDENTIFIERS.generate();
        stores.history().append(advanced, group.payer(),
                new ExpenseChange(version(group, advanced, key), ChangeKind.CREATE));
        return key;
    }

    private static ExpenseVersion version(Seeded group, FinancialGroup advanced, UUID key) {
        return new ExpenseVersion(group.id(), key, advanced.currentRevision(), group.payer(), "Pizza", null,
                new ExpenseAmount(10), SplitStrategy.EQUAL, false,
                List.of(share(group.payer(), 5), share(group.participant(), 5)));
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    private static void assertHistoryStatements(List<String> statements) {
        assertEquals(4, statements.size(), statements::toString);
        assertTrue(statements.get(0).startsWith("select "), statements::toString);
        assertTrue(statements.get(0).contains("from \"finance\".\"groups\""), statements::toString);
        assertTrue(statements.get(0).contains("from \"finance\".\"expenses\""), statements::toString);
        assertTrue(statements.get(1).startsWith("insert into \"finance\".\"expenses\""), statements::toString);
        assertTrue(statements.get(2).startsWith("insert into \"finance\".\"allocations\""), statements::toString);
        assertTrue(statements.get(3).startsWith("insert into \"finance\".\"change_records\""), statements::toString);
    }

    /** Observed on independent application-role connections, never through the segment under test. */
    private static Committed committed(IntegrationTestContext fixture, UUID groupId) {
        return read(fixture, db -> new Committed(
                FinanceTestFixture.root(fixture, groupId).orElseThrow().currentRevision().value(),
                db.fetchCount(EXPENSES, EXPENSES.GROUP_ID.eq(groupId)),
                db.fetchCount(ALLOCATIONS, ALLOCATIONS.GROUP_ID.eq(groupId)),
                db.fetchCount(CHANGE_RECORDS, CHANGE_RECORDS.GROUP_ID.eq(groupId))));
    }

    private static long committedRevisionOf(IntegrationTestContext fixture, UUID groupId, UUID key) {
        return read(fixture, db -> db.select(EXPENSES.REVISION).from(EXPENSES)
                .where(EXPENSES.GROUP_ID.eq(groupId).and(EXPENSES.KEY.eq(key))).fetchSingle().value1());
    }

    private static <T> T read(IntegrationTestContext fixture, SqlFunction<DSLContext, T> query) {
        try (Connection connection = fixture.connectAsApplication()) {
            return query.apply(DSL.using(connection, SQLDialect.POSTGRES));
        } catch (SQLException failure) {
            throw new IllegalStateException("Committed-state read failed", failure);
        }
    }

    @FunctionalInterface
    private interface SqlFunction<A, R> {
        R apply(A argument) throws SQLException;
    }

    private static <T> T inSegment(IntegrationTestContext fixture,
            BiFunction<Stores, DSLContext, TransactionOutcome<T>> callback) {
        return new OperationTestHarness(fixture.context().getBean(ServiceScopeFactory.class))
                .inOperationScope(scope -> scope.resolve(Transactions.class).execute(() -> {
                    DSLContext db = scope.resolve(JooqAccess.class).dsl();
                    db.execute("set local statement_timeout = '15s'");
                    return callback.apply(new Stores(scope.resolve(FinancialGroupStore.class),
                            scope.resolve(FinancialLedgerStore.class), db), db);
                }));
    }

    private void runFinanceTest(TestCallbacks.Action<IntegrationTestContext> test) {
        runTest(test, ProductionEntityScanConfiguration.class);
    }
}
