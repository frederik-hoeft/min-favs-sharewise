package de.hsh.favs.sharewise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import de.hsh.favs.sharewise.finance.composition.FinanceConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupLocalAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupRemoteAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.UnauthenticatedCallerException;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamAuthorityConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamLocalIdentityPortConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamRemoteIdentityPortConfiguration;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.tests.configuration.ReactorTestClasses;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestHarness;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModuleInformation;
import org.springframework.modulith.core.ApplicationModules;

/**
 * Verifies the module structure of the real application.
 *
 * <p>Module verification is static bytecode analysis and starts no Spring
 * application context.
 */
class ApplicationModuleStructureTests {

    private final ApplicationModules modules = ApplicationModules.of(ShareWiseApplication.class, ReactorTestClasses.productionOnly());

    @Test
    void applicationModuleStructureIsValid() {
        modules.verify();
    }

    @Test
    void everyModuleDeclaresAllowedDependencies() {
        assertEquals(List.of(), ModuleDependencyDeclarations.modulesWithoutDeclaredDependencies(modules),
                "every module must declare @ApplicationModule(allowedDependencies = {...})");
    }

    @Test
    void dependencyGrantsDoNotBroadenReviewedModuleBoundaries() {
        assertEquals(List.of(), ModuleDependencyDeclarations.forbiddenDependencyGrants(modules),
                "wildcard API grants, broad shared access and unexpected system dependencies are forbidden");
    }

    @Test
    void noModuleIsGloballyShared() {
        assertEquals(List.of(), ModuleDependencyDeclarations.globallySharedModules(modules),
                "modules must declare their dependencies on shared explicitly, not via @Modulithic(sharedModules = ...)");
    }

    @Test
    void everyModuleIsClosed() {
        assertEquals(List.of(), ModulePublications.openModules(modules),
                "every module must use the default CLOSED type, not @ApplicationModule(type = OPEN)");
    }

    @Test
    void sharedFoundationDeclaresNoModuleDependencies() {
        ApplicationModule shared = sharedModule();
        assertEquals(List.of(),
                ApplicationModuleInformation.of(shared.getBasePackage()).getDeclaredDependencies(),
                "shared infrastructure must declare no outgoing module dependencies");
    }

    @Test
    void identityTopLevelPublishesOnlyTheIntentionalIamContracts() {
        ApplicationModule identity = modules.getModuleByName("identity")
                .orElseThrow(() -> new AssertionError("module 'identity' must exist"));
        Set<String> publishedTypes = identity.getNamedInterfaces().getUnnamedInterface().asJavaClasses()
                .map(type -> type.getName())
                .filter(name -> !name.endsWith(".package-info"))
                .collect(Collectors.toSet());
        assertEquals(Set.of(IdentityContext.class.getName(), UnauthenticatedCallerException.class.getName(),
                IdentityPort.class.getName(), VerifiedIdentity.class.getName(),
                IdentityVerificationFailure.class.getName()), publishedTypes);
    }

    @Test
    void groupsDeclaresExactlyItsConsumedContractsAndPublishesAuthorizationApi() {
        ApplicationModule groups = modules.getModuleByName("groups")
                .orElseThrow(() -> new AssertionError("module 'groups' must exist"));
        assertEquals(List.of("identity", "identity::events", "identity::events-wire", "shared::claims", "shared::di", "shared::http", "shared::jooq", "shared::result", "shared::security", "shared::transactions",
                "shared::validation", "shared::web"),
                ApplicationModuleInformation.of(groups.getBasePackage()).getDeclaredDependencies(),
                "groups may consume only the IAM identity contract, IAM integration events (P2.4a), their wire contract (P9.3a) and its declared "
                + "shared contracts");
        Set<String> publishedTypes = groups.getNamedInterfaces().getUnnamedInterface().asJavaClasses()
                .map(type -> type.getName())
                .filter(name -> !name.endsWith(".package-info"))
                .collect(Collectors.toSet());
        assertEquals(Set.of(GroupRole.class.getName(), GroupAuthorizationContext.class.getName(),
                GroupAuthorizationFailure.class.getName(), GroupAuthorizationFailure.Unauthenticated.class.getName(),
                GroupAuthorizationFailure.AttestationRequired.class.getName(),
                GroupAuthorizationFailure.InsufficientPermissions.class.getName(), GroupAuthorizationPort.class.getName(),
                GroupAuthorizationVerificationFailure.class.getName(), VerifiedGroupMembership.class.getName()), publishedTypes,
                "groups publishes only its organizational authorization contracts");
    }

    @Test
    void groupsPublishesExactlyItsVersionedIntegrationEvents() {
        assertEquals(List.of(
                "groups :: events publishes de.hsh.favs.sharewise.groups.events.GroupCreatedV1",
                "groups :: events publishes de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1",
                "groups :: events publishes de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1",
                "groups :: events-wire publishes de.hsh.favs.sharewise.groups.events.wire.GroupFactWire"),
                ModulePublications.publishedTypesIn(modules, "de.hsh.favs.sharewise.groups.events"),
                "event type names are persisted in the publication registry; publish only the reviewed contracts");
    }

