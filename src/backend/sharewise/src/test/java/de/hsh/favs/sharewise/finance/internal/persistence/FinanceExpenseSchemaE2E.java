package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/**
 * Physical contract of {@code finance.expenses}, {@code finance.allocations} and
 * {@code finance.change_records} (P4.1a: EXP-T01–T09, EXP-T11) including the bounded payment domains
 * (P4.2: EXM-T01, EXM-T02) and Settlement history (P5.1a: SET-T01–T08), independent of
 * generated jOOQ metadata.
 * Cross-row invariants belong to the P4.1b write operation and are deliberately not enforced here.
 */
@Tag("e2e")
class FinanceExpenseSchemaE2E {

    // Fixed, test-owned SQL literals; no external input. Each test owns a disposable database.
    private static final String GROUP = "'10000000-0000-0000-0000-000000000001'";
    private static final String OTHER_GROUP = "'10000000-0000-0000-0000-000000000002'";
    private static final String UNKNOWN_GROUP = "'10000000-0000-0000-0000-000000000009'";
    /** Actor in both groups: same user ID, different actor identities. */
    private static final String SHARED_USER = "'20000000-0000-0000-0000-000000000001'";
    private static final String MEMBER = "'20000000-0000-0000-0000-000000000002'";
    /** Actor only in {@link #OTHER_GROUP}. */
    private static final String OUTSIDER = "'20000000-0000-0000-0000-000000000003'";
    private static final String KEY = "'30000000-0000-0000-0000-000000000001'";
    private static final String OTHER_KEY = "'30000000-0000-0000-0000-000000000002'";
    private static final String TABLES = "('finance.expenses'::regclass, 'finance.allocations'::regclass, "
        + "'finance.change_records'::regclass, 'finance.settlements'::regclass)";
    /**
     * Immediate predecessor of the P4.1a migration. Deliberate ordering alarm: when another migration
     * is merged before P4.1a's, update this constant (and reset local databases).
     */
    private static final String LAST_VERSION_BEFORE_P41A = "202611281110";
    private static final String P41A_VERSION = "202611281610";
    private static final String PAYMENT_DOMAINS_VERSION = "202612010910";
    private static final String SETTLEMENT_SUBJECT_VERSION = "202612031430";
    private static final String SETTLEMENT_SCHEMA_VERSION = "202612031431";
    private static final String PAYLOAD_CHECK = "finance_change_records_subject_payload_check";
    private static final String KIND_CHECK = "finance_change_records_subject_kind_check";
    private static final String MAX_AMOUNT = "2147483647";
    private static final String ABOVE_MAX_AMOUNT = "2147483648";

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
    void journalChecksAcceptExactlyTheNineValidSubjectKindPayloadCombinations() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            List<String> accepted = new ArrayList<>();
            int revision = 0;
            for (String subject : List.of("expense", "settlement", "group")) {
                for (String kind : List.of("create", "update", "delete")) {
                    for (boolean withExpense : List.of(false, true)) {
                        for (boolean withSettlement : List.of(false, true)) {
                            for (String state : List.of("NULL", "provisioning", "open", "closed", "archived")) {
                                revision++;
                                String combination = verifyJournalCombination(app, revision, subject, kind,
                                    withExpense, withSettlement, state);
                                if (combination != null) {
                                    accepted.add(combination);
                                }
                            }
                        }
                    }
                }
            }
            assertEquals(180, revision);
            assertEquals(List.of(
                "expense/create/key/-/NULL", "expense/update/key/-/NULL", "expense/delete/key/-/NULL",
                "settlement/create/-/key/NULL", "settlement/update/-/key/NULL", "settlement/delete/-/key/NULL",
                "group/update/-/-/open", "group/update/-/-/closed", "group/update/-/-/archived"), accepted);
            assertEquals("9", scalar(app, "SELECT count(*) FROM finance.change_records"));
        }
    }

    /** Test one matrix cell with real FK targets, including both targets for invalid dual-key rows. */
    private static String verifyJournalCombination(Connection app, int revision, String subject, String kind,
            boolean withExpense, boolean withSettlement, String state) throws SQLException {
        String coordinate = Integer.toString(revision);
        String key = "'31000000-0000-0000-0000-" + String.format(Locale.ROOT, "%012d", revision) + "'";
        if (withExpense) {
            execute(app, expense(GROUP, key, coordinate, SHARED_USER, "'Matrix'", "NULL", "1", "'equal'", "false"));
        }
        if (withSettlement) {
            execute(app, settlement(GROUP, key, coordinate, SHARED_USER, MEMBER, "1", "false"));
        }
        String newState = state.equals("NULL") ? "NULL" : "'" + state + "'";
        String combination = subject + "/" + kind + "/" + (withExpense ? "key" : "-")
            + "/" + (withSettlement ? "key" : "-") + "/" + state;
        String sql = journalWithSettlement(GROUP, coordinate, subject, kind, SHARED_USER,
            withExpense ? key : "NULL", withSettlement ? key : "NULL", newState);
        boolean payloadValid = switch (subject) {
            case "expense" -> withExpense && !withSettlement && state.equals("NULL");
            case "settlement" -> !withExpense && withSettlement && state.equals("NULL");
            case "group" -> !withExpense && !withSettlement && List.of("open", "closed", "archived").contains(state);
            default -> throw new IllegalArgumentException(subject);
        };
        boolean kindValid = !subject.equals("group") || kind.equals("update");
        if (payloadValid && kindValid) {
            execute(app, sql);
            return combination;
        }
        SQLException failure = assertThrows(SQLException.class, () -> execute(app, sql), combination);
        assertEquals("23514", failure.getSQLState(), combination);
        List<String> violated = new ArrayList<>();
        if (!payloadValid) {
            violated.add(PAYLOAD_CHECK);
        }
        if (!kindValid) {
            violated.add(KIND_CHECK);
        }
        String constraint = constraintName(failure);
        assertTrue(violated.contains(constraint), () -> combination + " must name one of " + violated + ": " + constraint);
        return null;
    }

    @Test
    void groupEntryWithoutAnyPayloadIsRejectedRatherThanUnknown() throws SQLException {
        try (PostgresTestDatabase database = PostgresTestDatabase.createMigrated();
             Connection app = database.connectAsApplication()) {
            seedGroups(database);
            SQLException failure = assertThrows(SQLException.class,
                () -> execute(app, journal(GROUP, "1", "group", "update", SHARED_USER, "NULL", "NULL")));
            assertEquals("23514", failure.getSQLState());
            assertTrue(String.valueOf(failure.getMessage()).contains("finance_change_records_subject_payload_check"),
                failure::getMessage);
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

    /** Original P4 history columns, stable across the added journal column. */
    private static List<String> history(Connection app) throws SQLException {
        List<String> rows = new ArrayList<>(strings(app, "SELECT e::text FROM finance.expenses e ORDER BY group_id, key, revision"));
        rows.addAll(strings(app, "SELECT a::text FROM finance.allocations a ORDER BY group_id, expense_key, expense_revision, participant_id"));
        rows.addAll(strings(app, """
            SELECT ROW(group_id, revision, subject, kind, actor_id, created_at, expense_key, new_state)::text
            FROM finance.change_records ORDER BY group_id, revision
            """));
        return rows;
    }

    /** Complete current-schema history, including both journal keys and every Settlement column. */
    private static List<String> allHistory(Connection app) throws SQLException {
        List<String> rows = new ArrayList<>(history(app));
        rows.addAll(strings(app, "SELECT ROW(group_id, revision, settlement_key)::text"
            + " FROM finance.change_records ORDER BY group_id, revision"));
        rows.addAll(strings(app, "SELECT s::text FROM finance.settlements s ORDER BY group_id, key, revision"));
        return rows;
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

    /**
     * Seeds, as the migration role, two open roots; {@link #SHARED_USER} is an actor in both,
     * {@link #OUTSIDER} only in the other group.
     */
    private static void seedGroups(PostgresTestDatabase database) throws SQLException {
        try (Connection migrator = database.connectAsMigrator()) {
            seedGroups(migrator);
        }
    }

    private static void seedGroups(Connection migrator) throws SQLException {
        execute(migrator, "INSERT INTO finance.groups (id, state) VALUES (" + GROUP + ", 'open'), (" + OTHER_GROUP + ", 'open')");
        execute(migrator, "INSERT INTO finance.actors (group_id, user_id, deleted, upstream_revision) VALUES "
            + "(" + GROUP + "," + SHARED_USER + ",false,1), (" + GROUP + "," + MEMBER + ",false,1), "
            + "(" + OTHER_GROUP + "," + SHARED_USER + ",false,1), (" + OTHER_GROUP + "," + OUTSIDER + ",false,1)");
    }

    private static String existingState(Connection app) throws SQLException {
        return String.join("|",
            strings(app, "SELECT id || ':' || state || ':' || current_revision FROM finance.groups ORDER BY id")) + "#"
            + String.join("|", strings(app, "SELECT group_id || ':' || user_id || ':' || upstream_revision"
                + " FROM finance.actors ORDER BY group_id, user_id")) + "#"
            + scalar(app, "SELECT count(*) FROM groups.users WHERE id = " + MEMBER) + "#"
            + scalar(app, "SELECT listener_id FROM messaging.event_publication");
    }

    private static String expense(String group, String key, String revision, String payer, String name,
            String description, String total, String strategy, String deleted) {
        return "INSERT INTO finance.expenses (group_id, key, revision, payer_id, name, description, total_amount_minor,"
            + " split_strategy, deleted) VALUES (" + String.join(",", group, key, revision, payer, name, description,
                total, strategy, deleted) + ")";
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

    private static String allocation(String group, String key, String revision, String participant, String amount) {
        return "INSERT INTO finance.allocations (group_id, expense_key, expense_revision, participant_id, amount_minor)"
            + " VALUES (" + String.join(",", group, key, revision, participant, amount) + ")";
    }

    private static String journal(String group, String revision, String subject, String kind, String actor,
            String expenseKey, String newState) {
        return "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id, expense_key, new_state)"
            + " VALUES (" + String.join(",", group, revision, "'" + subject + "'", "'" + kind + "'", actor, expenseKey,
                newState) + ")";
    }

    private static String settlement(String group, String key, String revision, String sender, String recipient,
            String amount, String deleted) {
        return "INSERT INTO finance.settlements (group_id, key, revision, sender_id, recipient_id, amount_minor, deleted)"
            + " VALUES (" + String.join(",", group, key, revision, sender, recipient, amount, deleted) + ")";
    }

    private static String settlementJournal(String group, String revision, String kind, String actor, String key) {
        return journalWithSettlement(group, revision, "settlement", kind, actor, "NULL", key, "NULL");
    }

    private static String journalWithSettlement(String group, String revision, String subject, String kind, String actor,
            String expenseKey, String settlementKey, String newState) {
        return "INSERT INTO finance.change_records (group_id, revision, subject, kind, actor_id, expense_key,"
            + " settlement_key, new_state) VALUES (" + String.join(",", group, revision, "'" + subject + "'",
                "'" + kind + "'", actor, expenseKey, settlementKey, newState) + ")";
    }

    private static List<String> enumLabels(Connection connection, String type) throws SQLException {
        return strings(connection, "SELECT enumlabel FROM pg_enum WHERE enumtypid = '" + type + "'::regtype"
            + " ORDER BY enumsortorder");
    }

    /** Distinct group-local revisions for independent single-row assertions. */
    private static final class Revisions {
        private int next = 100;

        String next() {
            return Integer.toString(next++);
        }
    }

    private static void assertSqlState(Connection connection, String expected, String sql) {
        // Autocommit makes every negative assertion an independent transaction.
        SQLException failure = assertThrows(SQLException.class, () -> execute(connection, sql), sql);
        assertEquals(expected, failure.getSQLState(), sql);
    }

    private static void assertConstraint(Connection connection, String expectedState, String expectedConstraint, String sql) {
        SQLException failure = assertThrows(SQLException.class, () -> execute(connection, sql), sql);
        assertEquals(expectedState, failure.getSQLState(), sql);
        assertEquals(expectedConstraint, constraintName(failure), sql);
    }

    private static String constraintName(SQLException failure) {
        PSQLException postgres = assertInstanceOf(PSQLException.class, failure);
        return java.util.Objects.requireNonNull(postgres.getServerErrorMessage()).getConstraint();
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String scalar(Connection connection, String sql) throws SQLException {
        List<String> result = strings(connection, sql);
        assertEquals(1, result.size(), sql);
        return result.getFirst();
    }

    /** Rows in code-point order, independent of the database collation. */
    private static List<String> sortedStrings(Connection connection, String sql) throws SQLException {
        return strings(connection, sql).stream().sorted().toList();
    }

    private static List<String> strings(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            List<String> result = new ArrayList<>();
            while (rows.next()) {
                result.add(rows.getString(1));
            }
            return result;
        }
    }
}
