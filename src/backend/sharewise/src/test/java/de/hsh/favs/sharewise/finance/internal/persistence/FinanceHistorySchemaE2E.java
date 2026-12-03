package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Current history catalog and append-only runtime privilege contract. */
@Tag("e2e")
class FinanceHistorySchemaE2E extends FinanceHistorySchemaTestBase {

    private static final String TABLES = "('finance.expenses'::regclass, 'finance.allocations'::regclass, "
        + "'finance.change_records'::regclass, 'finance.settlements'::regclass)";

    @Test
    void migratedSchemaDefinesColumnsKeysChecksEnumsAndOwnership() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication();
             Connection migrator = database.connectAsMigrator()) {
            assertEquals(List.of(
                "allocations.group_id:pg_catalog.uuid:NO:false:-",
                "allocations.expense_key:pg_catalog.uuid:NO:false:-",
                "allocations.expense_revision:finance.bignatural1:NO:false:-",
                "allocations.participant_id:pg_catalog.uuid:NO:false:-",
                "allocations.amount_minor:finance.payment_minor0:NO:false:-",
                "change_records.group_id:pg_catalog.uuid:NO:false:-",
                "change_records.revision:finance.bignatural1:NO:false:-",
                "change_records.subject:finance.change_subject:NO:false:-",
                "change_records.kind:finance.change_kind:NO:false:-",
                "change_records.actor_id:pg_catalog.uuid:NO:false:-",
                "change_records.created_at:pg_catalog.timestamptz:NO:true:-",
                "change_records.expense_key:pg_catalog.uuid:YES:false:-",
                "change_records.new_state:finance.group_state:YES:false:-",
                "change_records.settlement_key:pg_catalog.uuid:YES:false:-",
                "expenses.group_id:pg_catalog.uuid:NO:false:-",
                "expenses.key:pg_catalog.uuid:NO:false:-",
                "expenses.revision:finance.bignatural1:NO:false:-",
                "expenses.payer_id:pg_catalog.uuid:NO:false:-",
                "expenses.name:pg_catalog.varchar:NO:false:128",
                "expenses.description:pg_catalog.varchar:YES:false:1024",
                "expenses.total_amount_minor:finance.payment_minor1:NO:false:-",
                "expenses.split_strategy:finance.split_strategy:NO:false:-",
                "expenses.deleted:pg_catalog.bool:NO:true:-",
                "settlements.group_id:pg_catalog.uuid:NO:false:-",
                "settlements.key:pg_catalog.uuid:NO:false:-",
                "settlements.revision:finance.bignatural1:NO:false:-",
                "settlements.sender_id:pg_catalog.uuid:NO:false:-",
                "settlements.recipient_id:pg_catalog.uuid:NO:false:-",
                "settlements.amount_minor:finance.payment_minor1:NO:false:-",
                "settlements.deleted:pg_catalog.bool:NO:true:-"
            ), strings(app, """
                SELECT table_name || '.' || column_name || ':' || coalesce(domain_schema, udt_schema)
                    || '.' || coalesce(domain_name, udt_name) || ':' || is_nullable
                    || ':' || (column_default IS NOT NULL)::text
                    || ':' || coalesce(character_maximum_length::text, '-')
                FROM information_schema.columns
                WHERE table_schema = 'finance' AND table_name IN ('expenses', 'allocations', 'change_records', 'settlements')
                ORDER BY table_name, ordinal_position
                """));
            assertEquals(List.of("false", "false"), strings(app, "SELECT column_default FROM information_schema.columns"
                + " WHERE table_schema = 'finance' AND table_name IN ('expenses', 'settlements')"
                + " AND column_name = 'deleted' ORDER BY table_name"));
            assertEquals(List.of("now()"), strings(app, "SELECT column_default FROM information_schema.columns"
                + " WHERE table_schema = 'finance' AND table_name = 'change_records' AND column_name = 'created_at'"));

            assertEquals(List.of(
                "payment_minor0:finance.bignatural0:finance_payment_minor0_max:CHECK (((VALUE)::bigint <= 2147483647)):true",
                "payment_minor1:finance.bignatural1:finance_payment_minor1_max:CHECK (((VALUE)::bigint <= 2147483647)):true"
            ), strings(migrator, """
                SELECT t.typname || ':' || format_type(t.typbasetype, NULL) || ':' || c.conname || ':'
                    || pg_get_constraintdef(c.oid) || ':' || c.convalidated::text
                FROM pg_type t JOIN pg_constraint c ON c.contypid = t.oid
                WHERE t.typnamespace = 'finance'::regnamespace AND t.typname IN ('payment_minor0', 'payment_minor1')
                ORDER BY t.typname
                """));
            // The domains bound the values without narrowing their stored representation.
            assertEquals(List.of("amount_minor:bigint", "total_amount_minor:bigint"), strings(migrator, """
                SELECT attname || ':' || pg_basetype(atttypid)::text FROM pg_attribute
                WHERE attrelid IN ('finance.expenses'::regclass, 'finance.allocations'::regclass)
                    AND attname IN ('total_amount_minor', 'amount_minor')
                ORDER BY attname
                """));

            assertEquals("bigint", scalar(migrator, "SELECT pg_basetype(atttypid)::text FROM pg_attribute"
                + " WHERE attrelid = 'finance.settlements'::regclass AND attname = 'amount_minor'"));
            assertEquals(List.of("equal", "fixed"), enumLabels(app, "finance.split_strategy"));
            assertEquals(List.of("expense", "settlement", "group"), enumLabels(app, "finance.change_subject"));
            assertEquals(List.of("create", "update", "delete"), enumLabels(app, "finance.change_kind"));

            assertEquals(List.of(
                "allocations:p:group_id,expense_key,expense_revision,participant_id",
                "change_records:p:group_id,revision",
                "expenses:p:group_id,key,revision",
                "expenses:u:group_id,revision",
                "settlements:p:group_id,key,revision",
                "settlements:u:group_id,revision"
            ), sortedStrings(migrator, """
                SELECT source.relname || ':' || c.contype::text || ':' || (
                    SELECT string_agg(a.attname, ',' ORDER BY k.ord)
                    FROM unnest(c.conkey) WITH ORDINALITY k(num, ord)
                    JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.num)
                FROM pg_constraint c
                JOIN pg_class source ON source.oid = c.conrelid
                WHERE c.contype IN ('p', 'u') AND c.conrelid IN """ + TABLES));
            assertEquals("finance_expenses_group_revision_unique", scalar(migrator,
                "SELECT conname FROM pg_constraint WHERE contype = 'u' AND conrelid = 'finance.expenses'::regclass"));

            assertEquals("finance_settlements_group_revision_unique", scalar(migrator,
                "SELECT conname FROM pg_constraint WHERE contype = 'u' AND conrelid = 'finance.settlements'::regclass"));

            // Same-group composite FKs; MATCH SIMPLE ('s'), no cascades ('a' = NO ACTION).
            assertEquals(List.of(
                "allocations(group_id,expense_key,expense_revision)->expenses(group_id,key,revision):s:a:a",
                "allocations(group_id,participant_id)->actors(group_id,user_id):s:a:a",
                "change_records(group_id)->groups(id):s:a:a",
                "change_records(group_id,actor_id)->actors(group_id,user_id):s:a:a",
                "change_records(group_id,expense_key,revision)->expenses(group_id,key,revision):s:a:a",
                "change_records(group_id,settlement_key,revision)->settlements(group_id,key,revision):s:a:a",
                "expenses(group_id)->groups(id):s:a:a",
                "expenses(group_id,payer_id)->actors(group_id,user_id):s:a:a",
                "settlements(group_id)->groups(id):s:a:a",
                "settlements(group_id,recipient_id)->actors(group_id,user_id):s:a:a",
                "settlements(group_id,sender_id)->actors(group_id,user_id):s:a:a"
            ), sortedStrings(migrator, """
                SELECT source.relname || '(' || (
                        SELECT string_agg(a.attname, ',' ORDER BY k.ord)
                        FROM unnest(c.conkey) WITH ORDINALITY k(num, ord)
                        JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.num)
                    || ')->' || target.relname || '(' || (
                        SELECT string_agg(a.attname, ',' ORDER BY k.ord)
                        FROM unnest(c.confkey) WITH ORDINALITY k(num, ord)
                        JOIN pg_attribute a ON a.attrelid = c.confrelid AND a.attnum = k.num)
                    || '):' || c.confmatchtype::text || ':' || c.confupdtype::text || ':' || c.confdeltype::text
                FROM pg_constraint c
                JOIN pg_class source ON source.oid = c.conrelid
                JOIN pg_class target ON target.oid = c.confrelid
                WHERE c.contype = 'f' AND c.conrelid IN """ + TABLES));
            assertEquals("0", scalar(migrator, "SELECT count(*) FROM pg_constraint c JOIN pg_class target"
                + " ON target.oid = c.confrelid WHERE c.contype = 'f' AND c.conrelid IN " + TABLES
                + " AND target.relnamespace <> 'finance'::regnamespace"));
            assertEquals(List.of(
                "finance_change_records_subject_kind_check",
                "finance_change_records_subject_payload_check",
                "finance_expenses_name_not_blank",
                "finance_settlements_distinct_parties_check"
            ), sortedStrings(migrator, "SELECT conname FROM pg_constraint WHERE contype = 'c' AND conrelid IN " + TABLES));
            // Only the primary keys and the unique revision key; further indexes need a demonstrated query.
            assertEquals("6", scalar(migrator, "SELECT count(*) FROM pg_index WHERE indrelid IN " + TABLES));
            assertEquals("0", scalar(migrator, "SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal"
                + " AND tgrelid IN " + TABLES));

            assertEquals("0", scalar(migrator, "SELECT count(*) FROM pg_constraint WHERE conrelid IN " + TABLES
                + " AND (NOT convalidated OR condeferrable)"));
            assertEquals(List.of("sharewise_migrator", "sharewise_migrator", "sharewise_migrator", "sharewise_migrator"), strings(migrator,
                "SELECT tableowner FROM pg_tables WHERE schemaname = 'finance'"
                    + " AND tablename IN ('expenses', 'allocations', 'change_records', 'settlements') ORDER BY tablename"));
            for (String type : List.of("split_strategy", "change_subject", "change_kind", "payment_minor0", "payment_minor1")) {
                assertEquals("sharewise_migrator", scalar(migrator,
                    "SELECT pg_get_userbyid(typowner) FROM pg_type WHERE oid = 'finance." + type + "'::regtype"));
                assertEquals("true", scalar(app, "SELECT has_type_privilege('finance." + type + "', 'USAGE')::text"));
                assertEquals("false", scalar(app, "SELECT has_type_privilege('finance." + type
                    + "', 'USAGE WITH GRANT OPTION')::text"));
            }
            assertEquals("0", scalar(migrator, """
                SELECT count(*) FROM pg_type t
                CROSS JOIN LATERAL aclexplode(coalesce(t.typacl, acldefault('T', t.typowner))) a
                WHERE t.typnamespace = 'finance'::regnamespace
                    AND t.typname IN ('split_strategy', 'change_subject', 'change_kind', 'payment_minor0',
                        'payment_minor1')
                    AND (a.grantee = 0 OR (a.grantee = 'sharewise_app'::regrole AND a.is_grantable))
                    AND a.privilege_type = 'USAGE'
                """));
        }
    }

    @Test
    void runtimeRoleCanOnlyReadAndAppendHistory() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication();
             Connection migrator = database.connectAsMigrator()) {
            seedGroups(database);
            execute(app, expense(GROUP, KEY, "1", SHARED_USER, "'Dinner'", "NULL", "10", "'equal'", "false"));
            execute(app, allocation(GROUP, KEY, "1", SHARED_USER, "10"));
            execute(app, journal(GROUP, "1", "expense", "create", SHARED_USER, KEY, "NULL"));

            execute(app, settlement(GROUP, KEY, "2", SHARED_USER, MEMBER, "10", "false"));
            execute(app, settlementJournal(GROUP, "2", "create", MEMBER, KEY));
            List<String> before = allHistory(app);

            for (String table : List.of("expenses", "allocations", "change_records", "settlements")) {
                for (String privilege : List.of("SELECT", "INSERT")) {
                    assertEquals("true", scalar(app, "SELECT has_table_privilege('finance." + table + "', '" + privilege + "')::text"));
                }
                for (String privilege : List.of("UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN")) {
                    assertEquals("false", scalar(app, "SELECT has_table_privilege('finance." + table + "', '" + privilege + "')::text"),
                        table + " " + privilege);
                }
                for (String privilege : List.of("SELECT", "INSERT")) {
                    assertEquals("false", scalar(app, "SELECT has_table_privilege('finance." + table + "', '"
                        + privilege + " WITH GRANT OPTION')::text"));
                }
                assertSqlState(app, "42501", "DELETE FROM finance." + table);
                assertSqlState(app, "42501", "TRUNCATE finance." + table);
                assertSqlState(app, "42501", "ALTER TABLE finance." + table + " ADD COLUMN forbidden text");
            }
            assertEquals("0", scalar(migrator, """
                SELECT count(*) FROM pg_class t
                CROSS JOIN LATERAL aclexplode(coalesce(t.relacl, acldefault('r', t.relowner))) a
                WHERE t.oid IN """ + TABLES + " AND (a.grantee = 0 OR"
                    + " (a.grantee = 'sharewise_app'::regrole AND a.is_grantable))"));
            assertSqlState(app, "42501", "UPDATE finance.settlements SET amount_minor = 1");
            assertSqlState(app, "42501", "UPDATE finance.expenses SET name = 'Changed'");
            assertSqlState(app, "42501", "UPDATE finance.allocations SET amount_minor = 0");
            assertSqlState(app, "42501", "UPDATE finance.change_records SET kind = 'update'");
            assertSqlState(app, "42501", "CREATE TABLE finance.forbidden (id uuid)");
            for (String domain : List.of("payment_minor0", "payment_minor1")) {
                assertSqlState(app, "42501", "ALTER DOMAIN finance." + domain + " DROP CONSTRAINT finance_" + domain + "_max");
            }
            // P3 tables keep their privileges.
            for (String table : List.of("groups", "actors")) {
                for (String privilege : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
                    assertEquals("true", scalar(app, "SELECT has_table_privilege('finance." + table + "', '" + privilege + "')::text"));
                }
                assertEquals("false", scalar(app, "SELECT has_table_privilege('finance." + table + "', 'TRUNCATE')::text"));
            }
            assertEquals("1:1:2", scalar(app, "SELECT (SELECT count(*) FROM finance.expenses) || ':'"
                + " || (SELECT count(*) FROM finance.allocations) || ':' || (SELECT count(*) FROM finance.change_records)"));
            assertEquals(before, allHistory(app));
        }
    }

    /** Rows in code-point order, independent of the database collation. */
    private static List<String> sortedStrings(Connection connection, String sql) throws SQLException {
        return strings(connection, sql).stream().sorted().toList();
    }
}
