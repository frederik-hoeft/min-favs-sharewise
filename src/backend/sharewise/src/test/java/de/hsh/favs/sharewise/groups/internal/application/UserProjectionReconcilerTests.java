package de.hsh.favs.sharewise.groups.internal.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.internal.application.access.GroupUserRegistry;
import de.hsh.favs.sharewise.groups.internal.application.access.UserProjectionReconciler;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionDecision;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests only orchestration; physical transaction completion is covered by the transaction and Group E2E suites. */
class UserProjectionReconcilerTests {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private final Scenario scenario = new Scenario();

    @Test
    void localSuccessAndBusinessRejectionDoNotCallIam() {
        assertEquals(Result.ok("created"), scenario.reconciler.executeWrite(() -> Result.ok("created")));
        assertEquals(Result.err(new GroupFailure.InvitationUnavailable()),
            scenario.reconciler.executeWrite(() -> Result.err(new GroupFailure.InvitationUnavailable())));
        assertEquals(List.of(TransactionDecision.COMMIT, TransactionDecision.ROLLBACK), scenario.decisions);
        assertEquals(0, scenario.authorityCalls);
        assertEquals(0, scenario.provisions);
    }

    @Test
    void missingProjectionRequiresCompletedRollbackThenAuthorityAndCommittedProvisionBeforeRetry() {
        assertEquals(Result.ok("created"), scenario.reconciler.executeWrite(() -> {
            scenario.attempts++;
            if (scenario.attempts == 1) return miss();
            assertTrue(scenario.projected);
            assertEquals(List.of(TransactionDecision.ROLLBACK, TransactionDecision.ABSTAIN, TransactionDecision.COMMIT),
                scenario.decisions);
            return Result.ok("created");
        }));
        assertEquals(2, scenario.attempts);
        assertEquals(1, scenario.authorityCalls);
        assertEquals(1, scenario.provisions);
        assertEquals(List.of(TransactionDecision.ROLLBACK, TransactionDecision.ABSTAIN, TransactionDecision.COMMIT,
            TransactionDecision.COMMIT), scenario.decisions);
    }

    @Test
    void aRejectionAfterRetryDoesNotUndoTheProjection() {
        assertEquals(Result.err(new GroupFailure.InvitationUnavailable()), scenario.reconciler.executeWrite(() ->
            ++scenario.attempts == 1 ? miss() : Result.err(new GroupFailure.InvitationUnavailable())));
        assertTrue(scenario.projected);
        assertEquals(List.of(TransactionDecision.ROLLBACK, TransactionDecision.ABSTAIN, TransactionDecision.COMMIT,
            TransactionDecision.ROLLBACK), scenario.decisions);
    }

    @ParameterizedTest
    @EnumSource(IdentityVerificationFailure.class)
    void eventArrivalCannotOverrideAuthorityRejection(IdentityVerificationFailure failure) {
        scenario.authoritative = () -> {
            // Simulate an independently committed event during the authority call.
            scenario.projected = true;
            return Result.err(failure);
        };
        GroupFailure expected = switch (failure) {
            case INELIGIBLE -> new GroupFailure.IdentityIneligible();
            case UNAVAILABLE -> new GroupFailure.IdentityUnavailable();
        };
        assertEquals(Result.err(expected), scenario.reconciler.executeWrite(() -> {
            scenario.attempts++;
            return miss();
        }));
        assertTrue(scenario.projected);
        assertEquals(1, scenario.attempts);
        assertEquals(1, scenario.authorityCalls);
        assertEquals(0, scenario.provisions);
        assertEquals(List.of(TransactionDecision.ROLLBACK, TransactionDecision.ABSTAIN), scenario.decisions);
    }

