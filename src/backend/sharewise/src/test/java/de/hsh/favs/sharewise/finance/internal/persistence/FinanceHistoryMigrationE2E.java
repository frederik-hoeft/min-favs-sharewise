package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Version-pinned upgrades of the financial history schema, including failed monetary-domain migrations. */
@Tag("e2e")
class FinanceHistoryMigrationE2E extends FinanceHistorySchemaTestBase {

    /**
     * Immediate predecessor of the P4.1a migration. Deliberate ordering alarm: when another migration
     * is merged before P4.1a's, update this constant (and reset local databases).
     */
    private static final String LAST_VERSION_BEFORE_P41A = "202611281110";
    private static final String P41A_VERSION = "202611281610";
    private static final String PAYMENT_DOMAINS_VERSION = "202612010910";
    private static final String SETTLEMENT_SUBJECT_VERSION = "202612031430";
    private static final String SETTLEMENT_SCHEMA_VERSION = "202612031431";

    @Test
    void settlementUpgradePreservesCommittedHistoryAcrossBothMigrations() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createBootstrapped()) {
            Flyway baseline = flyway(database).target(PAYMENT_DOMAINS_VERSION).load();
            baseline.migrate();
            assertEquals(MigrationVersion.fromVersion(PAYMENT_DOMAINS_VERSION), baseline.info().current().getVersion());
            try (Connection app = database.connectAsApplication(); Connection migrator = database.connectAsMigrator()) {
                seedGroups(migrator);
                seedExpense(app, KEY, "1", "10", "0", "10");
                execute(app, expense(GROUP, KEY, "2", SHARED_USER, "'Corrected'", "NULL", "20", "'fixed'", "false"));
                execute(app, allocation(GROUP, KEY, "2", SHARED_USER, "0"));
                execute(app, allocation(GROUP, KEY, "2", MEMBER, "20"));
                execute(app, journal(GROUP, "2", "expense", "update", SHARED_USER, KEY, "NULL"));
                execute(app, journal(GROUP, "3", "group", "update", SHARED_USER, "NULL", "'closed'"));
                execute(app, journal(GROUP, "4", "group", "update", SHARED_USER, "NULL", "'open'"));
                execute(app, "UPDATE finance.groups SET current_revision = 4 WHERE id = " + GROUP);
                execute(app, "UPDATE finance.actors SET deleted = true, upstream_revision = 2 WHERE group_id = "
                    + GROUP + " AND user_id = " + MEMBER);
                List<String> before = history(app);
                List<String> originalRootsAndActors = rootsAndActors(app);
                List<String> originalChecks = journalChecks(migrator);

                Flyway enumOnly = flyway(database).target(SETTLEMENT_SUBJECT_VERSION).load();
                assertEquals(1, enumOnly.migrate().migrationsExecuted, "Re-check pre-P5.1a migration ordering");
                assertEquals(MigrationVersion.fromVersion(SETTLEMENT_SUBJECT_VERSION), enumOnly.info().current().getVersion());
                enumOnly.validate();
                assertEquals(List.of("expense", "settlement", "group"), enumLabels(app, "finance.change_subject"));
                assertEquals("true", scalar(app, "SELECT (to_regclass('finance.settlements') IS NULL)::text"));
                assertEquals(originalChecks, journalChecks(migrator));
                assertEquals(before, history(app));
                assertEquals(originalRootsAndActors, rootsAndActors(app));
                SQLException rejected = assertThrows(SQLException.class,
                    () -> execute(app, journal(GROUP, "5", "settlement", "create", SHARED_USER, "NULL", "NULL")));
                assertEquals("23514", rejected.getSQLState());
                assertTrue(List.of(PAYLOAD_CHECK, KIND_CHECK).contains(constraintName(rejected)), rejected::getMessage);

                Flyway upgraded = flyway(database).target(SETTLEMENT_SCHEMA_VERSION).load();
                assertEquals(1, upgraded.migrate().migrationsExecuted, "Re-check enum/Settlement migration ordering");
                assertEquals(MigrationVersion.fromVersion(SETTLEMENT_SCHEMA_VERSION), upgraded.info().current().getVersion());
                upgraded.validate();
                assertEquals(List.of(SETTLEMENT_SUBJECT_VERSION, SETTLEMENT_SCHEMA_VERSION), strings(migrator,
                    "SELECT version FROM flyway.flyway_schema_history WHERE version > '" + PAYMENT_DOMAINS_VERSION
                        + "' AND success ORDER BY installed_rank"));
                assertEquals(before, history(app));
                assertEquals(originalRootsAndActors, rootsAndActors(app));
                assertEquals("4:0:0", scalar(app, "SELECT (SELECT count(*) FROM finance.change_records) || ':'"
                    + " || (SELECT count(*) FROM finance.change_records WHERE settlement_key IS NOT NULL) || ':'"
                    + " || (SELECT count(*) FROM finance.settlements)"));
                execute(app, settlement(GROUP, OTHER_KEY, "5", MEMBER, SHARED_USER, "1", "false"));
                execute(app, settlementJournal(GROUP, "5", "create", SHARED_USER, OTHER_KEY));
                execute(app, "UPDATE finance.groups SET current_revision = 5 WHERE id = " + GROUP);
                assertEquals("1", scalar(app, "SELECT count(*) FROM finance.change_records WHERE group_id = " + GROUP
                    + " AND revision = 5 AND settlement_key = " + OTHER_KEY));
            }
        }
    }

    @Test
    void migrationUpgradesThePreviousSchemaWithoutChangingExistingData() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createBootstrapped()) {
            FluentConfiguration configuration = flyway(database);
            Flyway baseline = configuration.target(LAST_VERSION_BEFORE_P41A).load();
            baseline.migrate();
            assertEquals(MigrationVersion.fromVersion(LAST_VERSION_BEFORE_P41A), baseline.info().current().getVersion());
            try (Connection app = database.connectAsApplication(); Connection migrator = database.connectAsMigrator()) {
                assertEquals("true", scalar(app, "SELECT (to_regclass('finance.expenses') IS NULL)::text"));
                seedGroups(migrator);
                execute(app, "INSERT INTO groups.users (id) VALUES (" + MEMBER + ")");
                execute(app, "INSERT INTO messaging.event_publication (id, listener_id, event_type, serialized_event,"
                    + " publication_date) VALUES ('40000000-0000-0000-0000-000000000001', 'test.listener', 'TestEvent',"
                    + " '{}', now())");
                String before = existingState(app);

                Flyway upgraded = configuration.target(P41A_VERSION).load();
                assertEquals(1, upgraded.migrate().migrationsExecuted,
                    "Re-check LAST_VERSION_BEFORE_P41A if another migration was merged before P4.1a");
                assertEquals(MigrationVersion.fromVersion(P41A_VERSION), upgraded.info().current().getVersion());
                upgraded.validate();

                assertEquals(before, existingState(app));
                execute(app, expense(GROUP, KEY, "1", SHARED_USER, "'After upgrade'", "NULL", "10", "'equal'", "false"));
            }
            try (Connection migrator = database.connectAsMigrator()) {
                assertEquals("1", scalar(migrator, """
                    SELECT count(*) FROM flyway.flyway_schema_history
                    WHERE script LIKE '%__finance_expenses_allocations_journal.sql' AND success
                    """));
            }
        }
    }

    @Test
    void paymentDomainUpgradePreservesAmountsUpToTheBound() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createBootstrapped()) {
            migrateToP41a(database);
            try (Connection app = database.connectAsApplication(); Connection migrator = database.connectAsMigrator()) {
                seedGroups(migrator);
                seedExpense(app, KEY, "1", "1", "0", "1");
                seedExpense(app, OTHER_KEY, "2", MAX_AMOUNT, MAX_AMOUNT, "0");
                List<String> before = history(app);

                Flyway upgraded = flyway(database).target(PAYMENT_DOMAINS_VERSION).load();
                assertEquals(1, upgraded.migrate().migrationsExecuted,
                    "Re-check PAYMENT_DOMAINS_VERSION if another migration was merged before the payment domains");
                assertEquals(MigrationVersion.fromVersion(PAYMENT_DOMAINS_VERSION), upgraded.info().current().getVersion());
                upgraded.validate();

                assertEquals(List.of("payment_minor0", "payment_minor1"), amountDomains(app));
                assertEquals(before, history(app));
                assertSqlState(app, "23514", expense(GROUP, KEY, "3", SHARED_USER, "'Above'", "NULL", ABOVE_MAX_AMOUNT,
                    "'fixed'", "false"));
            }
        }
    }

    @Test
    void paymentDomainUpgradeRejectsATotalAboveTheBoundWithoutChangingIt() throws SQLException {
        assertUpgradeRejected(ABOVE_MAX_AMOUNT, "1", "finance_payment_minor1_max",
            "UPDATE finance.expenses SET total_amount_minor = " + MAX_AMOUNT);
    }

    /** The share fails in the last statement, so this also proves that the earlier ones are rolled back. */
    @Test
    void paymentDomainUpgradeRejectsAShareAboveTheBoundWithoutChangingIt() throws SQLException {
        assertUpgradeRejected("1", ABOVE_MAX_AMOUNT, "finance_payment_minor0_max",
            "UPDATE finance.allocations SET amount_minor = " + MAX_AMOUNT);
    }

    private static void assertUpgradeRejected(String total, String share, String violatedCheck, String correction)
            throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createBootstrapped()) {
            migrateToP41a(database);
            try (Connection app = database.connectAsApplication(); Connection migrator = database.connectAsMigrator()) {
                seedGroups(migrator);
                seedExpense(app, KEY, "1", total, share, "0");
                List<String> before = history(app);

                Flyway upgraded = flyway(database).target(PAYMENT_DOMAINS_VERSION).load();
                FlywayException failure = assertThrows(FlywayException.class, upgraded::migrate);
                SQLException cause = assertInstanceOf(SQLException.class, rootCause(failure));
                assertEquals("23514", cause.getSQLState());
                assertTrue(String.valueOf(cause.getMessage()).contains(violatedCheck), cause::getMessage);

                assertEquals(MigrationVersion.fromVersion(P41A_VERSION), upgraded.info().current().getVersion());
                assertEquals("0", scalar(migrator, "SELECT count(*) FROM flyway.flyway_schema_history WHERE NOT success"));
                assertEquals(List.of("bignatural0", "bignatural1"), amountDomains(app));
                assertEquals("0", scalar(migrator, "SELECT count(*) FROM pg_type WHERE typnamespace = 'finance'::regnamespace"
                    + " AND typname IN ('payment_minor0', 'payment_minor1')"));
                assertEquals(before, history(app));

                // Nothing blocks a later attempt once the row has been corrected manually.
                execute(migrator, correction);
                assertEquals(1, upgraded.migrate().migrationsExecuted);
                assertEquals(List.of("payment_minor0", "payment_minor1"), amountDomains(app));
            }
        }
    }

    private static FluentConfiguration flyway(PostgresTestDatabase database) {
        return Flyway.configure()
            .dataSource(database.jdbcUrl(), PostgresTestDatabase.MIGRATOR_USER,
                database.connectionSettings().migratorPassword())
            .locations("classpath:db/migration").defaultSchema("flyway").schemas("flyway").outOfOrder(false);
    }

    private static void migrateToP41a(PostgresTestDatabase database) {
        Flyway baseline = flyway(database).target(P41A_VERSION).load();
        baseline.migrate();
        assertEquals(MigrationVersion.fromVersion(P41A_VERSION), baseline.info().current().getVersion());
    }

    /** One complete fixed-split version with both actors of {@link #GROUP}, written by the runtime role. */
    private static void seedExpense(Connection app, String key, String revision, String total, String payerShare,
            String memberShare) throws SQLException {
        execute(app, expense(GROUP, key, revision, SHARED_USER, "'Seed'", "'kept'", total, "'fixed'", "false"));
        execute(app, allocation(GROUP, key, revision, SHARED_USER, payerShare));
        execute(app, allocation(GROUP, key, revision, MEMBER, memberShare));
        execute(app, journal(GROUP, revision, "expense", "create", SHARED_USER, key, "NULL"));
    }

    private static List<String> rootsAndActors(Connection app) throws SQLException {
        List<String> rows = new ArrayList<>(strings(app, "SELECT g::text FROM finance.groups g ORDER BY id"));
        rows.addAll(strings(app, "SELECT a::text FROM finance.actors a ORDER BY group_id, user_id"));
        return rows;
    }

    private static List<String> journalChecks(Connection migrator) throws SQLException {
        return strings(migrator, "SELECT conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint"
            + " WHERE conrelid = 'finance.change_records'::regclass AND contype = 'c' ORDER BY conname");
    }

    /** Domains of the share and the total column. */
    private static List<String> amountDomains(Connection app) throws SQLException {
        return strings(app, "SELECT domain_name FROM information_schema.columns WHERE table_schema = 'finance'"
            + " AND table_name IN ('expenses', 'allocations')"
            + " AND column_name IN ('amount_minor', 'total_amount_minor') ORDER BY column_name");
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String existingState(Connection app) throws SQLException {
        return String.join("|",
            strings(app, "SELECT id || ':' || state || ':' || current_revision FROM finance.groups ORDER BY id")) + "#"
            + String.join("|", strings(app, "SELECT group_id || ':' || user_id || ':' || upstream_revision"
                + " FROM finance.actors ORDER BY group_id, user_id")) + "#"
            + scalar(app, "SELECT count(*) FROM groups.users WHERE id = " + MEMBER) + "#"
            + scalar(app, "SELECT listener_id FROM messaging.event_publication");
    }
}
