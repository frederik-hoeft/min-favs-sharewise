package de.hsh.favs.sharewise.groups.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.groups.internal.application.MissingCallerProjection;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipInsertion;
import de.hsh.favs.sharewise.shared.result.Result;
import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.jooq.tools.jdbc.MockConnection;
import org.jooq.tools.jdbc.MockResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Checks the rendered PostgreSQL statement and the adapter's typed boundary without a database. */
class JooqMembershipInsertionTests {
    private static final UUID GROUP = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void onlyMissingSourceRowIsRecoverable(int changed) throws SQLException {
        try (MockConnection connection = new MockConnection(context -> {
            String sql = context.sql().toLowerCase(Locale.ROOT);
            assertTrue(sql.contains("insert into") && sql.contains("select"), sql);
            assertTrue(sql.contains("\"groups\".\"users\""), sql);
            assertTrue(sql.contains("\"groups\".\"group_role\""), sql);
            assertFalse(sql.contains("on conflict"), sql);
            return new MockResult[] { new MockResult(changed) };
        })) {
            Result<MembershipInsertion, GroupWriteFailure> actual = JooqMembershipInsertion.insert(DSL.using(connection, SQLDialect.POSTGRES),
                GROUP, USER, GroupRole.ADMIN);
            assertEquals(changed == 0 ? Result.err(new MissingCallerProjection(USER))
                : Result.ok(MembershipInsertion.ADDED), actual);
        }
    }

    @Test
    void moreThanOneAffectedRowIsAnInvariantFailure() throws SQLException {
        try (MockConnection connection = new MockConnection(context -> new MockResult[] { new MockResult(2) })) {
            assertThrows(IllegalStateException.class, () -> JooqMembershipInsertion.insert(
                DSL.using(connection, SQLDialect.POSTGRES), GROUP, USER, GroupRole.MEMBER));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"23503", "23505", "08006"})
    void databaseFailuresDoNotBecomeMissingProjection(String state) throws SQLException {
        try (MockConnection connection = new MockConnection(context -> { throw new SQLException("test failure", state); })) {
            DataAccessException failure = assertThrows(DataAccessException.class, () -> JooqMembershipInsertion.insert(
                DSL.using(connection, SQLDialect.POSTGRES), GROUP, USER, GroupRole.MEMBER));
            assertEquals(state, failure.sqlState());
        }
    }
}
