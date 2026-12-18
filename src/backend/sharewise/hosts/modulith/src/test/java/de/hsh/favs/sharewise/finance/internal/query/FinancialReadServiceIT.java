package de.hsh.favs.sharewise.finance.internal.query;

import static de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture.withMembership;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The read services as the application wires them, on PostgreSQL: the protocol with the production
 * identity, Group evidence and transaction ports and the jOOQ read adapter, each within the
 * rollback-only operation of one test. The order of checks is covered by the Unit tests.
 */
@Tag("integration")
class FinancialReadServiceIT extends IntegrationTestBase {

    private static final UUID PAYER = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final UUID READER = UUID.fromString("20000000-0000-4000-8000-000000000001");

    @Test
    void anAdmittedMemberWithoutAnActorReadsTheExpenses() {
        UUID group = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        withUser(READER, () -> withMembership(group, () -> {
            runServiceTest(ExpenseReadService.class, (service, scope) -> {
                scope.seed(connection -> {
                    FinanceTestFixture.seedRoot(connection, group, FinancialGroupState.OPEN, 1);
                    FinanceTestFixture.seedActor(connection, new FinancialActor(group, PAYER, MembershipState.ACTIVE,
                            1));
                    FinanceTestFixture.seedExpense(connection, new ExpenseVersion(group, key,
                            new FinancialRevision(1), PAYER, "Lunch", null, new ExpenseAmount(10), SplitStrategy.EQUAL,
                            false, List.of(new Allocation(PAYER, new ExpenseAmount(10)))), ChangeKind.CREATE);
                });
                Result<FinancialView<ExpenseDetail>, FinancialReadFailure> detail =
                        service.detail(new ExpenseReadQuery(group, key, RevisionBound.current()));

                ExpenseDetail found = detail.fold(FinancialView::projection, failure -> {
                    throw new AssertionError("Unexpected failure: " + failure);
                });
                assertEquals(key, found.expense().key());
                assertEquals(List.of(new ActorReference(PAYER, MembershipState.ACTIVE)), found.actors());
            });
            return null;
        }));
    }

    @Test
    void aCallerWithoutEvidenceIsNotAdmitted() {
        UUID group = UUID.randomUUID();
        withUser(READER, () -> {
            runServiceTest(GroupFinanceReadService.class, (service, scope) -> assertEquals(
                    Result.err(new FinancialReadFailure.NotAdmitted(new GroupAuthorizationFailure.AttestationRequired(
                            GroupEvidenceTestFixture.requirement(group)))),
                    service.journal(new GroupReadQuery(group, RevisionBound.current()))));
            return null;
        });
    }
}
