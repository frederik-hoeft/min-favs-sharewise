package de.hsh.favs.sharewise.testsupport.configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/** DB-free infrastructure for exercising real, independently selected Spring module compositions. */
@TestConfiguration(proxyBeanMethods = false)
@EnableWebMvc
public class RestrictedCompositionFixture {
    /** Context runners do not install the test-component exclusion used by SpringBootTest. */
    public static void excludeTestComponents(ConfigurableApplicationContext context) {
        context.getBeanFactory().registerSingleton("restrictedCompositionTestFilter", new TestComponentsFilter());
    }

    private static final class TestComponentsFilter extends TypeExcludeFilter {
        private final AnnotationTypeFilter delegate = new AnnotationTypeFilter(TestComponent.class);

        @Override public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
            return delegate.match(reader, factory);
        }

        @Override public boolean equals(Object other) { return other instanceof TestComponentsFilter; }
        @Override public int hashCode() { return TestComponentsFilter.class.hashCode(); }
    }

    @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }

    @Bean DataSource dataSource() {
        return new AbstractDataSource() {
            @Override public Connection getConnection() throws SQLException {
                throw new SQLException("Restricted composition must not use a database");
            }
            @Override public Connection getConnection(String username, String password) throws SQLException {
                return getConnection();
            }
        };
    }

    @Bean PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean DSLContext dslContext() { return DSL.using(SQLDialect.POSTGRES); }

    /**
     * Public-key Spring properties plus the generated pair so a test can mint matching evidence.
     * Only an authority composition receives the private key as a configuration property.
     */
    public record TrustMaterial(List<String> properties, KeyPair pair) { }

    public static List<String> trust(Path directory, String prefix, String issuer, boolean signing) throws Exception {
        return provision(directory, prefix, issuer, signing).properties();
    }

    public static TrustMaterial provision(Path directory, String prefix, String issuer, boolean signing)
            throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = generator.generateKeyPair();
        Path publicFile = Files.writeString(directory.resolve(prefix + "-public.pem"),
            pem("PUBLIC KEY", pair.getPublic().getEncoded()));
        List<String> values = new ArrayList<>(List.of(prefix + ".enabled=true", prefix + ".issuer=" + issuer,
            prefix + ".audience=sw-api-v1", prefix + ".keys[0].id=test",
            prefix + ".keys[0].public-key-file=" + publicFile));
        if (signing) {
            Path privateFile = Files.writeString(directory.resolve(prefix + "-private.pem"),
                pem("PRIVATE KEY", pair.getPrivate().getEncoded()));
            values.add(prefix + ".active-key-id=test");
            values.add(prefix + ".keys[0].private-key-file=" + privateFile);
        }
        return new TrustMaterial(List.copyOf(values), pair);
    }

    public static Set<String> routes(ApplicationContext context) {
        Set<String> routes = new TreeSet<>();
        context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods().forEach((mapping, handler) -> {
            Set<RequestMethod> methods = mapping.getMethodsCondition().getMethods();
            mapping.getPatternValues().forEach(path -> {
                if (methods.isEmpty()) {
                    routes.add("* " + path);
                } else {
                    methods.forEach(method -> routes.add(method + " " + path));
                }
            });
        });
        return Set.copyOf(routes);
    }

    public static Set<String> repositories(ApplicationContext context) {
        Set<String> repositories = new TreeSet<>();
        for (String bean : context.getBeanNamesForAnnotation(Repository.class)) {
            repositories.add(context.getType(bean).getSimpleName());
        }
        return Set.copyOf(repositories);
    }

    private static String pem(String kind, byte[] bytes) {
        return "-----BEGIN " + kind + "-----\n"
            + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(bytes)
            + "\n-----END " + kind + "-----\n";
    }
}
