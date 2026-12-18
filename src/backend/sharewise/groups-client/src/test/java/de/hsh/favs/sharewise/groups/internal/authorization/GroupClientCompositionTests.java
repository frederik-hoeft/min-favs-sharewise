package de.hsh.favs.sharewise.groups.internal.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.SupplementaryCredentialInputs;
import de.hsh.favs.sharewise.shared.infra.claims.internal.AuthorizationConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.internal.SupplementaryCredentialConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.internal.SupplementaryCredentialRejected;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.security.Es256JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtEcKey;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.OperationScopeTestComponents;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/** Membership proofs are admitted and interpreted using only the two client artifacts. */
class GroupClientCompositionTests {
    private static final String IAM = "https://iam.example.test";
    private static final String GROUPS = "https://groups.example.test";
    private static final UUID USER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID GROUP = UUID.randomUUID();
    private static final UUID OTHER_GROUP = UUID.randomUUID();

    @TempDir Path directory;

    @Test
    void publicTrustAdmitsCorrelatedMembershipWithoutAuthorityOrSigner() throws Exception {
        KeyPair iam = keys();
        KeyPair groups = keys();
        runner(iam, groups).run(context -> {
            assertNull(context.getStartupFailure());
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "de.hsh.favs.sharewise.groups.internal.authorization.GroupAttestationIssuer"));
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "de.hsh.favs.sharewise.identity.internal.auth.RegistrationService"));
            assertEquals(0, context.getBeanNamesForType(GroupAuthorizationPort.class).length);
            assertEquals(0, context.getBeanNamesForType(IdentityPort.class).length);
            assertEquals(0, context.getBeanNamesForType(DataSource.class).length);
            JwtCredentialCodec primaryCodec = context.getBean("iamPrimaryJwtCredentialCodec", JwtCredentialCodec.class);
            GroupMembershipTrust trust = context.getBean(GroupMembershipTrust.class);
            SupplementaryCredentialVerifier verifier = context.getBean(SupplementaryCredentialVerifier.class);
            JwtCredentialCodec groupIssuer = signer(trust.codec().profile(), groups);
            Instant now = Instant.now();
            VerifiedJwtCredentialCandidate primary = primaryCodec.verify(signer(primaryCodec.profile(), iam)
                .sign(primaryRequest(now)));
            JwtIssueRequest adminRequest = membership(USER, SESSION, GROUP.toString(), "ADMIN", now);
            assertThrows(IllegalStateException.class, () -> trust.codec().sign(adminRequest));
            VerifiedJwtCredentialCandidate admin = verifier.verify(groupIssuer.sign(adminRequest));
            VerifiedJwtCredentialCandidate member = verifier.verify(groupIssuer.sign(
                membership(USER, SESSION, OTHER_GROUP.toString(), "MEMBER", now)));
            OperationDispatcher dispatcher = context.getBean(OperationDispatcher.class);
            dispatcher.dispatch(inputs -> {
                inputs.add(VerifiedJwtCredentialCandidate.class, primary);
                inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(List.of(admin, member)));
            }, GroupAuthorizationContext.class, authorization -> {
                assertEquals(Result.ok(GroupRole.ADMIN), authorization.requireAdministrator(GROUP));
                assertEquals(Result.ok(GroupRole.MEMBER), authorization.requireMember(OTHER_GROUP));
                assertEquals(Result.err(new GroupAuthorizationFailure.InsufficientPermissions(OTHER_GROUP)),
                    authorization.requireAdministrator(OTHER_GROUP));
                UUID missing = UUID.randomUUID();
                assertEquals(Result.err(new GroupAuthorizationFailure.AttestationRequired(
                    GroupMembershipTrust.requirement(missing))), authorization.requireMember(missing));
                return null;
            });
            boolean retained = dispatcher.dispatch(GroupAuthorizationContext.class, authorization -> authorization.role(GROUP).isPresent());
            assertFalse(retained);
        });
    }

    @Test
    void invalidAndConflictingProofsAreRejectedBeforeEntryInvocation() throws Exception {
        KeyPair iam = keys();
        KeyPair groups = keys();
        KeyPair untrusted = keys();
        runner(iam, groups).run(context -> {
            assertNull(context.getStartupFailure());
            JwtCredentialCodec primaryCodec = context.getBean("iamPrimaryJwtCredentialCodec", JwtCredentialCodec.class);
            SupplementaryCredentialVerifier verifier = context.getBean(SupplementaryCredentialVerifier.class);
            JwtCredentialCodec issuer = signer(verifier.profile(), groups);
            Instant now = Instant.now();
            VerifiedJwtCredentialCandidate primary = primaryCodec.verify(signer(primaryCodec.profile(), iam)
                .sign(primaryRequest(now)));
            JwtIssueRequest valid = membership(USER, SESSION, GROUP.toString(), "ADMIN", now);
            assertThrows(JwtCredentialException.class, () -> verifier.verify(signer(verifier.profile(), untrusted).sign(valid)));
            assertThrows(JwtCredentialException.class, () -> verifier.verify(issuer.sign(
                membership(USER, SESSION, GROUP.toString(), "ADMIN", now.minusSeconds(600)))));
            OperationDispatcher dispatcher = context.getBean(OperationDispatcher.class);
            for (JwtIssueRequest invalid : List.of(
                    membership(UUID.randomUUID(), SESSION, GROUP.toString(), "ADMIN", now),
                    membership(USER, UUID.randomUUID(), GROUP.toString(), "ADMIN", now),
                    membership(USER, SESSION, "broken", "ADMIN", now),
                    membership(USER, SESSION, GROUP.toString(), "OWNER", now))) {
                rejected(dispatcher, primary, List.of(verifier.verify(issuer.sign(invalid))));
            }
            rejected(dispatcher, primary, List.of(verifier.verify(issuer.sign(valid)), verifier.verify(issuer.sign(
                membership(USER, SESSION, GROUP.toString(), "MEMBER", now)))));
        });
    }

    private static void rejected(OperationDispatcher dispatcher, VerifiedJwtCredentialCandidate primary,
            List<VerifiedJwtCredentialCandidate> candidates) {
        assertThrows(SupplementaryCredentialRejected.class, () -> dispatcher.dispatch(inputs -> {
            inputs.add(VerifiedJwtCredentialCandidate.class, primary);
            inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(candidates));
        }, GroupAuthorizationContext.class, authorization -> { throw new AssertionError("Invalid evidence admitted"); }));
    }

    private ApplicationContextRunner runner(KeyPair iam, KeyPair groups) throws Exception {
        return new ApplicationContextRunner().withUserConfiguration(IamClientConfiguration.class,
                GroupClientConfiguration.class, OperationScopeTestComponents.class, AuthorizationConfiguration.class,
                SupplementaryCredentialConfiguration.class, Fixture.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + IAM,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.keys[0].id=test",
                "sharewise.iam.auth.keys[0].public-key-file=" + writePublic("iam.pem", iam),
                "sharewise.groups.attestation.enabled=true", "sharewise.groups.attestation.issuer=" + GROUPS,
                "sharewise.groups.attestation.trusted-primary-issuer=" + IAM,
                "sharewise.groups.attestation.keys[0].id=test",
                "sharewise.groups.attestation.keys[0].public-key-file=" + writePublic("groups.pem", groups),
                // An unavailable private key cannot affect a consuming host.
                "sharewise.groups.attestation.active-key-id=test",
                "sharewise.groups.attestation.keys[0].private-key-file=" + directory.resolve("absent.pem"));
    }

    private Path writePublic(String filename, KeyPair pair) throws Exception {
        return Files.writeString(directory.resolve(filename), "-----BEGIN PUBLIC KEY-----\n"
            + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(pair.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n");
    }

    private static KeyPair keys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static JwtCredentialCodec signer(JwtCredentialProfile profile, KeyPair pair) {
        return new JwtCredentialCodec(profile, new Es256JwtSignatureService(
            List.of(JwtEcKey.signing("test", pair)), Optional.of("test")), Clock.systemUTC());
    }

    private static JwtIssueRequest primaryRequest(Instant now) {
        return new JwtIssueRequest(USER, SESSION.toString(), UUID.randomUUID().toString(),
            now, now, now.plusSeconds(60), Optional.empty(), Map.of());
    }

    private static JwtIssueRequest membership(UUID user, UUID session, String groupId, String role, Instant now) {
        return new JwtIssueRequest(user, session.toString(), UUID.randomUUID().toString(),
            now, now, now.plusSeconds(120), Optional.of(IAM), Map.of("group_id", groupId, "role", role));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean HttpProblemWriter problems() { return new HttpProblemWriter(JsonMapper.builder().build()); }
    }
}
