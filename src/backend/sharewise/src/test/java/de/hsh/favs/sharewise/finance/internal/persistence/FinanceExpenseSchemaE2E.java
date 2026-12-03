package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Expense and Allocation physical constraints and their journal references. */
@Tag("e2e")
class FinanceExpenseSchemaE2E extends FinanceHistorySchemaTestBase {

    @Test
    void runtimeRoleRecordsVersionedHistoryAndGroupEntriesWithGroupLocalRevisions() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            // Version 1: equal split; the payer also participates and a zero share is a valid participant.
            assertEquals("false", scalar(app, "INSERT INTO finance.expenses (group_id, key, revision, payer_id, name,"
                + " total_amount_minor, split_strategy) VALUES (" + GROUP + "," + KEY + ",1," + SHARED_USER
                + ",'Dinner',100,'equal') RETURNING deleted::text"));
            execute(app, allocation(GROUP, KEY, "1", SHARED_USER, "100"));
            execute(app, allocation(GROUP, KEY, "1", MEMBER, "0"));
            assertEquals("true", scalar(app, journal(GROUP, "1", "expense", "create", SHARED_USER, KEY, "NULL")
                + " RETURNING (created_at = now())::text"));
            // Version 2: correction under the same key with the same payer and copied shares; version 3: deletion.
            // Another member may record either change.
            execute(app, expense(GROUP, KEY, "2", SHARED_USER, "'Dinner and drinks'", "'with tip'", "100", "'fixed'", "false"));
            execute(app, allocation(GROUP, KEY, "2", SHARED_USER, "100"));
            execute(app, allocation(GROUP, KEY, "2", MEMBER, "0"));
            execute(app, journal(GROUP, "2", "expense", "update", MEMBER, KEY, "NULL"));
            execute(app, expense(GROUP, KEY, "3", SHARED_USER, "'Dinner and drinks'", "'with tip'", "100", "'fixed'", "true"));
            execute(app, allocation(GROUP, KEY, "3", SHARED_USER, "100"));
            execute(app, allocation(GROUP, KEY, "3", MEMBER, "0"));
            execute(app, journal(GROUP, "3", "expense", "delete", MEMBER, KEY, "NULL"));
            // A group entry has no expense reference; MATCH SIMPLE skips the expense FK.
            execute(app, journal(GROUP, "4", "group", "update", SHARED_USER, "NULL", "'closed'"));
            // Revisions are group-local: revision 1 again in another group.
            execute(app, expense(OTHER_GROUP, OTHER_KEY, "1", OUTSIDER, "'Taxi'", "NULL", MAX_AMOUNT, "'equal'", "false"));
            execute(app, allocation(OTHER_GROUP, OTHER_KEY, "1", OUTSIDER, MAX_AMOUNT));
            execute(app, journal(OTHER_GROUP, "1", "expense", "create", OUTSIDER, OTHER_KEY, "NULL"));

