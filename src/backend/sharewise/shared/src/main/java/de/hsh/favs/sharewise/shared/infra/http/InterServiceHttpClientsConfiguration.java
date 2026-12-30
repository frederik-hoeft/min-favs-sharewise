package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.http.internal.InterServiceHttpClientsAssembly;
import de.hsh.favs.sharewise.shared.infra.http.internal.InterServiceHttpClientsPostProcessor;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Discovers named-client definitions and registration beans and registers
 * qualified {@link InterServiceHttpClient} beans.
 */
@Configuration(proxyBeanMethods = false)
public class InterServiceHttpClientsConfiguration {
    @Bean
    public static BeanFactoryPostProcessor interServiceHttpClients() {
        return new InterServiceHttpClientsPostProcessor();
    }

    @Bean(name = InterServiceHttpClientsPostProcessor.ASSEMBLY_BEAN, destroyMethod = "close")
    InterServiceHttpClientsAssembly interServiceHttpClientsAssembly(
            List<InterServiceClientDefinition> definitions,
            ObjectProvider<LogicalHandlerRegistration> logical,
            ObjectProvider<LogicalAttemptAdapterRegistration> adapters,
            ObjectProvider<AttemptHandlerRegistration> attempts,
            ObjectProvider<MiddlewareContribution> contributions,
            ObjectProvider<JwtSignatureService> signatures,
            ObjectProvider<DirectUserCredentialSource> credentials) {
        return new InterServiceHttpClientsAssembly(
            definitions, logical, adapters, attempts, contributions, signatures, credentials);
    }
}
