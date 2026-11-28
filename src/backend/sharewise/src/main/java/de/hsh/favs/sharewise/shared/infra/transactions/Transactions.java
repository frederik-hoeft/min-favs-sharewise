package de.hsh.favs.sharewise.shared.infra.transactions;

import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Executes explicitly owned, sequential database transaction segments within an operation.
 *
 * <p>The enclosing operation DI scope is independent of each physical transaction segment.
 * An outcome determines the final disposition of one segment; the returned application result
 * is available only after Spring completes that disposition.
 */
public interface Transactions {

    <T> T execute(Supplier<TransactionOutcome<T>> operation);

    /**
     * Abstains on success and rolls back on failure. This does not enforce a database read-only
     * transaction. Use {@link #execute} when the result does not determine the desired disposition.
     */
    default <T, E> Result<T, E> executeRead(Supplier<Result<T, E>> operation) {
        Objects.requireNonNull(operation, "operation");
        return execute(() -> {
            Result<T, E> result = operation.get();
            return result.isSuccess() ? TransactionOutcome.abstain(result) : TransactionOutcome.rollback(result);
        });
    }

    /** Commits on success and rolls back on failure; use {@link #execute} to commit intentional side effects on error. */
    default <T, E> Result<T, E> executeWrite(Supplier<Result<T, E>> operation) {
        Objects.requireNonNull(operation, "operation");
        return execute(() -> {
            Result<T, E> result = operation.get();
            return result.isSuccess() ? TransactionOutcome.commit(result) : TransactionOutcome.rollback(result);
        });
    }

    /** Prevents the currently active segment from committing. */
    void markRollbackOnly();

    /** Whether the currently active segment has been marked rollback-only. */
    boolean isRollbackOnly();
}
