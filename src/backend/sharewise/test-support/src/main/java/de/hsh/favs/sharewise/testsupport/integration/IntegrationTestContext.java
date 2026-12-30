package de.hsh.favs.sharewise.testsupport.integration;

import de.hsh.favs.sharewise.testsupport.database.TestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.IsolatedPostgresPool;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * Owns a fresh, migrated PostgreSQL database and an uncached production Spring context.
 * E2E tests own one instance per scenario; the Integration suite owns one shared instance. Closing the context releases its connection pool before database drop.
 * No Docker API or Spring TestContext caching participates in fixture creation.
 */
public final class IntegrationTestContext implements AutoCloseable {

    @FunctionalInterface
    public interface DatabasePreparation {
        /** Runs after Flyway migration but before the application context starts. */
        void prepare(TestDatabase database) throws Exception;
    }

    @FunctionalInterface
    public interface DatabaseSeed {
        void seed(Connection connection) throws SQLException;
    }

    /** Seeds as the application role in a physically committed, independently owned transaction. */
    public static void seedCommitted(TestDatabase database, DatabaseSeed seeder) throws SQLException {
        Objects.requireNonNull(database, "database");
        Objects.requireNonNull(seeder, "seeder");
        try (Connection connection = database.connectAsApplication()) {
            connection.setAutoCommit(false);
            try {
                seeder.seed(connection);
                connection.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    private final PostgresTestDatabase database;
    private final PostgresTestDatabase.ConnectionSettings connections;
    private final ConfigurableApplicationContext context;
    private final boolean ownsDatabase;
    private boolean closed;

    private IntegrationTestContext(PostgresTestDatabase database, PostgresTestDatabase.ConnectionSettings connections,
            ConfigurableApplicationContext context, boolean ownsDatabase) {
        this.database = database;
        this.connections = connections;
        this.context = context;
        this.ownsDatabase = ownsDatabase;
    }

    /** Starts an independent context with the supplied production application and test configurations. */
    public static IntegrationTestContext start(Class<?>... applicationSources) {
        return start(PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
            applicationSources);
    }

    /** Uses explicit credentials and a bounded pool for one disposable E2E application context. */
    public static IntegrationTestContext start(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        Class<?>... applicationSources
    ) {
        Objects.requireNonNull(connections, "connections");
        Objects.requireNonNull(preparation, "preparation");
        Objects.requireNonNull(applicationSources, "applicationSources");
        if (applicationSources.length == 0) {
            throw new IllegalArgumentException("At least one application source is required");
        }

        return start(connections, preparation, List.of("classpath:db/migration"), applicationSources);
    }

    /** Uses migration locations selected by the consuming application. */
    public static IntegrationTestContext start(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        List<String> migrationLocations,
        Class<?>... applicationSources
    ) {
        return startConfigured(connections, preparation, WebApplicationType.NONE, Map.of(), Map.of(), true,
            migrationLocations, applicationSources);
    }

    /** Starts a non-web application with extra Spring properties (destination URLs, trust files). */
    public static IntegrationTestContext start(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        Map<String, Object> properties,
        Class<?>... applicationSources
    ) {
        Objects.requireNonNull(properties, "properties");
        return start(connections, preparation, properties, Map.of(), applicationSources);
    }

    /** Starts a non-web application with extra properties and instance-owned singleton beans. */
    public static IntegrationTestContext start(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        Map<String, Object> properties,
        Map<String, Object> singletons,
        Class<?>... applicationSources
    ) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(singletons, "singletons");
        return startConfigured(connections, preparation, WebApplicationType.NONE, properties, singletons, true,
            List.of("classpath:db/migration"), applicationSources);
    }

    /** Starts the Integration suite's shared context with capacity for concurrent rollback operations. */
    public static IntegrationTestContext startShared(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        Class<?>... applicationSources
    ) {
        return startConfigured(connections, preparation, WebApplicationType.NONE, Map.of(), Map.of(), false,
            List.of("classpath:db/migration"), applicationSources);
    }

    /** Starts a real servlet HTTP application backed by a disposable migrated database. */
    public static IntegrationTestContext startServlet(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        Map<String, Object> webProperties,
        Class<?>... applicationSources
    ) {
        Objects.requireNonNull(webProperties, "webProperties");
        return startServlet(connections, preparation, webProperties, Map.of(), applicationSources);
    }

    /** Starts a servlet HTTP application with extra properties and instance-owned singleton beans. */
    public static IntegrationTestContext startServlet(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        Map<String, Object> webProperties,
        Map<String, Object> singletons,
        Class<?>... applicationSources
    ) {
        Objects.requireNonNull(webProperties, "webProperties");
        Objects.requireNonNull(singletons, "singletons");
        return startConfigured(connections, preparation, WebApplicationType.SERVLET, webProperties, singletons, true,
            List.of("classpath:db/migration"), applicationSources);
    }

    private static IntegrationTestContext startConfigured(
        PostgresTestDatabase.ConnectionSettings connections,
        DatabasePreparation preparation,
        WebApplicationType webType,
        Map<String, Object> overrides,
        Map<String, Object> singletons,
        boolean isolatedPool,
        List<String> migrationLocations,
        Class<?>... applicationSources
    ) {
        Objects.requireNonNull(connections, "connections");
        Objects.requireNonNull(preparation, "preparation");
        Objects.requireNonNull(applicationSources, "applicationSources");
        if (applicationSources.length == 0) {
            throw new IllegalArgumentException("At least one application source is required");
        }
        PostgresTestDatabase database = PostgresTestDatabase.createMigrated(connections,
            List.copyOf(migrationLocations).toArray(String[]::new));

        try {
            preparation.prepare(database);
            ConfigurableApplicationContext context = run(database, connections, webType, overrides, singletons,
                isolatedPool, applicationSources);
            return new IntegrationTestContext(database, connections, context, true);
        } catch (Throwable failure) {
            try {
                database.close();
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            if (failure instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Failed to prepare application test context", failure);
        }
    }

    /**
     * Starts a second, independent application context on this fixture's database, as a second
     * application instance would run against a shared database (for example concurrent event
     * publication relays). The peer never drops the database; close it before this fixture.
     */
    public IntegrationTestContext startPeer(Map<String, Object> properties, Class<?>... applicationSources) {
        requireOpen();
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(applicationSources, "applicationSources");
        if (applicationSources.length == 0) {
            throw new IllegalArgumentException("At least one application source is required");
        }
        ConfigurableApplicationContext peer = run(database, connections, WebApplicationType.NONE, properties, Map.of(),
            true, applicationSources);
        return new IntegrationTestContext(database, connections, peer, false);
    }

    private static ConfigurableApplicationContext run(
        PostgresTestDatabase database,
        PostgresTestDatabase.ConnectionSettings connections,
        WebApplicationType webType,
        Map<String, Object> overrides,
        Map<String, Object> singletons,
        boolean isolatedPool,
        Class<?>... applicationSources
    ) {
        Map<String, Object> properties = new LinkedHashMap<>();
        if (isolatedPool) {
            IsolatedPostgresPool.configure(properties);
        }
        properties.put("spring.datasource.url", database.jdbcUrl());
        properties.put("spring.datasource.username", PostgresTestDatabase.APPLICATION_USER);
        properties.put("spring.datasource.password", connections.applicationPassword());
        // Flyway has already migrated this fixture with the migrator, before context startup.
        properties.put("spring.flyway.enabled", "false");
        properties.put("spring.jpa.hibernate.ddl-auto", "validate");
        properties.put("spring.jpa.open-in-view", "false");
        if (webType == WebApplicationType.SERVLET) {
            properties.put("server.port", "0");
        }
        // Test-specific overrides must never replace the fixture's database or role ownership.
        for (Map.Entry<String, Object> entry : overrides.entrySet()) {
            if (entry.getKey().startsWith("spring.datasource.")
                    || entry.getKey().startsWith("spring.flyway.")) {
                throw new IllegalArgumentException("Cannot override fixture database or migration properties");
            }
            properties.put(entry.getKey(), entry.getValue());
        }

        return new SpringApplicationBuilder(applicationSources)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .web(webType)
            .initializers(application -> {
                application.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("isolated-postgres-fixture", properties));
                if (!singletons.isEmpty()) {
                    application.addBeanFactoryPostProcessor(factory -> {
                        for (Map.Entry<String, Object> entry : singletons.entrySet()) {
                            factory.registerSingleton(entry.getKey(), entry.getValue());
                        }
                    });
                }
            })
            .run();
    }

    public TestDatabase database() {
        requireOpen();
        return database;
    }

    public ConfigurableApplicationContext context() {
        requireOpen();
        return context;
    }

    /** Opens an independent, application-role connection for committed-state assertions. */
    public Connection connectAsApplication() throws SQLException {
        requireOpen();
        return database.connectAsApplication();
    }

    public DataSource dataSource() {
        return context().getBean(DataSource.class);
    }

    private void requireOpen() {
        if (closed || !context.isActive()) {
            throw new IllegalStateException("PostgreSQL application fixture is closed");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Throwable failure = null;
        try {
            context.close();
        } catch (RuntimeException | Error closeFailure) {
            failure = closeFailure;
        }
        try {
            if (ownsDatabase) {
                database.close();
            }
        } catch (RuntimeException | Error dropFailure) {
            if (failure == null) {
                failure = dropFailure;
            } else {
                failure.addSuppressed(dropFailure);
            }
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
    }
}
