package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CERT_EXP;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CERT_NBF;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS_SERVICE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.NOW;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.SESSION;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import de.hsh.favs.sharewise.shared.result.Result;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;

/** Service JWT, delegated IAM and outbound credential attachment. */
class InterServiceCredentialTests {
    @TempDir Path directory;
    private InterServiceHttpsFixture https;

    @BeforeEach
    void start() throws Exception {
        https = InterServiceHttpsFixture.start(directory);
    }

    @AfterEach
    void stop() {
        if (https != null) {
            https.close();
        }
    }

    @Test
    void httpsCallAttachesServiceJwtAndDirectUserTokenAndDoesNotFollowRedirects() throws Exception {
        String iamCompact = https.iamCodec.sign(new JwtIssueRequest(USER, SESSION, "iam-jti", NOW, NOW,
            NOW.plusSeconds(120), Optional.empty(), Map.of()));
        InterServiceHttpClient client = https.client(true, () -> Optional.of(new OpaqueCredential(iamCompact)));
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertTrue(https.authorization.get().startsWith("Bearer ey"));
        SignedJWT jwt = SignedJWT.parse(https.authorization.get().substring(7));
        assertEquals("urn:sharewise:api:groups", jwt.getJWTClaimsSet().getAudience().getFirst());
        assertEquals("Bearer " + iamCompact, https.delegated.get());
        assertEquals("finance", https.admittedPrincipal.get());
        assertEquals(USER.toString(), https.admittedUser.get());
        int verifyBeforeRedirect = https.verifyHits.get();
        Result<Probe, InterServiceHttpFailure> redirect = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/gone"), Probe.class);
        InterServiceHttpFailure redirectFailure = redirect.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class, redirectFailure);
        assertEquals("redirect", ((InterServiceHttpFailure.Unavailable) redirectFailure).reason());
        assertEquals(verifyBeforeRedirect, https.verifyHits.get());
        assertThrows(IllegalArgumentException.class, () -> InterServiceCall.get("//evil.example/steal"));
        assertThrows(IllegalArgumentException.class, () -> InterServiceCall.get("/v1/verify#x"));
        assertThrows(IllegalArgumentException.class, () -> InterServiceCall.uncertain(HttpMethod.GET, "/v1/verify"));
    }

    @Test
    void expiredDelegatedIamIsUnauthorizedWithoutAdmittingTheUser() {
        String expired = https.iamCodec.sign(new JwtIssueRequest(USER, SESSION, "expired-jti", NOW.minusSeconds(180),
            NOW.minusSeconds(180), NOW.minusSeconds(120), Optional.empty(), Map.of()));
        InterServiceHttpClient client = https.client(true, () -> Optional.of(new OpaqueCredential(expired)));
        Result<Probe, InterServiceHttpFailure> stale = client.execute(GROUPS,
            InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
        InterServiceHttpFailure.Unavailable unauthorized = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            stale.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("unauthorized", unauthorized.reason());
        assertEquals(Optional.of(401), unauthorized.status());
        assertNull(https.admittedUser.get());
        assertNull(https.admittedPrincipal.get());
    }

    @Test
    void rejectedServiceJwtIsUnauthorized() {
        PkixTestCertificates.Issued groupsLeaf = PkixTestCertificates.issue(https.credentialCa,
            JwtSignerName.service(GROUPS_SERVICE.principal(), GROUPS_SERVICE.deployment()), CERT_NBF, CERT_EXP);
        InterServiceHttpClient impersonating = https.client(GROUPS_SERVICE, groupsLeaf, false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> rejected = impersonating.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unauthorized = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            rejected.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("unauthorized", unauthorized.reason());
        assertEquals(Optional.of(401), unauthorized.status());
        assertNull(https.admittedPrincipal.get());
        assertNull(https.admittedUser.get());
    }

    @Test
    void serviceOnlyCallDoesNotForwardAvailableIam() {
        String iamCompact = https.iamCodec.sign(new JwtIssueRequest(USER, SESSION, "iam-jti", NOW, NOW,
            NOW.plusSeconds(120), Optional.empty(), Map.of()));
        InterServiceHttpClient client = https.client(true, () -> Optional.of(new OpaqueCredential(iamCompact)));
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertNull(https.delegated.get());
        assertEquals("finance", https.admittedPrincipal.get());
        assertNull(https.admittedUser.get());
    }

    @Test
    void mediatedOrDisabledDelegationOmitsUserTokenAndForbiddenIsUnavailable() {
        InterServiceHttpClient withoutDelegation = https.client(false, () -> Optional.of(new OpaqueCredential("secret")));
        withoutDelegation.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals(null, https.delegated.get());
        https.status.set(403);
        https.hits.set(0);
        InterServiceHttpClient forbidden = https.client(true, Optional::empty);
        Result<Probe, InterServiceHttpFailure> refused = forbidden.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            refused.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(403), unavailable.status());
        assertEquals(1, https.hits.get());
        https.status.set(200);
        Result<Probe, InterServiceHttpFailure> recovered = forbidden.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void requiredDelegationWithoutMaterialDoesNotCallTheNetwork() {
        https.hits.set(0);
        InterServiceHttpClient client = https.client(true, Optional::empty);
        Result<Probe, InterServiceHttpFailure> missing = client.execute(GROUPS,
            InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
        InterServiceHttpFailure failure = missing.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class, failure);
        assertEquals("delegation_missing", ((InterServiceHttpFailure.Unavailable) failure).reason());
        assertEquals(0, https.hits.get());
    }

    @Test
    void invalidCredentialIsUnavailableAndPostSerializesTheBody() {
        InterServiceHttpClient client = https.client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> unauthorized = client.execute(GROUPS,
            InterServiceCall.get("/v1/unauth"), Probe.class);
        InterServiceHttpFailure failure = unauthorized.fold(value -> {
            throw new AssertionError(value);
        }, err -> err);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failure);
        assertEquals("unauthorized", unavailable.reason());
        assertEquals(Optional.of(401), unavailable.status());
        assertEquals(Optional.of("invalid_credential"), unavailable.problemCode());
        Result<Probe, InterServiceHttpFailure> postedCall = client.execute(GROUPS,
            InterServiceCall.post("/v1/echo", Map.of("kind", "membership"), InterServiceCallAuth.SERVICE_ONLY),
            Probe.class);
        assertEquals("true", postedCall.fold(Probe::ok, err -> { throw new AssertionError(err); }));
        assertTrue(https.posted.get().contains("membership"));
    }
}
