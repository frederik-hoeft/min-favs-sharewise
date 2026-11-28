package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ALICE;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.BOB;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.create;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.dispatcher;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ok;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupDetails;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupQueryService;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupSummary;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupWorkspace;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreateInvitationCommand;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreatedInvitation;
import de.hsh.favs.sharewise.groups.internal.application.invitation.GroupInvitationService;
import de.hsh.favs.sharewise.groups.internal.application.invitation.InvitationPreview;
import de.hsh.favs.sharewise.groups.internal.application.invitation.InvitationRedemption;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.ExecuteListenerProvider;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Counts actual jOOQ executions within dispatched application calls, excluding fixture and transaction-control SQL. */
@Tag("e2e")
class GroupStatementBudgetE2E extends E2ETestBase {

    @Test
    void commonPathsUseOnlyTheirDomainStatements() {
        runTest(fixture -> {
            StatementCapture capture = fixture.context().getBean(StatementCapture.class);
            GroupTestFixture.provision(fixture, ALICE, BOB);
            UUID unknown = UUID.randomUUID();
            Captured<UUID> creation = capture.run(() -> ok(create(fixture, ALICE, "Trip")).id());
            UUID group = creation.value();
            assertEquals(2, creation.sql().size(), creation::toString);
            assertTrue(creation.sql().stream().allMatch(sql -> sql.startsWith("insert into")), creation::toString);
            assertTrue(creation.sql().get(1).contains("select"), creation::toString);
            assertFalse(creation.sql().stream().anyMatch(sql -> sql.contains("identity.")), creation::toString);

            for (UUID caller : List.of(ALICE, BOB, unknown)) {
                Captured<Result<List<GroupSummary>, GroupFailure>> list = capture.run(() -> withUser(caller, () -> dispatcher(fixture)
                    .dispatch(GroupQueryService.class, GroupQueryService::listMine)));
                assertEquals(caller.equals(ALICE) ? 1 : 0, ok(list.value()).size());
                assertSingleRead(list);
                Captured<Result<GroupDetails, GroupFailure>> details = capture.run(() -> withUser(caller, () -> dispatcher(fixture)
                    .dispatch(GroupQueryService.class, service -> service.get(group))));
                assertEquals(caller.equals(ALICE), details.value().isSuccess());
                assertSingleRead(details);
                Captured<Result<GroupWorkspace, GroupFailure>> workspace = capture.run(() -> withUser(caller, () -> dispatcher(fixture)
                    .dispatch(GroupQueryService.class, service -> service.workspace(group))));
                assertEquals(caller.equals(ALICE), workspace.value().isSuccess());
                assertSingleRead(workspace);
            }

            CreatedInvitation link = ok(withUser(ALICE, () -> dispatcher(fixture).dispatch(GroupInvitationService.class,
                service -> service.create(new CreateInvitationCommand(group, null, null)))));
            for (UUID caller : List.of(ALICE, unknown)) {
                Captured<Result<InvitationPreview, GroupFailure>> preview = capture.run(() -> withUser(caller, () -> dispatcher(fixture)
                    .dispatch(GroupInvitationService.class, service -> service.preview(link.token().value()))));
                assertTrue(preview.value().isSuccess());
                assertSingleRead(preview);
                Captured<Result<InvitationPreview, GroupFailure>> malformed = capture.run(() -> withUser(caller, () -> dispatcher(fixture)
                    .dispatch(GroupInvitationService.class, service -> service.preview("malformed"))));
                assertEquals(Result.err(new GroupFailure.InvitationUnavailable()), malformed.value());
                assertTrue(malformed.sql().isEmpty(), malformed::toString);
            }

            Captured<Result<InvitationRedemption, GroupFailure>> redemption = capture.run(() -> withUser(BOB, () -> dispatcher(fixture)
                .dispatch(GroupInvitationService.class, service -> service.redeem(link.token().value()))));
            assertEquals(InvitationRedemption.Outcome.JOINED, ok(redemption.value()).outcome());
            List<String> sql = redemption.sql();
            assertEquals(5, sql.size(), redemption::toString);
            assertTrue(sql.get(0).startsWith("select"), redemption::toString);
            assertTrue(sql.get(1).contains("for update"), redemption::toString);
            assertTrue(sql.get(2).startsWith("select") && sql.get(2).contains("exists"), redemption::toString);
            assertTrue(sql.get(3).startsWith("insert into") && sql.get(3).contains("select"), redemption::toString);
            assertTrue(sql.get(4).startsWith("update"), redemption::toString);
        }, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class, CaptureConfiguration.class);
    }

    private static void assertSingleRead(Captured<?> captured) {
        assertEquals(1, captured.sql().size(), captured::toString);
        assertTrue(captured.sql().getFirst().startsWith("select"), captured::toString);
        assertFalse(captured.sql().getFirst().contains("\"users\""), captured::toString);
    }

    record Captured<T>(T value, List<String> sql) { }

    static final class StatementCapture implements ExecuteListener {
        private final ScopedValue<List<String>> statements = ScopedValue.newInstance();

        <T> Captured<T> run(Supplier<T> operation) {
            List<String> captured = new ArrayList<>();
            T value = ScopedValue.where(statements, captured).call(operation::get);
            return new Captured<>(value, List.copyOf(captured));
        }

        @Override public void executeStart(ExecuteContext context) {
            if (statements.isBound()) {
                statements.get().add(context.sql().strip().toLowerCase(Locale.ROOT));
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CaptureConfiguration {
        @Bean StatementCapture statementCapture() { return new StatementCapture(); }
        @Bean ExecuteListenerProvider statementCaptureProvider(StatementCapture capture) {
            return new DefaultExecuteListenerProvider(capture);
        }
    }
}