            assertEquals(List.of("1:Dinner:100:equal:false", "2:Dinner and drinks:100:fixed:false",
                "3:Dinner and drinks:100:fixed:true"), strings(app, "SELECT revision || ':' || name || ':'"
                + " || total_amount_minor || ':' || split_strategy || ':' || deleted FROM finance.expenses"
                + " WHERE group_id = " + GROUP + " ORDER BY revision"));
            assertEquals("6", scalar(app, "SELECT count(*) FROM finance.allocations WHERE group_id = " + GROUP));
            assertEquals(List.of("1:expense:create", "2:expense:update", "3:expense:delete", "4:group:update"),
                strings(app, "SELECT revision || ':' || subject || ':' || kind FROM finance.change_records"
                    + " WHERE group_id = " + GROUP + " ORDER BY revision"));
        }
    }

    @Test
    void foreignKeysKeepEveryReferenceInsideItsGroup() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            execute(app, expense(OTHER_GROUP, OTHER_KEY, "1", OUTSIDER, "'Taxi'", "NULL", "10", "'equal'", "false"));

            assertSqlState(app, "23503", expense(GROUP, KEY, "1", OUTSIDER, "'Payer from B'", "NULL", "10", "'equal'", "false"));
            assertSqlState(app, "23503", expense(UNKNOWN_GROUP, KEY, "1", SHARED_USER, "'No root'", "NULL", "10", "'equal'", "false"));
            execute(app, expense(GROUP, KEY, "1", SHARED_USER, "'Dinner'", "NULL", "10", "'equal'", "false"));
            assertSqlState(app, "23503", allocation(GROUP, KEY, "1", OUTSIDER, "10"));
            assertSqlState(app, "23503", allocation(GROUP, KEY, "99", SHARED_USER, "10"));
            assertSqlState(app, "23503", journal(GROUP, "5", "expense", "update", SHARED_USER, KEY, "NULL"));
            assertSqlState(app, "23503", journal(GROUP, "6", "group", "update", OUTSIDER, "NULL", "'open'"));
            // The other group's (key, revision) exists, but never under this group.
            assertSqlState(app, "23503", journal(GROUP, "1", "expense", "create", SHARED_USER, OTHER_KEY, "NULL"));
            assertEquals("0", scalar(app, "SELECT count(*) FROM finance.change_records"));
        }
    }

    @Test
    void keysRejectDuplicateParticipantsRevisionsAndJournalEntries() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            execute(app, expense(GROUP, KEY, "1", SHARED_USER, "'Dinner'", "NULL", "10", "'equal'", "false"));
            execute(app, allocation(GROUP, KEY, "1", SHARED_USER, "10"));
            execute(app, journal(GROUP, "1", "expense", "create", SHARED_USER, KEY, "NULL"));

            assertSqlState(app, "23505", allocation(GROUP, KEY, "1", SHARED_USER, "0"));
            assertSqlState(app, "23505", expense(GROUP, OTHER_KEY, "1", SHARED_USER, "'Same revision'", "NULL", "10", "'equal'", "false"));
            assertSqlState(app, "23505", expense(GROUP, KEY, "1", SHARED_USER, "'Same version'", "NULL", "10", "'equal'", "false"));
            assertSqlState(app, "23505", journal(GROUP, "1", "group", "update", SHARED_USER, "NULL", "'open'"));
        }
    }

    @Test
    void columnDomainsLabelsAndBoundariesAreEnforced() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            Revisions revisions = new Revisions();

            assertSqlState(app, "23514", expenseNamed(revisions.next(), "''"));
            assertSqlState(app, "23514", expenseNamed(revisions.next(), "'   '"));
            // varchar would silently drop excess trailing spaces, so the overlong name ends in a letter.
            assertSqlState(app, "22001", expenseNamed(revisions.next(), "'" + "a".repeat(128) + "b'"));
            execute(app, expenseNamed(revisions.next(), "'" + "a".repeat(127) + "b'"));
            // Length counts code points: a supplementary-plane letter is one character.
            String revision = revisions.next();
            execute(app, expenseNamed(revision, "'" + "a".repeat(127) + "𝔸'"));
            assertEquals("128", scalar(app, "SELECT char_length(name)::text FROM finance.expenses"
                + " WHERE group_id = " + GROUP + " AND revision = " + revision));
            assertSqlState(app, "22001", expenseDescribed(revisions.next(), "'" + "d".repeat(1025) + "'"));
            execute(app, expenseDescribed(revisions.next(), "'" + "d".repeat(1024) + "'"));
            execute(app, expenseDescribed(revisions.next(), "NULL"));

            assertSqlState(app, "23514", expenseTotal(revisions.next(), "0"));
            assertSqlState(app, "23514", expenseTotal(revisions.next(), "-1"));
            execute(app, expenseTotal(revisions.next(), "1"));
            execute(app, expenseTotal(revisions.next(), MAX_AMOUNT));
            assertSqlState(app, "23514", expenseTotal(revisions.next(), ABOVE_MAX_AMOUNT));
            assertSqlState(app, "23514", expense(GROUP, KEY, "0", SHARED_USER, "'Zero'", "NULL", "1", "'equal'", "false"));
            assertSqlState(app, "22P02", expense(GROUP, KEY, revisions.next(), SHARED_USER, "'Percent'", "NULL", "1",
                "'percentage'", "false"));
            for (String column : List.of("group_id", "key", "revision", "payer_id", "name", "total_amount_minor",
                    "split_strategy", "deleted")) {
                assertSqlState(app, "23502", expenseWithNull(revisions.next(), column));
            }

            String allocated = revisions.next();
            execute(app, expense(GROUP, KEY, allocated, SHARED_USER, "'Shares'", "NULL", "1", "'fixed'", "false"));
            assertSqlState(app, "23514", allocation(GROUP, KEY, allocated, SHARED_USER, "-1"));
            assertSqlState(app, "23514", allocation(GROUP, KEY, allocated, SHARED_USER, ABOVE_MAX_AMOUNT));
            execute(app, allocation(GROUP, KEY, allocated, SHARED_USER, "0"));
            execute(app, allocation(GROUP, KEY, allocated, MEMBER, MAX_AMOUNT));
            String smallestShare = revisions.next();
            execute(app, expense(GROUP, KEY, smallestShare, SHARED_USER, "'Share'", "NULL", "1", "'fixed'", "false"));
            execute(app, allocation(GROUP, KEY, smallestShare, MEMBER, "1"));
            assertSqlState(app, "23502", allocation(GROUP, KEY, allocated, OUTSIDER, "NULL"));
            assertSqlState(app, "23514", journal(GROUP, "0", "group", "update", SHARED_USER, "NULL", "'open'"));
            assertSqlState(app, "23502", journal(GROUP, "NULL", "group", "update", SHARED_USER, "NULL", "'open'"));
            assertSqlState(app, "23502", "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id,"
                + " created_at, new_state) VALUES (" + GROUP + ",1,'group','update'," + SHARED_USER + ",NULL,'open')");
        }
    }

    @Test
    void referencedHistoryCannotBeDeletedAndNothingCascades() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication();
             Connection migrator = database.connectAsMigrator()) {
            seedGroups(database);
            execute(app, expense(GROUP, KEY, "1", SHARED_USER, "'Dinner'", "NULL", "10", "'equal'", "false"));
            execute(app, allocation(GROUP, KEY, "1", MEMBER, "10"));
            execute(app, journal(GROUP, "1", "expense", "create", SHARED_USER, KEY, "NULL"));

            assertSqlState(migrator, "23503", "DELETE FROM finance.actors WHERE group_id = " + GROUP + " AND user_id = " + MEMBER);
            assertSqlState(migrator, "23503", "DELETE FROM finance.actors WHERE group_id = " + GROUP + " AND user_id = " + SHARED_USER);
            assertSqlState(migrator, "23503", "DELETE FROM finance.groups WHERE id = " + GROUP);
            assertSqlState(migrator, "23503", "DELETE FROM finance.expenses WHERE group_id = " + GROUP);
            assertEquals("1:1:1", scalar(migrator, "SELECT (SELECT count(*) FROM finance.expenses) || ':'"
                + " || (SELECT count(*) FROM finance.allocations) || ':' || (SELECT count(*) FROM finance.change_records)"));
        }
    }

    @Test
    void crossRowInvariantsAreLeftToTheWriteOperation() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            // No allocations and no journal entry.
            execute(app, expense(GROUP, KEY, "1", SHARED_USER, "'Bare'", "NULL", "10", "'equal'", "false"));
            // Shares that do not sum to the total, and a journal kind that contradicts `deleted`.
            execute(app, expense(GROUP, OTHER_KEY, "3", SHARED_USER, "'Mismatch'", "NULL", "10", "'fixed'", "false"));
            execute(app, allocation(GROUP, OTHER_KEY, "3", SHARED_USER, "1"));
            execute(app, journal(GROUP, "3", "expense", "delete", SHARED_USER, OTHER_KEY, "NULL"));
            assertEquals("2", scalar(app, "SELECT count(*) FROM finance.expenses WHERE group_id = " + GROUP));
        }
    }

    private static String expenseNamed(String revision, String name) {
        return expense(GROUP, KEY, revision, SHARED_USER, name, "NULL", "1", "'equal'", "false");
    }

    private static String expenseDescribed(String revision, String description) {
        return expense(GROUP, KEY, revision, SHARED_USER, "'Described'", description, "1", "'equal'", "false");
    }

    private static String expenseTotal(String revision, String total) {
        return expense(GROUP, KEY, revision, SHARED_USER, "'Total'", "NULL", total, "'equal'", "false");
    }

    private static String expenseWithNull(String revision, String column) {
        List<String> values = new ArrayList<>(List.of(GROUP, KEY, revision, SHARED_USER, "'Nulls'", "NULL", "1",
            "'equal'", "false"));
        values.set(List.of("group_id", "key", "revision", "payer_id", "name", "description", "total_amount_minor",
            "split_strategy", "deleted").indexOf(column), "NULL");
        return expense(values.get(0), values.get(1), values.get(2), values.get(3), values.get(4), values.get(5),
            values.get(6), values.get(7), values.get(8));
    }
}
