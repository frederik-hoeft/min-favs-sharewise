package de.hsh.favs.sharewise.identity.internal.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** The IAM authority's controllers, input factories and credential-entry policy. */
@Configuration(proxyBeanMethods = false)
@Import({IamHttpSecurityConfiguration.class, IamAccountController.class,
    IamAuthenticationController.class, IamPasswordController.class, IamProfilesController.class,
    IamDomainPrincipalController.class,
    AccountProfileUpdateFactory.class, LoginCommandFactory.class, PasswordChangeCommandFactory.class,
    RegistrationCommandFactory.class})
public class IamAuthorityWebConfiguration { }
