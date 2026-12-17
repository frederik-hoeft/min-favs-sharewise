package de.hsh.favs.sharewise.finance.internal.api;

import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ALICE;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.ATTESTATION_VALIDITY;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.BOB;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.assertProblem;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.expenses;
import static de.hsh.favs.sharewise.finance.internal.api.FinanceHttpFixture.withServer;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.groups.internal.persistence.generated.Tables.GROUP_MEMBERS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A removed member whose Group attestation is still valid (P4.5 FA-04, matrix D1): Finance makes no
 * synchronous Group call for reads and mutations, so the attestation still admits the caller. Reads
 * succeed until it expires; every mutation is rejected by the caller's inactive actor, checked inside
 * the business transaction, without effect. After expiry the reads are challenged again. None of
 * these requests touches a Group Management table (FA-11): only archival asks Group Management now.
 */
@Tag("e2e")
class FinanceRemovedMemberHttpE2E {
    @Test
    void aRemovedMemberReadsUntilTheAttestationExpiresButCannotChangeAnything() throws Exception {
        withServer(server -> {
            UUID group = server.openGroup(ALICE, BOB);
            String bob = server.acquire(BOB, group);
            // Group Management removes Bob and the membership projection retires his Finance actor.
            IntegrationTestContext.seedCommitted(server.fixture().database(), connection -> {
                DSLContext db = DSL.using(connection, SQLDialect.POSTGRES);
                assertEquals(1, db.deleteFrom(GROUP_MEMBERS)
                    .where(GROUP_MEMBERS.GROUP_ID.eq(group).and(GROUP_MEMBERS.USER_ID.eq(BOB))).execute());
                assertEquals(1, db.update(ACTORS).set(ACTORS.DELETED, true).set(ACTORS.UPSTREAM_REVISION, 2L)
                    .where(ACTORS.GROUP_ID.eq(group).and(ACTORS.USER_ID.eq(BOB))).execute());
            });
            FinanceTestFixture.CommittedState before = server.committed();
            server.statements().clear();
            String base = "/api/finance/v1/groups/" + group;

            assertProblem(server.send("POST", expenses(group), BOB, """
                {"name":"Taxi","totalAmountMinor":10,"splitStrategy":"equal","participantIds":["%s"]}"""
                .formatted(ALICE), bob), 409, "finance_actor_inactive");
            assertProblem(server.send("POST", base + "/settlements", BOB, """
                {"senderId":"%s","recipientId":"%s","amountMinor":5}""".formatted(BOB, ALICE), bob), 409,
                "finance_actor_inactive");
            assertProblem(server.send("POST", base + "/transitions", BOB,
                "{\"newState\":\"closed\",\"expectedRevision\":\"0000000000000000\"}", bob), 403,
                "finance_administrator_required");
            assertEquals(before, server.committed(), "A removed member changed Finance state");

            List<String> reads = List.of(expenses(group), base + "/settlements", base + "/balances", base + "/history",
                base + "/actors");
            for (String read : reads) {
                HttpResponse<String> response = server.get(read, BOB, bob);
                assertEquals(200, response.statusCode(), () -> read + " -> " + response.body());
            }
            // Finance's own root table is "finance"."groups"; Group Management's tables live in schema "groups".
            assertEquals(List.of(), server.statements().statementsOn("groups").stream()
                .filter(sql -> !sql.contains("\"finance\".")).toList(), "A read or mutation asked Group Management");

            server.clock().setInstant(server.clock().instant().plus(ATTESTATION_VALIDITY).plusSeconds(1));
            for (String read : reads) {
                assertProblem(server.get(read, BOB, bob), 401, "invalid_attestation");
            }
        });
    }
}
