package de.hsh.favs.sharewise.finance.internal.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.composition.FinanceConfiguration;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupRemoteAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.SupplementaryCredentialInputs;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.remote.RemoteAdmissionProbe;
import de.hsh.favs.sharewise.testsupport.remote.RemoteAuthorityMaterial;
import de.hsh.favs.sharewise.testsupport.remote.RemoteDestinationBinding;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** C5: Finance archive through the production remote Groups adapter and HTTPS. */
@Tag("e2e")
@Execution(ExecutionMode.SAME_THREAD)
class FinanceRemoteGroupAuthorizationE2E {
    private static final UUID ADMIN = UUID.fromString("019ab800-0000-7000-8000-000000000401");
    private static final UUID SESSION = UUID.fromString("019ab800-0000-7000-8000-000000000402");
    private static final FinancialRevision ZERO = new FinancialRevision(0);

    @TempDir Path directory;
    private final RemoteDestinationBinding groupsDestination = new RemoteDestinationBinding(
            RemoteAuthorityMaterial.FINANCE, GroupMembershipVerificationProtocol.DESTINATION,
            GroupMembershipVerificationProtocol.AUDIENCE);

    @Test
    void archiveConfirmsCurrentAdminOverHttpsOnceAndCommits() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            groupsDestination.resetDispatches();
            LifecycleSnapshot archived = ok(transition(finance, material, group, ADMIN, "archived", ZERO));
            assertEquals(1, groupsDestination.dispatches());
            assertEquals(new LifecycleSnapshot(group, ZERO.next(), FinancialGroupState.ARCHIVED), archived);
            assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, ZERO.next()),
                    FinanceTestFixture.root(finance, group).orElseThrow());
            assertEquals(1, FinanceTestFixture.changeRecords(finance, group).size());
        }
    }

    @Test
    void demotionRejectsAStillValidAdminAttestationWithoutWriting() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            IntegrationTestContext.seedCommitted(groups.database(), connection ->
                    GroupTestFixture.changeRole(DSL.using(connection, SQLDialect.POSTGRES), group, ADMIN,
                            GroupRole.MEMBER));
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            groupsDestination.resetDispatches();
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertEquals(1, groupsDestination.dispatches());
            assertInstanceOf(LifecycleFailure.AdministratorRevoked.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void missingGroupIsAuthoritativeDenialWithoutWriting() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = UUID.fromString("019ab800-0000-7000-8000-000000000499");
            GroupTestFixture.provision(groups, ADMIN);
            FinanceTestFixture.seedRoot(finance, group, FinancialGroupState.OPEN, 0);
            FinanceTestFixture.seedActor(finance, new FinancialActor(group, ADMIN, MembershipState.ACTIVE, 1));
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            groupsDestination.resetDispatches();
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertEquals(1, groupsDestination.dispatches());
            assertInstanceOf(LifecycleFailure.AdministratorRevoked.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void unavailableAuthorityDoesNotWrite() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            groups.close();
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertInstanceOf(LifecycleFailure.AuthorityUnavailable.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void localRevisionConflictAfterASuccessfulLookupDoesNotWrite() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            groupsDestination.resetDispatches();
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO.next());
            assertEquals(1, groupsDestination.dispatches());
            assertInstanceOf(LifecycleFailure.GroupRevisionConflict.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void mismatchedGroupIdentityDoesNotWrite() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        RemoteAdmissionProbe.JsonFieldRewriteFilter rewrite = RemoteAdmissionProbe.rewriteSuccessField(
                GroupMembershipVerificationProtocol.PATH, "groupId", UUID.randomUUID().toString());
        try (IntegrationTestContext groups = groupsProvider(material, Map.of("mismatchRewriteFilter", rewrite));
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            groupsDestination.resetDispatches();
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertEquals(1, rewrite.rewritten());
            assertEquals(1, groupsDestination.dispatches());
            assertInstanceOf(LifecycleFailure.AuthorityUnavailable.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void closeAndReopenDoNotCallGroups() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.groupsProvider(directory);
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            groupsDestination.resetDispatches();
            ok(transition(finance, material, group, ADMIN, "closed", ZERO));
            ok(transition(finance, material, group, ADMIN, "open", ZERO.next()));
            assertEquals(0, groupsDestination.dispatches());
            assertEquals(new FinancialGroup(group, FinancialGroupState.OPEN, new FinancialRevision(2)),
                    FinanceTestFixture.root(finance, group).orElseThrow());
        }
    }

    private IntegrationTestContext groupsProvider(RemoteAuthorityMaterial material) {
        return groupsProvider(material, Map.of());
    }

    private IntegrationTestContext groupsProvider(RemoteAuthorityMaterial material,
            Map<String, Object> extraSingletons) {
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
                material.groupsServletSettings(), extraSingletons,
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class);
    }

    private IntegrationTestContext financeConsumer(RemoteAuthorityMaterial material, IntegrationTestContext groups) {
        groupsDestination.bind(groups, material.https().transportAnchor(), material.financeLeaf(), material.iam().ca());
        Map<String, Object> settings = new HashMap<>();
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.groups()));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", RemoteAuthorityMaterial.IAM_ISSUER);
        return IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                Map.of("groupsDestination", groupsDestination),
                FinanceRemoteGroupsHost.class, ProductionEntityScanConfiguration.class, FinanceRemoteGroupsWiring.class);
    }

    private static UUID seedOpenGroup(IntegrationTestContext groups, IntegrationTestContext finance, UUID administrator)
            throws Exception {
        GroupTestFixture.provision(groups, administrator);
        UUID group = GroupTestFixture.seedGroup(groups, "Remote Archive", administrator);
        FinanceTestFixture.seedRoot(finance, group, FinancialGroupState.OPEN, 0);
        FinanceTestFixture.seedActor(finance, new FinancialActor(group, administrator, MembershipState.ACTIVE, 1));
        return group;
    }

    private static Result<LifecycleSnapshot, LifecycleFailure> transition(IntegrationTestContext finance,
            RemoteAuthorityMaterial material, UUID groupId, UUID user, String newState, FinancialRevision expected) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialCodec primaryCodec = finance.context().getBean("iamPrimaryJwtCredentialCodec",
                JwtCredentialCodec.class);
        SupplementaryCredentialVerifier verifier = finance.context().getBean(SupplementaryCredentialVerifier.class);
        String iamCompact = signer(primaryCodec.profile(), material.iam()).sign(
                new JwtIssueRequest(user, SESSION.toString(), UUID.randomUUID().toString(),
                        now, now, now.plusSeconds(60), Optional.empty(), Map.of()));
        VerifiedJwtCredentialCandidate primary = primaryCodec.verify(iamCompact)
                .withMaterial(new OpaqueCredential(iamCompact));
        VerifiedJwtCredentialCandidate admin = verifier.verify(signer(verifier.profile(), material.groups()).sign(
                new JwtIssueRequest(user, SESSION.toString(), UUID.randomUUID().toString(),
                        now, now, now.plusSeconds(120), Optional.of(RemoteAuthorityMaterial.IAM_ISSUER),
                        Map.of("group_id", groupId.toString(), "role", "ADMIN"))));
        return finance.context().getBean(OperationDispatcher.class).dispatch(inputs -> {
            inputs.add(VerifiedJwtCredentialCandidate.class, primary);
            inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(List.of(admin)));
        }, LifecycleService.class, service -> service.transition(
                new LifecycleCommand(groupId, newState, Result.ok(expected))));
    }

    private static JwtCredentialCodec signer(JwtCredentialProfile profile, TrustMaterial material) {
        JwtSignerPolicy policy = profile.kind() == JwtCredentialProfile.Kind.PRIMARY
                ? CredentialCertificates.iamPolicy()
                : CredentialCertificates.groupsPolicy();
        return new JwtCredentialCodec(profile, material.issued().signer(material.ca().trust(policy),
                Clock.systemUTC()), Clock.systemUTC());
    }

    private static LifecycleSnapshot ok(Result<LifecycleSnapshot, LifecycleFailure> result) {
        return result.fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({SharedInfrastructureConfiguration.class, IamClientConfiguration.class,
        GroupClientConfiguration.class, GroupRemoteAuthorizationPortConfiguration.class,
        FinanceConfiguration.class})
    static class FinanceRemoteGroupsHost {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FinanceRemoteGroupsWiring {
        @Bean(destroyMethod = "close")
        @InterServiceClient(InterServiceClientName.AUTHORITY)
        InterServiceHttpClient interServiceHttpClient(RemoteDestinationBinding groupsDestination,
                ObjectProvider<DirectUserCredentialSource> userCredentials) {
            return groupsDestination.openClient(userCredentials);
        }
    }
}
