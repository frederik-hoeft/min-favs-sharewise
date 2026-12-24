package de.hsh.favs.sharewise.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.hsh.favs.sharewise.identity.UnauthenticatedCallerException;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.Claim;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** User and session identity come from one uniquely selected verified primary credential. */
class DefaultIdentityContextTests {

    private static final JwtCredentialProfile PROFILE = new JwtCredentialProfile(
            "iam-access", "https://iam.sharewise.test", "sw-iam-access+jwt", Set.of("sw-api-v1"),
            JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5),
            Duration.ofSeconds(30), 4096);
    private static final UUID USER = UUID.fromString("019ab800-0000-7000-8000-000000000201");
    private static final UUID SESSION = UUID.fromString("019ab800-0000-7000-8000-000000000202");

    @Test
    void anonymousOperationsHaveNeitherUserNorSession() {
        DefaultIdentityContext identity = context(List.of());
        assertEquals(Optional.empty(), identity.userId());
        assertEquals(Optional.empty(), identity.sessionId());
        assertThrows(UnauthenticatedCallerException.class, identity::requireUserId);
        assertThrows(UnauthenticatedCallerException.class, identity::requireSessionId);
    }

    @Test
    void primaryEvidenceProvidesUserAndSessionFromOneCredential() {
        DefaultIdentityContext identity = context(List.of(primary(USER.toString(), SESSION.toString())));
        assertEquals(USER, identity.requireUserId());
        assertEquals(SESSION, identity.requireSessionId());
        assertEquals(Optional.of(SESSION), identity.sessionId());
    }

    @Test
    void noncanonicalAndInvalidSessionClaimsFailClosed() {
        for (String invalid : List.of("", "session-alice", SESSION.toString().toUpperCase(),
                "1-1-1-1-1", "00000000-0000-0000-0000-00000000000g")) {
            assertThrows(IllegalStateException.class,
                    () -> context(List.of(primary(USER.toString(), invalid))), invalid);
        }
    }

    @Test
    void duplicateSessionClaimsOrPrimaryCredentialsFailClosed() {
        ClaimOrigin origin = origin(USER.toString());
        AuthorizationCredential duplicate = new AuthorizationCredential(origin,
                List.of(new Claim("sid", SESSION.toString(), origin),
                        new Claim("sid", SESSION.toString(), origin)));
        assertThrows(IllegalStateException.class, () -> context(List.of(duplicate)));
        assertThrows(IllegalStateException.class, () -> context(List.of(
                primary(USER.toString(), SESSION.toString()),
                primary(USER.toString(), SESSION.toString()))));
    }

    @Test
    void serviceOnlyAdmissionHasNoIamCaller() {
        ServiceIdentity groups = new ServiceIdentity("groups", "groups-main");
        DefaultIdentityContext identity = context(List.of(service(groups)));
        assertEquals(Optional.empty(), identity.userId());
        assertEquals(Optional.empty(), identity.sessionId());
        assertEquals(Optional.empty(), identity.mediator());
        assertFalse(identity.isAuthenticated());
    }

    @Test
    void delegatedAdmissionExposesUserSessionAndMediator() {
        ServiceIdentity groups = new ServiceIdentity("groups", "groups-main");
        DefaultIdentityContext identity = context(List.of(primary(USER.toString(), SESSION.toString(), groups),
            service(groups)));
        assertEquals(USER, identity.requireUserId());
        assertEquals(SESSION, identity.requireSessionId());
        assertEquals(Optional.of(groups), identity.mediator());
    }

    private static DefaultIdentityContext context(List<AuthorizationCredential> credentials) {
        AuthorizationContext authorization = mock(AuthorizationContext.class);
        List<AuthorizationCredential> primaries = credentials.stream()
            .filter(credential -> PROFILE.issuer().equals(credential.origin().issuer())
                && PROFILE.name().equals(credential.origin().profile()))
            .toList();
        when(authorization.credentialsFrom(PROFILE.issuer(), PROFILE.name())).thenReturn(primaries);
        if (primaries.size() > 1) {
            when(authorization.findUniqueCredential(PROFILE.issuer(), PROFILE.name()))
                .thenThrow(new IllegalStateException("Ambiguous credential"));
        } else {
            when(authorization.findUniqueCredential(PROFILE.issuer(), PROFILE.name()))
                .thenReturn(primaries.stream().findFirst());
        }
        when(authorization.credentials()).thenReturn(credentials);
        IamCredentialVerifier verifier = mock(IamCredentialVerifier.class);
        JwtCredentialCodec codec = mock(JwtCredentialCodec.class);
        when(verifier.requireCodec()).thenReturn(codec);
        when(codec.profile()).thenReturn(PROFILE);
        return new DefaultIdentityContext(authorization, verifier);
    }

    private static AuthorizationCredential primary(String userId, String sessionId) {
        return primary(userId, sessionId, null);
    }

    private static AuthorizationCredential primary(String userId, String sessionId, ServiceIdentity mediator) {
        ClaimOrigin origin = origin(PROFILE.issuer(), PROFILE.name(), userId, mediator);
        return new AuthorizationCredential(origin, List.of(new Claim("sid", sessionId, origin)));
    }

    private static AuthorizationCredential service(ServiceIdentity identity) {
        ClaimOrigin origin = origin(identity.issuer(), "service", identity.deployment(), null);
        return new AuthorizationCredential(origin, List.of());
    }

    private static ClaimOrigin origin(String userId) {
        return origin(PROFILE.issuer(), PROFILE.name(), userId, null);
    }

    private static ClaimOrigin origin(String issuer, String profile, String subject, ServiceIdentity mediator) {
        ClaimOrigin origin = new ClaimOrigin(issuer, profile, Set.of("sw-api-v1"),
                Optional.of(subject), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
        return mediator == null ? origin : origin.withMediator(mediator);
    }
}
