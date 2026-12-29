package de.hsh.favs.sharewise.groups.api.v1;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.groups.internal.authorization.GroupCurrentMembershipVerification;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Production Group membership verification route: admission, request shape and typed mapping. */
@ComponentTest
@SpringBootTest(classes = ShareWiseApplication.class, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
@Import({TestAccessTokenConfiguration.class, TestServiceTokenConfiguration.class})
class GroupMembershipVerificationHttpTests {
    private static final String PATH = GroupMembershipVerificationProtocol.PATH;
    private static final UUID USER = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID SESSION = UUID.fromString("12345678-1234-4123-8123-1234567890ac");
    private static final UUID GROUP = UUID.fromString("019ab800-0000-7000-8000-000000000301");
    private static final String BODY = "{\"kind\":\"membership\",\"scope\":\"" + GROUP + "\"}";

    @Autowired MockMvc mvc;

    @MockitoBean(name = "httpOperationIngressDispatcher", enforceOverride = true)
    OperationIngressDispatcher ingress;

    @Test
    void directCallerReceivesNoStoreSuccess() throws Exception {
        when(ingress.dispatch(eq(GroupCurrentMembershipVerification.class), any()))
                .thenReturn(Result.ok(new VerifiedGroupMembership(USER, GROUP, GroupRole.ADMIN, TestAccessTokens.NOW)));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString())))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.userId").value(USER.toString()))
            .andExpect(jsonPath("$.groupId").value(GROUP.toString()))
            .andExpect(jsonPath("$.role").value("ADMIN"))
            .andExpect(jsonPath("$.verifiedAt").value(TestAccessTokens.NOW.toString()));
    }

    @Test
    void financeDelegationIsAdmitted() throws Exception {
        when(ingress.dispatch(eq(GroupCurrentMembershipVerification.class), any()))
                .thenReturn(Result.ok(new VerifiedGroupMembership(USER, GROUP, GroupRole.MEMBER, TestAccessTokens.NOW)));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.finance(),
                    GroupMembershipVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER,
                    "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(USER.toString()))
            .andExpect(jsonPath("$.role").value("MEMBER"));
    }

    @Test
    void financeTokenAddressedToIamIsRefusedAtGroupVerify() throws Exception {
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
    void serviceOnlyAndGroupsDelegationAreRefused() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.finance(),
                    GroupMembershipVerificationProtocol.AUDIENCE)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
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
    void missingAndUnknownKindAreRejectedBeforeDispatch() throws Exception {
        String bearer = "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"identity\"}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"membership\",\"scope\":\"not-a-uuid\"}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"membership\",\"scope\":\"" + GROUP + "\",\"role\":\"ADMIN\"}")
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("malformed_request"));
        verifyNoInteractions(ingress);
    }

    @Test
    void ineligibleAndUnavailableMapToAuthorityProblems() throws Exception {
        String bearer = "Bearer " + TestAccessTokens.accessToken(USER, SESSION.toString());
        when(ingress.dispatch(eq(GroupCurrentMembershipVerification.class), any()))
                .thenReturn(Result.err(GroupAuthorizationVerificationFailure.INELIGIBLE));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isNotFound())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.code").value(GroupMembershipVerificationProtocol.INELIGIBLE_CODE));
        when(ingress.dispatch(eq(GroupCurrentMembershipVerification.class), any()))
                .thenReturn(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.code").value(GroupMembershipVerificationProtocol.UNAVAILABLE_CODE));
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
}
