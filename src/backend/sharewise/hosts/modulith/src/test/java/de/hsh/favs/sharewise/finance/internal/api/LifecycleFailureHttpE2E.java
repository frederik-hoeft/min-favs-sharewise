package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceFaultTriggers;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Database rejection after the root's revision and state were written, after the journal insert and
 * at commit of the terminal transition, through real HTTP and PostgreSQL (P5.3 LC-06 for archival).
 * Each fault fails the archival without effect and without a retry; the same request then succeeds.
 */
@Tag("e2e")
class LifecycleFailureHttpE2E {
    @Test
    void everyWriteFailureOfAnArchivalRollsBackAndNeverAcknowledgesOrRetries() throws Exception {
        withServer(FinanceFaultTriggers::install, server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String admin = server.acquire(ALICE, group);
            String path = "/api/finance/v1/groups/" + group + "/transitions";
            String archive = "{\"newState\":\"archived\",\"expectedRevision\":\"0000000000000000\"}";
            FinanceTestFixture.CommittedState before = server.committed();
            for (FinanceFaultTriggers.Point point : List.of(FinanceFaultTriggers.Point.ADVANCED_REVISION,
                    FinanceFaultTriggers.Point.JOURNAL, FinanceFaultTriggers.Point.COMMIT)) {
                long attempts = FinanceFaultTriggers.journalAttempts(server.fixture());
                FinanceFaultTriggers.arm(server.fixture(), point);
                try {
                    assertProblem(server.send("POST", path, ALICE, archive, admin), 500, "internal_error");
                    long delta = point == FinanceFaultTriggers.Point.ADVANCED_REVISION ? 0 : 1;
                    assertEquals(attempts + delta, FinanceFaultTriggers.journalAttempts(server.fixture()), point.name());
                    assertEquals(before, server.committed(), point.name());
                } finally {
                    FinanceFaultTriggers.disarm(server.fixture(), point);
                }
            }
            HttpResponse<String> archived = server.send("POST", path, ALICE, archive, admin);
            assertEquals(200, archived.statusCode(), archived.body());
            assertEquals("archived", JsonPath.read(archived.body(), "$.state"));
            assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, new FinancialRevision(1)),
                FinanceTestFixture.root(server.fixture(), group).orElseThrow());
        });
    }
}
