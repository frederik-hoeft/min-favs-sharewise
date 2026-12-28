package de.hsh.favs.sharewise.shared.infra.transactions;

import de.hsh.favs.sharewise.shared.infra.http.GuardRejection;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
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
    public Optional<GuardRejection> reject(DestinationId destination, InterServiceCall call) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return Optional.of(Rejection.INSTANCE);
        }
        return Optional.empty();
    }

    private static final class Rejection implements GuardRejection {
        private static final Rejection INSTANCE = new Rejection();

        @Override
        public String code() {
            return "transaction_active";
        }

        @Override
        public RuntimeException toException() {
            return new IllegalStateException("Inter-service HTTP cannot run under an active transaction");
        }
    }
}
