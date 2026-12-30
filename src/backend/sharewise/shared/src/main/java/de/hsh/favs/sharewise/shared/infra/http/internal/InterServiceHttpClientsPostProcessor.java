package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientDefinition;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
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
public final class InterServiceHttpClientsPostProcessor
        implements BeanFactoryPostProcessor, BeanPostProcessor, BeanFactoryAware, PriorityOrdered {
    public static final String ASSEMBLY_BEAN = "interServiceHttpClientsAssembly";
    static final String CLIENT_BEAN_PREFIX = "interServiceHttpClient.";

    private ConfigurableListableBeanFactory beanFactory;

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = (ConfigurableListableBeanFactory) beanFactory;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory;
        String[] definitionBeans =
            beanFactory.getBeanNamesForType(InterServiceClientDefinition.class, false, false);
        if (definitionBeans.length == 0) {
            return;
        }
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
        Set<String> qualifiers = new LinkedHashSet<>();
        for (String definitionBean : definitionBeans) {
            String clientName = requireClientQualifier(beanFactory, definitionBean);
            if (!qualifiers.add(clientName)) {
                throw new IllegalStateException("Duplicate HTTP client qualifier: " + clientName);
            }
            String beanName = CLIENT_BEAN_PREFIX + clientName;
            if (registry.containsBeanDefinition(beanName)) {
                throw new IllegalStateException("HTTP client bean already registered: " + beanName);
            }
            GenericBeanDefinition definition = new GenericBeanDefinition();
            definition.setBeanClass(InterServiceHttpClient.class);
            definition.setDependsOn(ASSEMBLY_BEAN);
            definition.setInstanceSupplier(() -> beanFactory.getBean(ASSEMBLY_BEAN, InterServiceHttpClientsAssembly.class)
                .require(InterServiceClientName.of(clientName)));
            definition.addQualifier(new AutowireCandidateQualifier(InterServiceClient.class, clientName));
            registry.registerBeanDefinition(beanName, definition);
        }
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof InterServiceClientDefinition definition) {
            String qualifier = requireClientQualifier(beanFactory, beanName);
            if (!definition.name().value().equals(qualifier)) {
                throw new IllegalStateException(
                    "HTTP client definition '" + definition.name().value()
                        + "' does not match @" + InterServiceClient.class.getSimpleName()
                        + "(\"" + qualifier + "\")");
            }
        }
        return bean;
    }

    static String requireClientQualifier(ConfigurableListableBeanFactory beanFactory, String definitionBean) {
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
