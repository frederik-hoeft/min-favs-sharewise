package de.hsh.favs.sharewise.testsupport.transactions;

import de.hsh.favs.sharewise.shared.infra.di.internal.OperationScopeAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionDecision;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionSegmentAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * One operation-scoped logical segment inside a test-owned physical Spring transaction.
 * This substitute never starts or finalizes a physical transaction. It deliberately cannot
 * model sequential segments, which require the real production transaction manager.
 */
public final class RollbackTransactions implements Transactions, TransactionSegmentAccess {

    private enum State { READY, ACTIVE, COMPLETED }

    private final OperationScopeAccess.ScopeLease scopeLease;
    private State state = State.READY;
    private Object segmentIdentity;
    private RollbackPhysicalTransactionOwner physicalOwner;
    private boolean rollbackOnly;
    private TransactionObservation observation;

    RollbackTransactions(OperationScopeAccess scopes) {
        scopeLease = Objects.requireNonNull(scopes).captureCurrent();
    }

    @Override
    public <T> T execute(Supplier<TransactionOutcome<T>> operation) {
        scopeLease.requireCurrent();
        Objects.requireNonNull(operation, "operation");
        if (state != State.READY) {
            // A swallowed nested invocation must not make the enclosing COMMIT look safe.
            if (state == State.ACTIVE) {
                rollbackOnly = true;
            }
            throw new IllegalStateException("Rollback-mode tests permit exactly one logical transaction segment");
        }
        // The owner was registered by IntegrationTestRunner before activating the scope.
        // A newly started REQUIRES_NEW transaction has its own synchronizations and cannot
        // be mistaken for the harness-owned transaction, even on the FIRST logical segment.
        physicalOwner = RollbackPhysicalTransactionOwner.requireCurrentOwner();
        segmentIdentity = new Object();
        state = State.ACTIVE;

        TransactionDecision requested = null;
        Object result = null;
        Throwable failure = null;
        try {
            TransactionOutcome<T> outcome = Objects.requireNonNull(operation.get(), "transaction outcome");
            requested = outcome.decision();
            result = outcome.result();
            if (requested == TransactionDecision.COMMIT && rollbackOnly) {
                throw new IllegalStateException("Cannot commit a rollback-only logical transaction segment");
            }
            return outcome.result();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            observation = new TransactionObservation(requested, result, rollbackOnly, failure, true);
            state = State.COMPLETED;
        }
    }

    @Override
    public SegmentLease captureCurrentSegment() {
        requireActiveSegment();
        Object identity = segmentIdentity;
        return () -> {
            requireActiveSegment();
            if (segmentIdentity != identity) {
                throw new IllegalStateException("Persistence resource belongs to another logical segment");
            }
        };
    }

    @Override
    public void markRollbackOnly() {
        requireActiveSegment();
        rollbackOnly = true;
    }

    @Override
    public boolean isRollbackOnly() {
        requireActiveSegment();
        return rollbackOnly;
    }

    /** A completed logical observation, not evidence of a physical commit or rollback. */
    public TransactionObservation observation() {
        scopeLease.requireCurrent();
        if (state != State.COMPLETED) {
            throw new IllegalStateException("No completed logical segment to inspect");
        }
        return observation;
    }

    /** Fails once the operation's logical segment has started, so test setup cannot write into it. */
    public void requireNotStarted() {
        scopeLease.requireCurrent();
        if (state != State.READY) {
            throw new IllegalStateException("The logical transaction segment has already started");
        }
    }

    private void requireActiveSegment() {
        scopeLease.requireCurrent();
        if (state != State.ACTIVE) {
            throw new IllegalStateException("No active logical transaction segment");
        }
        physicalOwner.requireCurrent();
    }
}
