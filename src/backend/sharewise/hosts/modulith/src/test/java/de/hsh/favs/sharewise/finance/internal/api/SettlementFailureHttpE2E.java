package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static de.hsh.favs.sharewise.finance.internal.api.SettlementHttpE2E.settlements;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceFaultTriggers;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Database rejection after each physical write or during commit, through real HTTP and PostgreSQL.
 * Post-durable-commit completion failure is covered compositionally by
 * RelationalTransactionE2E.afterCommitFailurePropagatesEvenThoughRowsAreDurable and the deployed
 * Settlement client's lost-acknowledgment reconciliation scenario; no production fault hook.
 */
@Tag("e2e")
class SettlementFailureHttpE2E {
    @Test
    void everyWriteFailureRollsBackAndNeverAcknowledgesOrRetries() throws Exception {
        withServer(FinanceFaultTriggers::install, server -> {
            for (String operation : List.of("POST", "PUT", "DELETE")) {
                UUID group = server.openGroup(ALICE, BOB);
                String base = settlements(group);
                String evidence = server.acquire(BOB, group);
                String creation = """
                    {"senderId":"%s","recipientId":"%s","amountMinor":50}""".formatted(ALICE, BOB);
                String path = base;
                String body = creation;
                if (!operation.equals("POST")) {
                    HttpResponse<String> created = server.send("POST", base, BOB, creation, evidence);
                    assertEquals(201, created.statusCode(), created.body());
                    String key = JsonPath.read(created.body(), "$.key");
                    path += "/" + key;
                    if (operation.equals("DELETE")) {
                        path += "?expectedRevision=0000000000000001";
                        body = null;
                    } else {
                        body = "{\"amountMinor\":75,\"expectedRevision\":\"0000000000000001\"}";
                    }
                }
                FinanceTestFixture.CommittedState before = server.committed();
                for (FinanceFaultTriggers.Point point : List.of(FinanceFaultTriggers.Point.ADVANCED_REVISION,
                        FinanceFaultTriggers.Point.SETTLEMENT_VERSION, FinanceFaultTriggers.Point.JOURNAL,
                        FinanceFaultTriggers.Point.COMMIT)) {
                    long attempts = FinanceFaultTriggers.journalAttempts(server.fixture());
                    FinanceFaultTriggers.arm(server.fixture(), point);
                    try {
                        HttpResponse<String> failed = server.send(operation, path, BOB, body, evidence);
                        assertProblem(failed, 500, "internal_error");
                        assertEquals(Optional.empty(), failed.headers().firstValue("Location"));
                        long delta = point == FinanceFaultTriggers.Point.JOURNAL || point == FinanceFaultTriggers.Point.COMMIT ? 1 : 0;
                        assertEquals(attempts + delta, FinanceFaultTriggers.journalAttempts(server.fixture()), point.name());
                        assertEquals(before, server.committed(), point.name());
                    } finally {
                        FinanceFaultTriggers.disarm(server.fixture(), point);
                    }
                }
                HttpResponse<String> accepted = server.send(operation, path, BOB, body, evidence);
                assertEquals(operation.equals("POST") ? 201 : 200, accepted.statusCode(), accepted.body());
                assertEquals(operation.equals("POST") ? "0000000000000001" : "0000000000000002",
                    JsonPath.read(accepted.body(), "$.revision"));
            }
        });
    }
}
