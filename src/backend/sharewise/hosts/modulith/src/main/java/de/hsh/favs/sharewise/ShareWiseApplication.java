package de.hsh.favs.sharewise;

import de.hsh.favs.sharewise.brokerpublication.composition.BrokerPublicationCompositionConfiguration;
import de.hsh.favs.sharewise.finance.composition.FinanceConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupLocalAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.http.JdkHttpClientProcessPolicy;
import de.hsh.favs.sharewise.identity.composition.IamAuthorityConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamLocalIdentityPortConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication(scanBasePackages = {
    "de.hsh.favs.sharewise.system"
})
@Import({SharedInfrastructureConfiguration.class, IamAuthorityConfiguration.class,
    IamLocalIdentityPortConfiguration.class, GroupAuthorityConfiguration.class,
    GroupLocalAuthorizationPortConfiguration.class, FinanceConfiguration.class,
    BrokerPublicationCompositionConfiguration.class,
    ApiHttpSecurityConfiguration.class, InternalHttpsConfiguration.class})
public class ShareWiseApplication {

    public static void main(String[] args) {
        JdkHttpClientProcessPolicy.require();
        SpringApplication.run(ShareWiseApplication.class, args);
    }

}
