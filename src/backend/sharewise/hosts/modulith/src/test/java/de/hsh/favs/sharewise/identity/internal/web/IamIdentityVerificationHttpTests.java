package de.hsh.favs.sharewise.identity.internal.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.internal.verification.IamCurrentIdentityVerification;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokens;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Production IAM identity verification route: admission, request shape and typed mapping. */
@ComponentTest
@SpringBootTest(classes = {ShareWiseApplication.class, IamIdentityVerificationHttpTests.Fixture.class}, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
@Import({TestAccessTokenConfiguration.class, TestServiceTokenConfiguration.class})
class IamIdentityVerificationHttpTests {
    private static final String PATH = IamIdentityVerificationProtocol.PATH;
    private static final String BODY = "{\"kind\":\"identity\"}";
    private static final UUID USER = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID SESSION = UUID.fromString("12345678-1234-4123-8123-1234567890ac");

    @Autowired MockMvc mvc;

    @MockitoBean(name = "httpOperationIngressDispatcher", enforceOverride = true)
    OperationIngressDispatcher ingress;

    @Test
    void directCallerReceivesNoStoreSuccess() throws Exception {
        when(ingress.dispatch(eq(IamCurrentIdentityVerification.class), any()))
                .thenReturn(Result.ok(new VerifiedIdentity(USER, SESSION, TestAccessTokens.NOW)));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString())))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.userId").value(USER.toString()))
            .andExpect(jsonPath("$.sessionId").value(SESSION.toString()))
            .andExpect(jsonPath("$.checkedAt").value(TestAccessTokens.NOW.toString()));
    }

    @Test
    void groupsDelegationIsAdmitted() throws Exception {
        when(ingress.dispatch(eq(IamCurrentIdentityVerification.class), any()))
                .thenReturn(Result.ok(new VerifiedIdentity(USER, SESSION, TestAccessTokens.NOW)));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.groups(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER,
                    "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(USER.toString()));
    }

    @Test
    void groupsTokenAddressedToGroupsIsRefusedAtIamVerify() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.groups(),
                    GroupMembershipVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER,
                    "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString())))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
        verifyNoInteractions(ingress);
    }

    @Test
    void serviceOnlyAndFinanceDelegationAreRefused() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.groups(),
                    IamIdentityVerificationProtocol.AUDIENCE)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.finance(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER,
                    "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString())))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
        verifyNoInteractions(ingress);
    }

    @Test
    void missingAndUnknownKindAreRejectedBeforeDispatch() throws Exception {
        String bearer = "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"membership\"}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"identity\",\"scope\":\"" + USER + "\"}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("malformed_request"));
        verifyNoInteractions(ingress);
    }

    @Test
    void ineligibleAndUnavailableMapToAuthorityProblems() throws Exception {
        String bearer = "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString());
        when(ingress.dispatch(eq(IamCurrentIdentityVerification.class), any()))
                .thenReturn(Result.err(IdentityVerificationFailure.INELIGIBLE));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.code").value(IamIdentityVerificationProtocol.INELIGIBLE_CODE));
        when(ingress.dispatch(eq(IamCurrentIdentityVerification.class), any()))
                .thenReturn(Result.err(IdentityVerificationFailure.UNAVAILABLE));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.code").value(IamIdentityVerificationProtocol.UNAVAILABLE_CODE));
    }

    @Test
    void anonymousAndInvalidCredentialsNeverReachTheOperation() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("authentication_required"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
        verifyNoInteractions(ingress);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean
        IamDomainPrincipalController iamDomainPrincipalController(OperationIngressDispatcher ingress) {
            return new IamDomainPrincipalController(ingress);
        }
    }
}
