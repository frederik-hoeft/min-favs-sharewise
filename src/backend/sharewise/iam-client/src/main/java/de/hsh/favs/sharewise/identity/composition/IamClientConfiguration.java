package de.hsh.favs.sharewise.identity.composition;

import de.hsh.favs.sharewise.identity.internal.IamClientComponentsConfiguration;
import de.hsh.favs.sharewise.identity.internal.web.HttpIamInputContributor;
import de.hsh.favs.sharewise.identity.internal.web.IamBearerSecurityConfiguration;
import de.hsh.favs.sharewise.identity.internal.web.IamIdentityExceptionHandler;
import de.hsh.favs.sharewise.shared.infra.claims.internal.ServiceCredentialConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** IAM credentials and semantic identity in a consuming HTTP application. */
@Configuration(proxyBeanMethods = false)
@Import({IamClientComponentsConfiguration.class, IamBearerSecurityConfiguration.class,
    HttpIamInputContributor.class, IamIdentityExceptionHandler.class, ServiceCredentialConfiguration.class})
public class IamClientConfiguration { }
