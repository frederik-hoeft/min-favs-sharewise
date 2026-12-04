package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.postgresql.util.PSQLException;

/** Shared fixed SQL fixtures and assertions for independently provisioned Finance history schema tests. */
abstract class FinanceHistorySchemaTestBase {

    // Fixed, test-owned SQL literals; no external input. Each test owns a disposable database.
    protected static final String GROUP = "'10000000-0000-0000-0000-000000000001'";
    protected static final String OTHER_GROUP = "'10000000-0000-0000-0000-000000000002'";
    protected static final String UNKNOWN_GROUP = "'10000000-0000-0000-0000-000000000009'";
    /** Actor in both groups: same user ID, different actor identities. */
    protected static final String SHARED_USER = "'20000000-0000-0000-0000-000000000001'";
    protected static final String MEMBER = "'20000000-0000-0000-0000-000000000002'";
    /** Actor only in {@link #OTHER_GROUP}. */
    protected static final String OUTSIDER = "'20000000-0000-0000-0000-000000000003'";
    protected static final String KEY = "'30000000-0000-0000-0000-000000000001'";
    protected static final String OTHER_KEY = "'30000000-0000-0000-0000-000000000002'";
    protected static final String PAYLOAD_CHECK = "finance_change_records_subject_payload_check";
    protected static final String KIND_CHECK = "finance_change_records_subject_kind_check";
    protected static final String MAX_AMOUNT = "2147483647";
    protected static final String ABOVE_MAX_AMOUNT = "2147483648";

    /** Original P4 history columns, stable across the added journal column. */
    protected static List<String> history(Connection app) throws SQLException {
        List<String> rows = new ArrayList<>(strings(app, "SELECT e::text FROM finance.expenses e ORDER BY group_id, key, revision"));
        rows.addAll(strings(app, "SELECT a::text FROM finance.allocations a ORDER BY group_id, expense_key, expense_revision, participant_id"));
        rows.addAll(strings(app, """
            SELECT ROW(group_id, revision, subject, kind, actor_id, created_at, expense_key, new_state)::text
            FROM finance.change_records ORDER BY group_id, revision
            """));
        return rows;
    }

    /** Complete current-schema history, including both journal keys and every Settlement column. */
    protected static List<String> allHistory(Connection app) throws SQLException {
        List<String> rows = new ArrayList<>(history(app));
        rows.addAll(strings(app, "SELECT ROW(group_id, revision, settlement_key)::text"
            + " FROM finance.change_records ORDER BY group_id, revision"));
        rows.addAll(strings(app, "SELECT s::text FROM finance.settlements s ORDER BY group_id, key, revision"));
        return rows;
    }

    /**
     * Seeds, as the migration role, two open roots; {@link #SHARED_USER} is an actor in both,
     * {@link #OUTSIDER} only in the other group.
     */
    protected static void seedGroups(PostgresTestDatabase database) throws SQLException {
        try (Connection migrator = database.connectAsMigrator()) {
            seedGroups(migrator);
        }
    }

    protected static void seedGroups(Connection migrator) throws SQLException {
        execute(migrator, "INSERT INTO finance.groups (id, state) VALUES (" + GROUP + ", 'open'), (" + OTHER_GROUP + ", 'open')");
        execute(migrator, "INSERT INTO finance.actors (group_id, user_id, deleted, upstream_revision) VALUES "
            + "(" + GROUP + "," + SHARED_USER + ",false,1), (" + GROUP + "," + MEMBER + ",false,1), "
            + "(" + OTHER_GROUP + "," + SHARED_USER + ",false,1), (" + OTHER_GROUP + "," + OUTSIDER + ",false,1)");
    }

    protected static String expense(String group, String key, String revision, String payer, String name,
            String description, String total, String strategy, String deleted) {
        return "INSERT INTO finance.expenses (group_id, key, revision, payer_id, name, description, total_amount_minor,"
            + " split_strategy, deleted) VALUES (" + String.join(",", group, key, revision, payer, name, description,
                total, strategy, deleted) + ")";
    }

    protected static String allocation(String group, String key, String revision, String participant, String amount) {
        return "INSERT INTO finance.allocations (group_id, expense_key, expense_revision, participant_id, amount_minor)"
            + " VALUES (" + String.join(",", group, key, revision, participant, amount) + ")";
    }

    protected static String journal(String group, String revision, String subject, String kind, String actor,
            String expenseKey, String newState) {
        return "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id, expense_key, new_state)"
            + " VALUES (" + String.join(",", group, revision, "'" + subject + "'", "'" + kind + "'", actor, expenseKey,
                newState) + ")";
    }

    protected static String settlement(String group, String key, String revision, String sender, String recipient,
            String amount, String deleted) {
        return "INSERT INTO finance.settlements (group_id, key, revision, sender_id, recipient_id, amount_minor, deleted)"
            + " VALUES (" + String.join(",", group, key, revision, sender, recipient, amount, deleted) + ")";
    }

    protected static String settlementJournal(String group, String revision, String kind, String actor, String key) {
        return journalWithSettlement(group, revision, "settlement", kind, actor, "NULL", key, "NULL");
    }

    protected static String journalWithSettlement(String group, String revision, String subject, String kind, String actor,
            String expenseKey, String settlementKey, String newState) {
        return "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id, expense_key,"
            + " settlement_key, new_state) VALUES (" + String.join(",", group, revision, "'" + subject + "'",
                "'" + kind + "'", actor, expenseKey, settlementKey, newState) + ")";
    }

    protected static List<String> enumLabels(Connection connection, String type) throws SQLException {
        return strings(connection, "SELECT enumlabel FROM pg_enum WHERE enumtypid = '" + type + "'::regtype"
            + " ORDER BY enumsortorder");
    }

    /** Distinct group-local revisions for independent single-row assertions. */
    protected static final class Revisions {
        private int next = 100;

        String next() {
            return Integer.toString(next++);
        }
    }

    protected static void assertSqlState(Connection connection, String expected, String sql) {
        // Autocommit makes every negative assertion an independent transaction.
        SQLException failure = assertThrows(SQLException.class, () -> execute(connection, sql), sql);
        assertEquals(expected, failure.getSQLState(), sql);
    }

    protected static String constraintName(SQLException failure) {
        PSQLException postgres = assertInstanceOf(PSQLException.class, failure);
        return java.util.Objects.requireNonNull(postgres.getServerErrorMessage()).getConstraint();
    }

    protected static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    protected static String scalar(Connection connection, String sql) throws SQLException {
        List<String> result = strings(connection, sql);
        assertEquals(1, result.size(), sql);
        return result.getFirst();
    }

    protected static List<String> strings(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            List<String> result = new ArrayList<>();
            while (rows.next()) {
                result.add(rows.getString(1));
            }
            return result;
        }
    }
}
