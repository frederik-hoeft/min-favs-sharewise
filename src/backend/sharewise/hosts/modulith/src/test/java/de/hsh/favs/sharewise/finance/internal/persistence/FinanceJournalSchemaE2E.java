package de.hsh.favs.sharewise.finance.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Journal discriminator, kind and payload constraints across all subjects. */
@Tag("e2e")
class FinanceJournalSchemaE2E extends FinanceHistorySchemaTestBase {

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
}
