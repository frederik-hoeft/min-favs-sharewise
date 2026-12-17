package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Settlement version history, physical constraints and journal references. */
@Tag("e2e")
class FinanceSettlementSchemaE2E extends FinanceHistorySchemaTestBase {

    @Test
    void runtimeRoleRecordsSettlementVersionsWithRetainedPartiesAndGroupLocalKeys() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            execute(app, "UPDATE finance.actors SET deleted = true WHERE group_id = " + GROUP + " AND user_id = " + MEMBER);
            // Active sender, retained recipient. No independent timestamp or generated key.
            assertEquals("false", scalar(app, "INSERT INTO finance.settlements (group_id, key, revision, sender_id,"
                + " recipient_id, amount_minor) VALUES (" + GROUP + "," + KEY + ",1," + SHARED_USER + "," + MEMBER
                + ",1) RETURNING deleted::text"));
            execute(app, settlementJournal(GROUP, "1", "create", SHARED_USER, KEY));
            execute(app, settlement(GROUP, KEY, "2", SHARED_USER, MEMBER, MAX_AMOUNT, "false"));
            execute(app, settlementJournal(GROUP, "2", "update", SHARED_USER, KEY));
            execute(app, settlement(GROUP, KEY, "3", SHARED_USER, MEMBER, MAX_AMOUNT, "true"));
            execute(app, settlementJournal(GROUP, "3", "delete", SHARED_USER, KEY));
            // Retained sender, active recipient as journal author.
            execute(app, settlement(GROUP, OTHER_KEY, "4", MEMBER, SHARED_USER, "10", "false"));
            execute(app, settlementJournal(GROUP, "4", "create", SHARED_USER, OTHER_KEY));
            // Same key and revision in an independent group are legal.
            execute(app, settlement(OTHER_GROUP, KEY, "1", SHARED_USER, OUTSIDER, "10", "false"));
            execute(app, settlementJournal(OTHER_GROUP, "1", "create", OUTSIDER, KEY));
            execute(app, "UPDATE finance.groups SET current_revision = 4 WHERE id = " + GROUP);
            execute(app, "UPDATE finance.groups SET current_revision = 1 WHERE id = " + OTHER_GROUP);

