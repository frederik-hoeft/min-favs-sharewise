package de.hsh.favs.sharewise.finance.composition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleCommand;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleFailure;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleService;
import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.SupplementaryCredentialInputs;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Scope;
import org.springframework.security.web.csrf.CsrfTokenRepository;

class FinanceCompositionTests {
    private static final String IAM = "https://iam.example.test";
    private static final String GROUPS = "https://groups.example.test";
    private static final UUID USER = UUID.fromString("40000000-4000-7000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("40000000-4000-7000-8000-000000000002");
    private static final UUID GROUP = UUID.fromString("40000000-4000-7000-8000-000000000003");

    @TempDir Path directory;

    @Test
    void financeHostUsesBothClientsAndOnlyExplicitGroupAuthoritySubstitute() throws Exception {
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth", IAM, false);
        TrustMaterial groups = RestrictedCompositionFixture.provision(directory,
            "sharewise.groups.attestation", GROUPS, false);
        List<String> properties = new ArrayList<>(iam.properties());
        properties.addAll(groups.properties());
        properties.add("sharewise.groups.attestation.trusted-primary-issuer=" + IAM);
        new WebApplicationContextRunner().withInitializer(RestrictedCompositionFixture::excludeTestComponents)
            .withUserConfiguration(SharedInfrastructureConfiguration.class,
                IamClientConfiguration.class, GroupClientConfiguration.class, FinanceConfiguration.class,
                RestrictedCompositionFixture.class, RemotePortFixture.class)
            .withPropertyValues(properties.toArray(String[]::new)).run(context -> {
                assertNull(context.getStartupFailure());
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.identity.composition.IamAuthorityConfiguration"));
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration"));
                String group = "/api/finance/v1/groups/{groupId}";
                assertEquals(Set.of("GET " + group + "/balances", "GET " + group + "/history",
                    "GET " + group + "/actors", "POST " + group + "/transitions",
                    "GET " + group + "/expenses", "POST " + group + "/expenses",
                    "GET " + group + "/expenses/{expenseKey}", "GET " + group + "/expenses/{expenseKey}/history",
                    "PUT " + group + "/expenses/{expenseKey}", "DELETE " + group + "/expenses/{expenseKey}",
                    "GET " + group + "/settlements", "POST " + group + "/settlements",
                    "GET " + group + "/settlements/{settlementKey}", "GET " + group + "/settlements/{settlementKey}/history",
                    "PUT " + group + "/settlements/{settlementKey}", "DELETE " + group + "/settlements/{settlementKey}",
                    "POST " + group + "/internal/events/group-created",
                    "POST " + group + "/internal/events/member-added",
                    "POST " + group + "/internal/events/member-removed"),
                    RestrictedCompositionFixture.routes(context));
                assertEquals(Set.of("JooqFinancialLedgerStore", "JooqFinancialActorReader", "JooqJournalReader",
                    "JooqBalanceReader", "JooqFinancialActorStore", "JooqExpenseReader", "JooqSettlementReader",
                    "JooqFinancialGroupStore"), RestrictedCompositionFixture.repositories(context));
                assertTrue(context.containsBean("groupEventListener"));
                assertEquals(1, context.getBeanNamesForType(SupplementaryCredentialVerifier.class).length);
                assertEquals(0, context.getBeanNamesForType(IdentityPort.class).length);
                assertEquals(0, context.getBeanNamesForType(CsrfTokenRepository.class).length);
                assertEquals(List.of("unavailableGroupAuthority"), List.of(context.getBeanNamesForType(GroupAuthorizationPort.class)));
                assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE),
                    context.getBean(OperationDispatcher.class).dispatch(GroupAuthorizationPort.class,
                        port -> port.verifyCurrent(UUID.randomUUID())));
                assertEquals(Result.err(new LifecycleFailure.AuthorityUnavailable()),
                    archive(context, iam, groups));
            });
    }

    private static Result<?, LifecycleFailure> archive(ApplicationContext context, TrustMaterial iam, TrustMaterial groups) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialCodec primaryCodec = context.getBean("iamPrimaryJwtCredentialCodec", JwtCredentialCodec.class);
        SupplementaryCredentialVerifier verifier = context.getBean(SupplementaryCredentialVerifier.class);
        VerifiedJwtCredentialCandidate primary = primaryCodec.verify(signer(primaryCodec.profile(), iam)
            .sign(new JwtIssueRequest(USER, SESSION.toString(), UUID.randomUUID().toString(),
                now, now, now.plusSeconds(60), Optional.empty(), Map.of())));
        VerifiedJwtCredentialCandidate admin = verifier.verify(signer(verifier.profile(), groups).sign(
            new JwtIssueRequest(USER, SESSION.toString(), UUID.randomUUID().toString(),
                now, now, now.plusSeconds(120), Optional.of(IAM),
                Map.of("group_id", GROUP.toString(), "role", "ADMIN"))));
        return context.getBean(OperationDispatcher.class).dispatch(inputs -> {
            inputs.add(VerifiedJwtCredentialCandidate.class, primary);
            inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(List.of(admin)));
        }, LifecycleService.class, service -> service.transition(
            new LifecycleCommand(GROUP, "archived", Result.ok(new FinancialRevision(1)))));
    }

    private static JwtCredentialCodec signer(JwtCredentialProfile profile, TrustMaterial material) {
        JwtSignerPolicy policy = profile.kind() == JwtCredentialProfile.Kind.PRIMARY
            ? CredentialCertificates.iamPolicy()
            : CredentialCertificates.groupsPolicy();
        return new JwtCredentialCodec(profile, material.issued().signer(material.ca().trust(policy),
            Clock.systemUTC()), Clock.systemUTC());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RemotePortFixture {
        @Bean @Scope("operation")
        GroupAuthorizationPort unavailableGroupAuthority() {
            return group -> Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE);
        }
    }
}
