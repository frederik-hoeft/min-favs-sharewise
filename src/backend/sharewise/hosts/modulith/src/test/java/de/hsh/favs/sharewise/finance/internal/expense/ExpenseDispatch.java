package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture.withMembership;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import java.util.UUID;

/**
 * Invokes the expense operations as production dispatches: one fresh operation scope and segment
 * owner per call. The {@code ...As} variants bind the caller and plain membership evidence for the
 * group, which needs {@code IdentityTestConfiguration} and {@code GroupEvidenceTestConfiguration} in
 * the context; the plain variants use whatever the test has bound.
 */
final class ExpenseDispatch {

    private ExpenseDispatch() {
    }

    static Result<CommittedMutation, MonetaryFailure> createAs(IntegrationTestContext fixture, UUID caller, UUID group,
            ExpenseInput input) {
        return withUser(caller, () -> withMembership(group, () -> create(fixture, group, input)));
    }

    static Result<CommittedMutation, MonetaryFailure> correctAs(IntegrationTestContext fixture, UUID caller, UUID group,
            UUID key, long expected, ExpenseInput input) {
        return withUser(caller, () -> withMembership(group, () -> dispatcher(fixture).dispatch(
                ExpenseCorrectionService.class, service -> service.correct(new CorrectExpenseCommand(group, key,
                        Result.ok(new FinancialRevision(expected)), input)))));
    }

    static Result<CommittedMutation, MonetaryFailure> removeAs(IntegrationTestContext fixture, UUID caller, UUID group,
            UUID key, long expected) {
        return withUser(caller, () -> withMembership(group, () -> dispatcher(fixture).dispatch(
                ExpenseRemovalService.class, service -> service.remove(new RemoveExpenseCommand(group, key,
                        Result.ok(new FinancialRevision(expected)))))));
    }

    static Result<CommittedMutation, MonetaryFailure> create(IntegrationTestContext fixture, UUID group,
            ExpenseInput input) {
        return dispatcher(fixture).dispatch(ExpenseCreationService.class,
                service -> service.create(new CreateExpenseCommand(group, input)));
    }

    private static OperationDispatcher dispatcher(IntegrationTestContext fixture) {
        return fixture.context().getBean(OperationDispatcher.class);
    }
}