            assertEquals(List.of("1:1:false", "2:" + MAX_AMOUNT + ":false", "3:" + MAX_AMOUNT + ":true"),
                strings(app, "SELECT revision || ':' || amount_minor || ':' || deleted FROM finance.settlements"
                    + " WHERE group_id = " + GROUP + " AND key = " + KEY + " AND sender_id = " + SHARED_USER
                    + " AND recipient_id = " + MEMBER + " ORDER BY revision"));
            assertEquals(List.of("1:create", "2:update", "3:delete", "4:create"), strings(app,
                "SELECT revision || ':' || kind FROM finance.change_records WHERE group_id = " + GROUP
                    + " AND subject = 'settlement' AND expense_key IS NULL AND new_state IS NULL AND actor_id = "
                    + SHARED_USER + " ORDER BY revision"));
            assertEquals("1", scalar(app, "SELECT count(*) FROM finance.settlements WHERE group_id = " + GROUP
                + " AND key = " + OTHER_KEY + " AND sender_id = " + MEMBER + " AND recipient_id = " + SHARED_USER));
            assertEquals("1", scalar(app, "SELECT count(*) FROM finance.change_records WHERE group_id = " + OTHER_GROUP
                + " AND revision = 1 AND settlement_key = " + KEY + " AND actor_id = " + OUTSIDER));
            assertEquals("5", scalar(app, "SELECT count(*) FROM finance.settlements"));
            assertEquals("5", scalar(app, "SELECT count(*) FROM finance.change_records"));
            assertEquals("5", scalar(app, "SELECT count(*) FROM finance.change_records c JOIN finance.settlements s"
                + " ON (c.group_id, c.settlement_key, c.revision) = (s.group_id, s.key, s.revision)"));
        }
    }

    @Test
    void settlementReferencesRequireExactGroupPartyAndVersion() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication();
             Connection migrator = database.connectAsMigrator()) {
            seedGroups(database);
            String unknownActor = "'20000000-0000-0000-0000-000000000009'";
            assertSqlState(app, "23503", settlement(UNKNOWN_GROUP, KEY, "1", SHARED_USER, MEMBER, "1", "false"));
            assertSqlState(app, "23503", settlement(GROUP, KEY, "1", unknownActor, MEMBER, "1", "false"));
            assertSqlState(app, "23503", settlement(GROUP, KEY, "1", SHARED_USER, unknownActor, "1", "false"));
            assertSqlState(app, "23503", settlement(GROUP, KEY, "1", OUTSIDER, MEMBER, "1", "false"));
            assertSqlState(app, "23503", settlement(GROUP, KEY, "1", SHARED_USER, OUTSIDER, "1", "false"));
            execute(app, settlement(GROUP, KEY, "1", SHARED_USER, MEMBER, "1", "false"));
            execute(app, settlement(OTHER_GROUP, OTHER_KEY, "2", SHARED_USER, OUTSIDER, "1", "false"));
            assertSqlState(app, "23503", settlementJournal(GROUP, "1", "create", SHARED_USER, OTHER_KEY));
            assertSqlState(app, "23503", settlementJournal(GROUP, "2", "create", SHARED_USER, KEY));
            assertSqlState(app, "23503", settlementJournal(GROUP, "2", "create", SHARED_USER, OTHER_KEY));
            assertSqlState(app, "23503", settlementJournal(GROUP, "1", "create", OUTSIDER, KEY));
            execute(app, settlementJournal(GROUP, "1", "create", SHARED_USER, KEY));

            // No Expense rows exist here: the Settlement FKs independently retain actors and history.
            List<String> before = allHistory(app);
            assertSqlState(migrator, "23503", "DELETE FROM finance.settlements WHERE group_id = " + GROUP);
            assertSqlState(migrator, "23503", "DELETE FROM finance.actors WHERE group_id = " + GROUP + " AND user_id = " + MEMBER);
            // Use the unjournaled other-group version so the journal's actor FK cannot mask the sender FK.
            assertSqlState(migrator, "23503", "DELETE FROM finance.actors WHERE group_id = " + OTHER_GROUP
                + " AND user_id = " + SHARED_USER);
            assertSqlState(migrator, "23503", "DELETE FROM finance.groups WHERE id = " + GROUP);
            assertEquals(before, allHistory(app));
        }
    }

    @Test
    void settlementVersionAndSharedJournalKeysRejectOccupiedCoordinates() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            // Deliberately seed both entity subjects at each coordinate to isolate journal uniqueness.
            for (String revision : List.of("1", "2", "3")) {
                execute(app, expense(GROUP, KEY, revision, SHARED_USER, "'Expense'", "NULL", "1", "'equal'", "false"));
                execute(app, settlement(GROUP, KEY, revision, SHARED_USER, MEMBER, "1", "false"));
            }
            assertSqlState(app, "23505", settlement(GROUP, KEY, "1", SHARED_USER, MEMBER, "1", "false"));
            assertConstraint(app, "23505", "finance_settlements_group_revision_unique",
                settlement(GROUP, OTHER_KEY, "1", SHARED_USER, MEMBER, "1", "false"));
            execute(app, journal(GROUP, "1", "expense", "create", SHARED_USER, KEY, "NULL"));
            execute(app, settlementJournal(GROUP, "2", "create", SHARED_USER, KEY));
            execute(app, journal(GROUP, "3", "group", "update", SHARED_USER, "NULL", "'closed'"));
            for (String revision : List.of("1", "2", "3")) {
                assertConstraint(app, "23505", "change_records_pkey",
                    journal(GROUP, revision, "expense", "create", SHARED_USER, KEY, "NULL"));
                assertConstraint(app, "23505", "change_records_pkey",
                    settlementJournal(GROUP, revision, "create", MEMBER, KEY));
                assertConstraint(app, "23505", "change_records_pkey",
                    journal(GROUP, revision, "group", "update", SHARED_USER, "NULL", "'open'"));
            }
            execute(app, settlement(OTHER_GROUP, KEY, "1", SHARED_USER, OUTSIDER, "1", "false"));
            execute(app, settlementJournal(OTHER_GROUP, "1", "create", SHARED_USER, KEY));
            assertEquals("4", scalar(app, "SELECT count(*) FROM finance.change_records"));
        }
    }

    @Test
    void settlementDomainsAndRequiredColumnsAreEnforced() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            Revisions revisions = new Revisions();
            for (String amount : List.of("0", "-1", ABOVE_MAX_AMOUNT)) {
                assertSqlState(app, "23514", settlement(GROUP, KEY, revisions.next(), SHARED_USER, MEMBER, amount, "false"));
            }
            execute(app, settlement(GROUP, KEY, revisions.next(), SHARED_USER, MEMBER, "1", "false"));
            execute(app, settlement(GROUP, KEY, revisions.next(), SHARED_USER, MEMBER, MAX_AMOUNT, "false"));
            for (String revision : List.of("0", "-1")) {
                assertSqlState(app, "23514", settlement(GROUP, KEY, revision, SHARED_USER, MEMBER, "1", "false"));
            }
            execute(app, settlement(GROUP, KEY, Long.toString(Long.MAX_VALUE), SHARED_USER, MEMBER, "1", "false"));
            assertConstraint(app, "23514", "finance_settlements_distinct_parties_check",
                settlement(GROUP, KEY, revisions.next(), SHARED_USER, SHARED_USER, "1", "false"));
            for (int column = 0; column < 7; column++) {
                List<String> values = new ArrayList<>(List.of(GROUP, KEY, revisions.next(), SHARED_USER, MEMBER, "1", "false"));
                values.set(column, "NULL");
                assertSqlState(app, "23502", settlement(values.get(0), values.get(1), values.get(2), values.get(3),
                    values.get(4), values.get(5), values.get(6)));
            }
            assertSqlState(app, "23502", "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id,"
                + " new_state) VALUES (" + GROUP + ",1,NULL,'update'," + SHARED_USER + ",'open')");
            assertSqlState(app, "23502", "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id,"
                + " new_state) VALUES (" + GROUP + ",1,'group',NULL," + SHARED_USER + ",'open')");
            assertConstraint(app, "23514", PAYLOAD_CHECK,
                settlementJournal(GROUP, "1", "create", SHARED_USER, "NULL"));
            assertConstraint(app, "23514", PAYLOAD_CHECK,
                journal(GROUP, "1", "expense", "create", SHARED_USER, "NULL", "NULL"));
        }
    }

    private static void assertConstraint(Connection connection, String expectedState, String expectedConstraint, String sql) {
        SQLException failure = assertThrows(SQLException.class, () -> execute(connection, sql), sql);
        assertEquals(expectedState, failure.getSQLState(), sql);
        assertEquals(expectedConstraint, constraintName(failure), sql);
    }
}
