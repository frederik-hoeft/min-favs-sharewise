package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.tools.jdbc.MockConnection;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.Test;

/** Offline SQL rendering check; real multiset mapping and snapshot behavior belong to PostgreSQL E2E. */
class JooqFinancialHistoryQueryTests {

    @Test
    void generatedPathCorrelatesAllVersionCoordinatesInOneSelect() throws SQLException {
        List<String> statements = new ArrayList<>();
        SQLException captureOnly = new SQLException("Stop before execution", "57014");
        try (MockConnection connection = new MockConnection(context -> {
            statements.add(context.sql());
            throw captureOnly;
        })) {
            JooqFinancialHistoryStore store = new JooqFinancialHistoryStore(
                    () -> DSL.using(connection, SQLDialect.POSTGRES));
            DataAccessException failure = assertThrows(DataAccessException.class, () ->
                    store.latestExpenseVersion(UUID.randomUUID(), UUID.randomUUID()));
            assertSame(captureOnly, failure.getCause());
        }
        assertEquals(1, statements.size(), statements::toString);
        String sql = statements.getFirst();
        assertTrue(sql.startsWith("select "), sql);
        assertTrue(sql.contains("order by \"finance\".\"expenses\".\"revision\" desc"), sql);
        assertTrue(!sql.contains("for update"), sql);
        Matcher alias = Pattern.compile("\"finance\"\\.\"allocations\"(?: as)? (\"[^\"]+\")").matcher(sql);
        assertTrue(alias.find(), sql);
        String child = alias.group(1);
        assertCorrelation(sql, child, "group_id", "group_id");
        assertCorrelation(sql, child, "expense_key", "key");
        assertCorrelation(sql, child, "expense_revision", "revision");
    }

    @Test
    void settlementAppendGuardProjectsBothLatestFactsFromOneRowBeforeAnyInsert() throws SQLException {
        List<String> statements = new ArrayList<>();
        UUID group = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        FinancialRevision revision = new FinancialRevision(1);
        SettlementVersion version = new SettlementVersion(group, UUID.randomUUID(), revision, sender,
                UUID.randomUUID(), new ExpenseAmount(1), false);
        try (MockConnection connection = new MockConnection(context -> {
            statements.add(context.sql());
            throw new SQLException("Stop before execution", "57014");
        })) {
            JooqFinancialHistoryStore store = new JooqFinancialHistoryStore(
                    () -> DSL.using(connection, SQLDialect.POSTGRES));
            assertThrows(DataAccessException.class, () -> store.append(new FinancialGroup(group,
                    FinancialGroupState.OPEN, revision), sender, new SettlementChange(version, ChangeKind.CREATE)));
        }
        assertEquals(1, statements.size(), statements::toString);
        String sql = statements.getFirst();
        assertTrue(sql.contains("latest_revision") && sql.contains("latest_deleted"), sql);
        assertEquals(1, sql.split("from \"finance\".\"settlements\"", -1).length - 1, sql);
        assertTrue(sql.contains("group_id") && sql.contains("key") && sql.contains("desc"), sql);
    }

    private static void assertCorrelation(String sql, String child, String childColumn, String parentColumn) {
        String childField = child + ".\"" + childColumn + "\"";
        String parentField = "\"finance\".\"expenses\".\"" + parentColumn + "\"";
        assertTrue(sql.contains(childField + " = " + parentField)
                || sql.contains(parentField + " = " + childField), sql);
    }
}
