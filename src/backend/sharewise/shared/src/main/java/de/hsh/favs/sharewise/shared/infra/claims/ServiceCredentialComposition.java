package de.hsh.favs.sharewise.shared.infra.claims;

import de.hsh.favs.sharewise.shared.infra.claims.internal.ServiceCredentialConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Host/client composition for independently verified Service JWT operation inputs. */
@Configuration(proxyBeanMethods = false)
@Import(ServiceCredentialConfiguration.class)
public class ServiceCredentialComposition { }
