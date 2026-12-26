package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.di.OperationAdmission;
import java.util.Objects;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.ObjectProvider;

/** Required credential admission hook in security-enabled compositions. */
public final class CredentialAdmission implements OperationAdmission {
    private final ObjectProvider<AuthorizationContext> authorization;

    CredentialAdmission(ObjectProvider<AuthorizationContext> authorization) {
        this.authorization = Objects.requireNonNull(authorization);
    }

    @Override public void admit() {
        try {
            authorization.getObject();
        } catch (BeanCreationException failure) {
            SupplementaryCredentialRejected rejected = findRejected(failure);
            if (rejected != null) {
                throw rejected.certifyPreEntry();
            }
            throw failure;
        }
    }

    private static SupplementaryCredentialRejected findRejected(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof SupplementaryCredentialRejected rejected) {
                return rejected;
            }
            current = current.getCause();
        }
        return null;
    }
}