    @Test
    void identityPublishesExactlyItsVersionedIntegrationEventAndWireContract() {
        assertEquals(List.of(
                "identity :: events publishes de.hsh.favs.sharewise.identity.events.UserRegisteredV1",
                "identity :: events-wire publishes de.hsh.favs.sharewise.identity.events.wire.FactJson",
                "identity :: events-wire publishes de.hsh.favs.sharewise.identity.events.wire.MalformedFactException",
                "identity :: events-wire publishes de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire",
                "identity :: events-wire publishes de.hsh.favs.sharewise.identity.events.wire.WireFact"),
                ModulePublications.publishedTypesIn(modules, "de.hsh.favs.sharewise.identity.events"),
                "event type names are persisted in the publication registry; publish only the reviewed contracts");
    }

    @Test
    void financePublishesNoApiAndConsumesOnlyItsDeclaredGroupAndSharedContracts() {
        ApplicationModule finance = modules.getModuleByName("finance")
                .orElseThrow(() -> new AssertionError("module 'finance' must exist"));
        assertEquals(List.of("groups", "groups::events", "identity", "shared::claims", "shared::di", "shared::identifiers",
                        "shared::jooq", "shared::result",
                        "shared::transactions", "shared::validation", "shared::web"),
                ApplicationModuleInformation.of(finance.getBasePackage()).getDeclaredDependencies(),
                "finance may consume only the Group authorization contract (P4.2), Group integration events (P3.2b), "
                + "the caller identity (P4.2) and its declared shared contracts");
        assertEquals(List.of(), ModulePublications.publishedTypesDirectlyIn(modules,
                finance.getBasePackage().getName()));
    }

    @Test
    void implementationPackagesAreNeverPublished() {
        assertEquals(List.of(), ModulePublications.publishedTypesInInternalPackages(modules),
                "no module may publish types declared in an internal implementation package");
    }

    @Test
    void sharedTopLevelPackagePublishesNoTypes() {
        String sharedBasePackage = sharedModule().getBasePackage().getName();

        assertEquals(List.of(), ModulePublications.publishedTypesDirectlyIn(modules, sharedBasePackage),
                "shared publishes capabilities only through dedicated named interfaces, never from "
                        + sharedBasePackage);
    }

    @Test
    void sharedInfrastructureIsAnIndependentArtifactAndOnlyCompositionIsHostFacing() {
        assertNotEquals(ShareWiseApplication.class.getProtectionDomain().getCodeSource(),
            OperationDispatcher.class.getProtectionDomain().getCodeSource());
        assertNotEquals(OperationDispatcher.class.getProtectionDomain().getCodeSource(),
            OperationTestHarness.class.getProtectionDomain().getCodeSource());
        assertFalse(modules.contains(OperationTestHarness.class), "test support is not a production module");
        assertEquals(List.of("shared :: composition publishes " + SharedInfrastructureConfiguration.class.getName()),
            ModulePublications.publishedTypesIn(modules, SharedInfrastructureConfiguration.class.getPackageName()));
    }

    @Test
    void iamClientAndAuthorityAreDistinctArtifactsOfTheSameClosedModule() {
        assertNotEquals(IdentityContext.class.getProtectionDomain().getCodeSource(),
            IamAuthorityConfiguration.class.getProtectionDomain().getCodeSource());
        assertEquals(IdentityContext.class.getProtectionDomain().getCodeSource(),
            IamClientConfiguration.class.getProtectionDomain().getCodeSource());
        assertEquals(List.of(
            "identity :: composition publishes " + IamAuthorityConfiguration.class.getName(),
            "identity :: composition publishes " + IamClientConfiguration.class.getName(),
            "identity :: composition publishes " + IamLocalIdentityPortConfiguration.class.getName(),
            "identity :: composition publishes " + IamRemoteIdentityPortConfiguration.class.getName()),
            ModulePublications.publishedTypesIn(modules, IamClientConfiguration.class.getPackageName()));
    }

    @Test
    void groupsClientAndAuthorityAreDistinctArtifactsOfTheSameClosedModule() {
        assertNotEquals(GroupAuthorizationContext.class.getProtectionDomain().getCodeSource(),
            GroupAuthorityConfiguration.class.getProtectionDomain().getCodeSource());
        assertEquals(GroupAuthorizationContext.class.getProtectionDomain().getCodeSource(),
            GroupClientConfiguration.class.getProtectionDomain().getCodeSource());
        assertEquals(List.of(
            "groups :: composition publishes " + GroupAuthorityConfiguration.class.getName(),
            "groups :: composition publishes " + GroupClientConfiguration.class.getName(),
            "groups :: composition publishes " + GroupLocalAuthorizationPortConfiguration.class.getName(),
            "groups :: composition publishes " + GroupRemoteAuthorizationPortConfiguration.class.getName()),
            ModulePublications.publishedTypesIn(modules, GroupClientConfiguration.class.getPackageName()));
    }

    @Test
    void financeIsAnIndependentArtifactWithOnlyHostFacingComposition() {
        assertNotEquals(ShareWiseApplication.class.getProtectionDomain().getCodeSource(),
            FinanceConfiguration.class.getProtectionDomain().getCodeSource());
        assertEquals(List.of("finance :: composition publishes " + FinanceConfiguration.class.getName()),
            ModulePublications.publishedTypesIn(modules, FinanceConfiguration.class.getPackageName()));
    }

    private ApplicationModule sharedModule() {
        return modules.getModuleByName("shared")
                .orElseThrow(() -> new AssertionError("module 'shared' must exist"));
    }
}
