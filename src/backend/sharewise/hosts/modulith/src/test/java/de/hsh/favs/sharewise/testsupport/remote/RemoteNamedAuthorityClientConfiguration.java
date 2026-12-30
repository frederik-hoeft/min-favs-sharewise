package de.hsh.favs.sharewise.testsupport.remote;

import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientDefinition;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClientsConfiguration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareContribution;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.testsupport.http.CountingInterServiceHttpClient;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Host wiring that assembles the named authority HTTP client for remote
 * IAM/Groups E2E scenarios.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(InterServiceHttpClientsConfiguration.class)
public class RemoteNamedAuthorityClientConfiguration {
    @Bean
    JwtSignatureService remoteAuthoritySignatures(RemoteDestinationBinding destination) {
        return destination.signatures();
    }

    @Bean
    @InterServiceClient(InterServiceClientName.AUTHORITY)
    InterServiceClientDefinition remoteAuthorityClient(RemoteDestinationBinding destination) {
        return destination.definition();
    }

    @Bean
    MiddlewareContribution remoteAuthorityTemplate() {
        return HttpMiddlewareTemplates.contribution(
            HttpMiddlewareTemplates.authority(InterServiceClientName.authority()));
    }

    @Bean
    static CountingRemoteAuthorityClientPostProcessor countingRemoteAuthorityClient() {
        return new CountingRemoteAuthorityClientPostProcessor();
    }

    static final class CountingRemoteAuthorityClientPostProcessor implements BeanPostProcessor, BeanFactoryAware {
        private BeanFactory beanFactory;

        @Override
        public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
            this.beanFactory = beanFactory;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
            if (beanName.startsWith("interServiceHttpClient.")
                    && bean instanceof InterServiceHttpClient client
                    && !(bean instanceof CountingInterServiceHttpClient)) {
                RemoteDestinationBinding destination = beanFactory.getBean(RemoteDestinationBinding.class);
                return new CountingInterServiceHttpClient(client, destination.dispatchCounter());
            }
            return bean;
        }
    }
}
