package de.hsh.favs.sharewise.identity.internal;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Selects semantic identity and operation evidence without scanning authority implementations. */
@Configuration(proxyBeanMethods = false)
@Import({IamClockConfiguration.class, IamPrimaryVerificationConfiguration.class,
    IamCredentialVerifier.class, IamIngressInitializer.class, IamOperationSecurityConfiguration.class,
    IamPrimaryCredentialProvider.class, DefaultIdentityContext.class,
    OperationDirectUserCredentialSource.class})
public class IamClientComponentsConfiguration { }
