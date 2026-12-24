package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredentialProvider;
import de.hsh.favs.sharewise.shared.infra.di.OperationScopedConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.ScopedServiceInitializer;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedServiceCredential;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/** Transfers independently verified Service JWT evidence into the operation snapshot. */
@Configuration(proxyBeanMethods = false)
public class ServiceCredentialConfiguration {

    @Bean
    @Scope("operation")
    ServiceState serviceCredentialState() {
        return new ServiceState();
    }

    @Bean
    ScopedServiceInitializer<ServiceState, VerifiedServiceCredential> serviceCredentialInitializer() {
        return new ScopedServiceInitializer<>() {
            @Override
            public Class<ServiceState> configurationType() {
                return ServiceState.class;
            }

            @Override
            public Class<VerifiedServiceCredential> inputType() {
                return VerifiedServiceCredential.class;
            }

            @Override
            public void initialize(ServiceState configuration, Optional<VerifiedServiceCredential> input) {
                configuration.seed(input);
            }
        };
    }

    @Bean
    @Scope("operation")
    AuthorizationCredentialProvider serviceCredentialProvider(ServiceState state) {
        return () -> state.candidate().map(VerifiedServiceCredential::candidate).map(List::of).orElseGet(List::of);
    }

    static final class ServiceState extends OperationScopedConfiguration {
        private Optional<VerifiedServiceCredential> candidate;

        void seed(Optional<VerifiedServiceCredential> input) {
            requireInitializing();
            if (candidate != null) {
                throw new IllegalStateException("Service credential input already initialized");
            }
            candidate = Objects.requireNonNull(input, "input");
        }

        @Override
        protected void validate() {
            if (candidate == null) {
                throw new IllegalStateException("Service credential input not initialized");
            }
        }

        Optional<VerifiedServiceCredential> candidate() {
            requireReady();
            return candidate;
        }
    }
}
