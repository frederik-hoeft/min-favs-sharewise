package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadStore;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SettlementDetail;
import de.hsh.favs.sharewise.finance.internal.query.SettlementList;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
import de.hsh.favs.sharewise.finance.internal.query.SettlementSummary;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Exact Settlement projections at every bound, using real PostgreSQL and one statement per read. */
@Tag("integration")
class JooqFinancialSettlementReadsIT extends IntegrationTestBase {

    private static final UUID SENDER = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID RECIPIENT = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final OffsetDateTime AT = OffsetDateTime.parse("2026-12-03T10:15:30.123456Z");

    @Test
    void selectsTheExactEffectiveVersionBeforeFilteringTombstones() {
        UUID group = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID reader = UUID.randomUUID();
        SettlementVersion first = version(group, key, 1, 50);
        SettlementVersion other = version(group, UUID.randomUUID(), 2, 20);
        SettlementVersion corrected = first.correctedAt(new FinancialRevision(4), new ExpenseAmount(75));
        SettlementVersion removed = corrected.tombstoneAt(new FinancialRevision(5));
        runServiceTest(FinancialReadStore.class, (unused, scope) -> {
            scope.seed(connection -> {
                FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.CLOSED, 5);
                FinanceTestFixture.seedRoot(connection, elsewhere, FinancialGroupState.OPEN, 1);
                for (UUID id : List.of(group, elsewhere)) {
                    FinanceTestFixture.seedActor(connection, new FinancialActor(id, SENDER, MembershipState.REMOVED, 2));
                    FinanceTestFixture.seedActor(connection, new FinancialActor(id, RECIPIENT, MembershipState.ACTIVE, 1));
                }
                FinanceTestFixture.seedSettlement(connection, first, ChangeKind.CREATE, SENDER, AT);
                FinanceTestFixture.seedSettlement(connection, other, ChangeKind.CREATE, RECIPIENT, AT.plusSeconds(1));
                FinanceTestFixture.seedTransition(connection, group, 3, RECIPIENT, FinancialGroupState.CLOSED, AT.plusSeconds(2));
                FinanceTestFixture.seedSettlement(connection, corrected, ChangeKind.UPDATE, RECIPIENT, AT.plusSeconds(3));
                FinanceTestFixture.seedSettlement(connection, removed, ChangeKind.DELETE, RECIPIENT, AT.plusSeconds(4));
                FinanceTestFixture.seedSettlement(connection, version(elsewhere, key, 1, 900), ChangeKind.CREATE, RECIPIENT, AT);
            });
            JooqStatementCapture capture = new JooqStatementCapture();
            JooqAccess access = scope.resolve(JooqAccess.class);
            FinancialReadStore reads = new JooqFinancialReadStore(() -> access.dsl().configuration()
                    .deriveAppending(new DefaultExecuteListenerProvider(capture)).dsl());
            scope.resolve(Transactions.class).execute(() -> {
                SettlementSummary v1 = summary(first, SENDER, AT);
                SettlementSummary v2 = summary(other, RECIPIENT, AT.plusSeconds(1));
                SettlementSummary v4 = summary(corrected, RECIPIENT, AT.plusSeconds(3));
                List<List<SettlementSummary>> lists = List.of(List.of(), List.of(v1), List.of(v2, v1),
                    List.of(v2, v1), List.of(v4, v2), List.of(v2));
                List<Optional<SettlementSummary>> details = List.of(Optional.empty(), Optional.of(v1),
                    Optional.of(v1), Optional.of(v1), Optional.of(v4), Optional.empty());
                for (int revision = 0; revision <= 5; revision++) {
                    RevisionBound bound = RevisionBound.at(new FinancialRevision(revision));
                    Captured<SnapshotRead<SettlementList>> capturedList =
                        capture.run(() -> reads.settlements(group, bound, reader));
                    assertEquals(1, capturedList.sql().size());
                    assertFalse(capturedList.sql().getFirst().contains("for update"));
                    FinancialView<SettlementList> list = capturedList.value().resolved().orElseThrow();
                    assertEquals(new FinancialSnapshot(group, new FinancialRevision(revision),
                        revision < 3 ? FinancialGroupState.OPEN : FinancialGroupState.CLOSED), list.snapshot());
                    assertEquals(lists.get(revision), list.projection().items());
                    Captured<SnapshotRead<Optional<SettlementDetail>>> detail =
                        capture.run(() -> reads.settlement(group, key, bound, reader));
                    assertEquals(1, detail.sql().size());
                    assertFalse(detail.sql().getFirst().contains("for update"));
                    assertEquals(details.get(revision), detail.value().resolved().orElseThrow().projection()
                        .map(SettlementDetail::settlement));
                    if (revision > 0) {
                        assertEquals(List.of(new ActorReference(SENDER, MembershipState.REMOVED),
                            new ActorReference(RECIPIENT, MembershipState.ACTIVE)), list.projection().actors());
                    }
                }
                Captured<SnapshotRead<SettlementList>> current =
                    capture.run(() -> reads.settlements(group, RevisionBound.current(), reader));
                assertEquals(1, current.sql().size());
                assertEquals(List.of(v2), current.value().resolved().orElseThrow().projection().items());
                assertFalse(reads.settlements(group, RevisionBound.at(new FinancialRevision(6)), reader).resolved().isPresent());
                assertEquals(900, reads.settlement(elsewhere, key, RevisionBound.current(), reader)
                    .resolved().orElseThrow().projection().orElseThrow().settlement().settlement().amount().value());
                return TransactionOutcome.abstain(null);
            });
        });
    }

    private static SettlementVersion version(UUID group, UUID key, long revision, int amount) {
        return new SettlementVersion(group, key, new FinancialRevision(revision), SENDER, RECIPIENT,
            new ExpenseAmount(amount), false);
    }

    private static SettlementSummary summary(SettlementVersion version, UUID author, OffsetDateTime at) {
        return new SettlementSummary(new SettlementPayload(version.key(), version.senderId(), version.recipientId(),
            version.amount()), new ChangeMetadata(author, version.revision(), at.toInstant()));
    }
}
