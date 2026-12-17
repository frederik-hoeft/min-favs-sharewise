package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.jooq.tools.jdbc.MockConnection;
import org.junit.jupiter.api.Test;

/** Rendering only: PostgreSQL integration tests exercise the actual query and mappings. */
class JooqBalanceQueryTests {

    @Test
    void composesOneSnapshotStatementWithReusableEffectiveRelations() throws SQLException {
        List<String> statements = new ArrayList<>();
        try (MockConnection connection = new MockConnection(context -> {
            statements.add(context.sql());
            throw new SQLException("Stop before execution", "57014");
        })) {
            JooqBalanceReader reader = new JooqBalanceReader(() -> DSL.using(connection, SQLDialect.POSTGRES));
            for (RevisionBound bound : List.of(RevisionBound.current(), RevisionBound.at(new FinancialRevision(3)))) {
                assertThrows(DataAccessException.class, () -> reader.balances(UUID.randomUUID(), bound, UUID.randomUUID()));
            }
        }
        assertEquals(2, statements.size());
        for (String sql : statements) {
            assertTrue(sql.startsWith("select"), sql);
            assertTrue(sql.contains("effective_expenses") && sql.contains("effective_settlements"), sql);
            assertEquals(1, sql.split("from \"finance\".\"expenses\" as \"balance_expense\"", -1).length - 1, sql);
            assertEquals(1, sql.split("from \"finance\".\"settlements\" as \"balance_settlement\"", -1).length - 1, sql);
            assertEquals(3, sql.split("union all", -1).length - 1, sql);
            assertTrue(sql.contains("cast(") && sql.contains("numeric"), sql);
            assertFalse(sql.contains("for update"), sql);
        }
    }
}