    @Test
    void otherUsersMissingProjectionFailsBeforeAuthority() {
        assertThrows(IllegalStateException.class, () -> scenario.reconciler.executeWrite(() ->
            Result.err(new MissingCallerProjection(UUID.randomUUID()))));
        assertEquals(0, scenario.authorityCalls);
        assertEquals(0, scenario.provisions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mismatchedAuthorityBindingNeverProvisions(boolean wrongUser) {
        scenario.authoritative = () -> Result.ok(new VerifiedIdentity(wrongUser ? UUID.randomUUID() : USER,
            wrongUser ? SESSION : UUID.randomUUID(), Instant.EPOCH));
        assertThrows(IllegalStateException.class, () -> scenario.reconciler.executeWrite(UserProjectionReconcilerTests::miss));
        assertEquals(1, scenario.authorityCalls);
        assertEquals(0, scenario.provisions);
    }

    @Test
    void secondMissIsAnInvariantFailureNotAnotherRetry() {
        assertThrows(IllegalStateException.class, () -> scenario.reconciler.executeWrite(() -> {
            scenario.attempts++;
            return miss();
        }));
        assertEquals(2, scenario.attempts);
        assertEquals(1, scenario.authorityCalls);
        assertEquals(1, scenario.provisions);
        assertEquals(TransactionDecision.ROLLBACK, scenario.decisions.getLast());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void failedOrUncertainSegmentCompletionDoesNotPermitFurtherReplay(int failedSegment) {
        scenario.failCompletionOfSegment = failedSegment;
        assertSame(scenario.failure, assertThrows(IllegalStateException.class, () ->
            scenario.reconciler.executeWrite(() -> ++scenario.attempts == 1 ? miss() : Result.ok("created"))));
        assertEquals(failedSegment, scenario.segments);
        assertEquals(failedSegment == 4 ? 2 : 1, scenario.attempts);
        assertEquals(failedSegment == 1 ? 0 : 1, scenario.authorityCalls);
        assertEquals(failedSegment < 3 ? 0 : 1, scenario.provisions);
    }

    @Test
    void unexpectedCallbackAndProvisioningExceptionsAreNotRecoverySignals() {
        assertSame(scenario.failure, assertThrows(IllegalStateException.class, () ->
            scenario.reconciler.executeWrite(() -> { throw scenario.failure; })));
        assertEquals(0, scenario.authorityCalls);
        scenario.failProvision = true;
        assertSame(scenario.failure, assertThrows(IllegalStateException.class, () ->
            scenario.reconciler.executeWrite(() -> { scenario.attempts++; return miss(); })));
        assertEquals(1, scenario.attempts);
        assertEquals(1, scenario.authorityCalls);
        assertFalse(scenario.projected);
    }

    private static <T> Result<T, GroupWriteFailure> miss() {
        return Result.err(new MissingCallerProjection(USER));
    }

    private static final class Scenario implements Transactions {
        private final List<TransactionDecision> decisions = new ArrayList<>();
        private final IllegalStateException failure = new IllegalStateException("simulated infrastructure failure");
        private int attempts;
        private int authorityCalls;
        private int provisions;
        private int segments;
        private int failCompletionOfSegment;
        private boolean failProvision;
        private boolean active;
        private boolean projected;
        private Supplier<Result<VerifiedIdentity, IdentityVerificationFailure>> authoritative =
            () -> Result.ok(new VerifiedIdentity(USER, SESSION, Instant.EPOCH));
        private final IdentityContext identity = new IdentityContext() {
            @Override public Optional<UUID> userId() { return Optional.of(USER); }
            @Override public Optional<UUID> sessionId() { return Optional.of(SESSION); }
        };
        private final GroupUserRegistry registry = user -> {
            assertTrue(active);
            assertEquals(USER, user);
            provisions++;
            if (failProvision) throw failure;
            projected = true;
        };
        private final UserProjectionReconciler reconciler = new UserProjectionReconciler(this, identity, () -> {
            assertFalse(active);
            assertEquals(TransactionDecision.ROLLBACK, decisions.getLast());
            authorityCalls++;
            return execute(() -> TransactionOutcome.abstain(authoritative.get()));
        }, registry);

        @Override public <T> T execute(Supplier<TransactionOutcome<T>> operation) {
            assertFalse(active, "nested transaction");
            active = true;
            segments++;
            try {
                TransactionOutcome<T> outcome = operation.get();
                if (segments == failCompletionOfSegment) throw failure;
                decisions.add(outcome.decision());
                return outcome.result();
            } finally {
                active = false;
            }
        }
        @Override public void markRollbackOnly() { throw new UnsupportedOperationException(); }
        @Override public boolean isRollbackOnly() { throw new UnsupportedOperationException(); }
    }
}
