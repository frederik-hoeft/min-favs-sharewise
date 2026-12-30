package de.hsh.favs.sharewise.finance.internal.persistence;

import de.hsh.favs.sharewise.testsupport.database.TestDatabase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;

/**
 * Test-only faults in a disposable database, installed by the migration role after the schema is
 * migrated, so no production code carries a test hook. Each fault point fails the running statement
 * of the application's own transaction once it has written its row, or fails the commit, while armed.
 * A sequence counts the attempted journal inserts; sequences are not transactional, so the count
 * survives every rollback and shows whether a write was attempted more than once.
 */
public final class FinanceFaultTriggers {

    /** Where a fault is raised. */
    public enum Point {
        /** After the root's revision was advanced. */
        ADVANCED_REVISION("groups"),
        /** After the expense version was inserted. */
        VERSION("expenses"),
        /** After a Settlement version was inserted. */
        SETTLEMENT_VERSION("settlements"),
        /** After a share was inserted. */
        SHARES("allocations"),
        /** After the journal entry was inserted. */
        JOURNAL("change_records"),
        /** After an actor was inserted or superseded. */
        ACTOR("actors"),
        /** At commit, through deferred constraint triggers on the journal and the actors. */
        COMMIT("commit");

        private final String target;

        Point(String target) {
            this.target = target;
        }
    }

    /** Creates the disarmed fault points; run it as the migration role after the schema is migrated. */
    public static final String DDL = """
        CREATE SCHEMA finance_test;
        CREATE TABLE finance_test.faults (target text PRIMARY KEY);
        CREATE SEQUENCE finance_test.journal_attempts;
        CREATE FUNCTION finance_test.fail_if_armed() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            IF TG_ARGV[0] = 'change_records' THEN
                PERFORM nextval('finance_test.journal_attempts');
            END IF;
            IF EXISTS (SELECT 1 FROM finance_test.faults WHERE target = TG_ARGV[0]) THEN
                RAISE EXCEPTION 'test fault: %%', TG_ARGV[0];
            END IF;
            RETURN NULL;
        END
        $$;
        CREATE TRIGGER test_fault AFTER UPDATE ON finance.groups
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('groups');
        CREATE TRIGGER test_fault AFTER INSERT ON finance.expenses
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('expenses');
        CREATE TRIGGER test_fault AFTER INSERT ON finance.settlements
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('settlements');
        CREATE TRIGGER test_fault AFTER INSERT ON finance.allocations
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('allocations');
        CREATE TRIGGER test_fault AFTER INSERT ON finance.change_records
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('change_records');
        CREATE TRIGGER test_fault AFTER INSERT OR UPDATE ON finance.actors
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('actors');
        CREATE CONSTRAINT TRIGGER test_commit_fault AFTER INSERT OR UPDATE ON finance.actors
            DEFERRABLE INITIALLY DEFERRED
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('commit');
        CREATE CONSTRAINT TRIGGER test_commit_fault AFTER INSERT ON finance.change_records
            DEFERRABLE INITIALLY DEFERRED
            FOR EACH ROW EXECUTE FUNCTION finance_test.fail_if_armed('commit');
        GRANT USAGE ON SCHEMA finance_test TO %1$s;
        GRANT SELECT ON finance_test.faults TO %1$s;
        GRANT USAGE ON SEQUENCE finance_test.journal_attempts TO %1$s;
        """.formatted(PostgresTestDatabase.APPLICATION_USER);

    private FinanceFaultTriggers() {
    }

    /** Installs {@link #DDL}; use as the database preparation of a test context. */
    public static void install(TestDatabase database) throws SQLException {
        try (Connection migrator = database.connectAsMigrator();
             Statement statement = migrator.createStatement()) {
            statement.execute(DDL);
        }
    }

    public static void arm(IntegrationTestContext fixture, Point point) throws SQLException {
        change(fixture, "INSERT INTO finance_test.faults (target) VALUES (?)", point);
    }

    public static void disarm(IntegrationTestContext fixture, Point point) throws SQLException {
        change(fixture, "DELETE FROM finance_test.faults WHERE target = ?", point);
    }

    /** Journal inserts attempted so far, committed or not. */
    public static long journalAttempts(IntegrationTestContext fixture) throws SQLException {
        try (Connection migrator = fixture.database().connectAsMigrator();
             Statement statement = migrator.createStatement();
             ResultSet row = statement.executeQuery(
                 "SELECT CASE WHEN is_called THEN last_value ELSE 0 END FROM finance_test.journal_attempts")) {
            row.next();
            return row.getLong(1);
        }
    }

    private static void change(IntegrationTestContext fixture, String sql, Point point) throws SQLException {
        Objects.requireNonNull(point, "point");
        try (Connection migrator = fixture.database().connectAsMigrator();
             PreparedStatement statement = migrator.prepareStatement(sql)) {
            statement.setString(1, point.target);
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("Fault point " + point + " was not in the expected state");
            }
        }
    }
}
