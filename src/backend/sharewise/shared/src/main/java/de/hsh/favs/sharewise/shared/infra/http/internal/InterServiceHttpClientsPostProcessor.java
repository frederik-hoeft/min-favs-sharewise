package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientDefinition;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import java.util.Map;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AutowireCandidateQualifier;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.type.MethodMetadata;

/**
 * Registers qualified {@link InterServiceHttpClient} bean definitions whose
 * instances are supplied by {@link InterServiceHttpClientsAssembly}.
 */
public final class InterServiceHttpClientsPostProcessor implements BeanFactoryPostProcessor, PriorityOrdered {
    public static final String ASSEMBLY_BEAN = "interServiceHttpClientsAssembly";

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        String[] definitionBeans =
            beanFactory.getBeanNamesForType(InterServiceClientDefinition.class, false, false);
        if (definitionBeans.length == 0) {
            return;
        }
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
        for (String definitionBean : definitionBeans) {
            String clientName = requireClientQualifier(beanFactory, definitionBean);
            String beanName = "interServiceHttpClient." + clientName;
            GenericBeanDefinition definition = new GenericBeanDefinition();
            definition.setBeanClass(InterServiceHttpClient.class);
            definition.setDependsOn(ASSEMBLY_BEAN);
            definition.setInstanceSupplier(() -> beanFactory.getBean(ASSEMBLY_BEAN, InterServiceHttpClientsAssembly.class)
                .require(InterServiceClientName.of(clientName)));
            definition.addQualifier(new AutowireCandidateQualifier(InterServiceClient.class, clientName));
            registry.registerBeanDefinition(beanName, definition);
        }
    }

    private static String requireClientQualifier(ConfigurableListableBeanFactory beanFactory, String definitionBean) {
        BeanDefinition beanDefinition = beanFactory.getBeanDefinition(definitionBean);
        if (beanDefinition instanceof AnnotatedBeanDefinition annotated) {
            MethodMetadata method = annotated.getFactoryMethodMetadata();
            if (method != null && method.isAnnotated(InterServiceClient.class.getName())) {
                Map<String, Object> attributes = method.getAnnotationAttributes(InterServiceClient.class.getName());
                if (attributes != null && attributes.get("value") instanceof String value && !value.isBlank()) {
                    return value;
                }
            }
        }
        throw new IllegalStateException(
            "InterServiceClientDefinition bean '" + definitionBean + "' must declare @"
                + InterServiceClient.class.getSimpleName());
    }
}
