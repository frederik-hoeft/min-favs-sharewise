package de.hsh.favs.sharewise.identity.transport;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;

/** Host integration hook for IAM authority credential-entry protections. */
public interface IamCredentialEntrySecurityContribution {
    void contribute(HttpSecurity api);
}
