package de.hsh.favs.sharewise.identity.internal.auth;

import de.hsh.favs.sharewise.identity.internal.auth.account.AccountStore;
import de.hsh.favs.sharewise.identity.internal.auth.account.LoginLockoutPolicy;
import de.hsh.favs.sharewise.identity.internal.auth.credential.Pbkdf2CredentialEncoder;
import de.hsh.favs.sharewise.identity.internal.auth.credential.CredentialEncoder;
import de.hsh.favs.sharewise.identity.internal.auth.credential.PasswordPolicy;
import de.hsh.favs.sharewise.identity.internal.auth.session.RefreshTokenStore;
import de.hsh.favs.sharewise.identity.internal.auth.session.SessionPolicy;
import de.hsh.favs.sharewise.identity.internal.auth.session.SessionLifecycleStore;
import de.hsh.favs.sharewise.identity.internal.auth.session.SessionStore;
import de.hsh.favs.sharewise.identity.internal.auth.token.AccessTokenIssuer;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import de.hsh.favs.sharewise.shared.infra.security.JwtPemKeyConfiguration;
import de.hsh.favs.sharewise.identity.internal.auth.token.PrimaryAccessTokenIssuer;
import de.hsh.favs.sharewise.shared.infra.security.ApplicationTokenGenerator;
import de.hsh.favs.sharewise.shared.infra.security.ApplicationTokenParser;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.internal.IamClockConfiguration;
import de.hsh.favs.sharewise.identity.internal.profile.AccountProfileService;
import de.hsh.favs.sharewise.identity.internal.profile.ProfileLookupService;
import de.hsh.favs.sharewise.identity.internal.profile.AccountProfileStore;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Scope;

/**
 * Fail-closed production authentication wiring. Enable only with provisioned IAM
 * signing/verification keys; no test fixtures are scanned.
 * F1 owns exposure of these application services through HTTP/operation ingress.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.iam.auth", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(IamAuthenticationSettings.class)
@Import(IamClockConfiguration.class)
class IamAuthenticationConfiguration {

    @Bean
    PasswordPolicy iamPasswordPolicy() {
        return PasswordPolicy.initial();
    }

    @Bean
    CredentialEncoder iamCredentialEncoder(PasswordPolicy policy) {
        return new Pbkdf2CredentialEncoder(policy);
    }

    @Bean
    DummyVerifier iamDummyVerifier(CredentialEncoder encoder) {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        java.util.Arrays.fill(random, (byte) 0);
        return new DummyVerifier(encoder.encode(password));
    }

    record DummyVerifier(String encoded) { }

    @Bean("iamPrimaryJwtCredentialCodec")
    JwtCredentialCodec iamPrimaryJwtCredentialCodec(IamAuthenticationSettings settings,
            @Qualifier("iamClock") Clock clock) {
        if (settings.issuer() == null || settings.issuer().isBlank()
                || settings.audience() == null || settings.audience().isBlank()
                || settings.activeKeyId() == null || settings.activeKeyId().isBlank()
                || settings.keys() == null || settings.keys().isEmpty()) {
            throw new IllegalStateException("IAM primary JWT trust and signing configuration is required");
        }
        JwtCredentialProfile profile = new JwtCredentialProfile(
                "iam-access", settings.issuer(), "sw-iam-access+jwt", Set.of(settings.audience()),
                JwtCredentialProfile.Kind.PRIMARY, Set.of(), settings.session().accessLifetime(),
                Duration.ofSeconds(30), 4096);
        return new JwtCredentialCodec(profile,
                JwtPemKeyConfiguration.load(settings.keys().stream().map(key -> new JwtPemKeyConfiguration.Key(
                    key.id(), key.publicKeyFile(), key.privateKeyFile())).toList(), Optional.of(settings.activeKeyId())), clock);
    }

    @Bean
    AccessTokenIssuer iamAccessTokenIssuer(@Qualifier("iamPrimaryJwtCredentialCodec") JwtCredentialCodec codec) {
        return new PrimaryAccessTokenIssuer(codec);
    }

    @Bean
    SessionPolicy iamSessionPolicy(IamAuthenticationSettings settings) {
        return settings.session().toPolicy();
    }

    @Bean
    LoginLockoutPolicy iamLoginLockoutPolicy(IamAuthenticationSettings settings) {
        return settings.lockout().toPolicy();
    }

    @Bean
    @Scope("operation")
    InitialAuthentication iamInitialAuthentication(SessionStore sessions, RefreshTokenStore refreshTokens,
            UuidV7Generator identifiers, ApplicationTokenGenerator secrets, SessionPolicy policy, AccessTokenIssuer accessTokens) {
        return new InitialAuthentication(sessions, refreshTokens, identifiers, secrets, policy, accessTokens);
    }

    @Bean
    @Scope("operation")
    SessionLifecycleService iamSessionLifecycleService(Transactions transactions, SessionLifecycleStore sessions,
            RefreshTokenStore refreshTokens, UuidV7Generator identifiers, ApplicationTokenGenerator credentials,
            ApplicationTokenParser tokenParser, SessionPolicy policy,
            AccessTokenIssuer accessTokens, @Qualifier("iamClock") Clock clock) {
        return new SessionLifecycleService(transactions, sessions, refreshTokens, identifiers, credentials, tokenParser,
                policy, accessTokens, clock);
    }

    @Bean
    UserEventPublisher iamUserEventPublisher(ApplicationEventPublisher events) {
        return new SpringUserEventPublisher(events);
    }

    @Bean
    @Scope("operation")
    RegistrationService iamRegistrationService(Transactions transactions, AccountStore accounts,
            CredentialEncoder credentials, InitialAuthentication authentication, UserEventPublisher events,
            @Qualifier("iamClock") Clock clock) {
        return new RegistrationService(transactions, accounts, credentials, authentication, events, clock);
    }

    @Bean
    @Scope("operation")
    LoginService iamLoginService(Transactions transactions, AccountStore accounts,
            CredentialEncoder credentials, InitialAuthentication authentication,
            LoginLockoutPolicy lockouts, @Qualifier("iamClock") Clock clock, DummyVerifier dummy) {
        return new LoginService(transactions, accounts, credentials, authentication, lockouts,
                clock, dummy.encoded());
    }

    @Bean
    @Scope("operation")
    PasswordChangeService iamPasswordChangeService(IdentityContext identity, Transactions transactions,
            AccountStore accounts, SessionLifecycleStore sessions, CredentialEncoder encoder,
            LoginLockoutPolicy lockouts, @Qualifier("iamClock") Clock clock) {
        return new PasswordChangeService(identity, transactions, accounts, sessions, encoder, lockouts, clock);
    }

    @Bean
    @Scope("operation")
    ProfileLookupService iamProfileLookupService(IdentityContext identity, Transactions transactions, AccountProfileStore profiles) {
        return new ProfileLookupService(identity, transactions, profiles);
    }

    @Bean
    @Scope("operation")
    AccountProfileService iamAccountProfileService(IdentityContext identity, Transactions transactions,
            AccountProfileStore profiles) {
        return new AccountProfileService(identity, transactions, profiles);
    }

}
