package de.hsh.favs.sharewise.shared.infra.transactions;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import java.util.Optional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Refuses inter-service HTTP while a consumer database transaction is open.
 *
 * <p>Transaction-aware hosts register this guard. A database-independent
 * Messaging Gateway omits it so broker transaction state is not mistaken for
 * a consumer SQL transaction.
 */
public final class ActiveTransactionPreExecutionGuard implements PreExecutionGuard {
    @Override
    public Optional<DestinationHttpFailure> reject(DestinationId destination, DestinationCall call) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return Optional.of(DestinationHttpFailure.unavailable(destination, "transaction_active"));
        }
        return Optional.empty();
    }
}
