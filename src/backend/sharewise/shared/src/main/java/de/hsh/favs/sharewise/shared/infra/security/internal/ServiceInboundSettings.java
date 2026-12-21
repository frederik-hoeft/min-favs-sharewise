package de.hsh.favs.sharewise.shared.infra.security.internal;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Inbound Service JWT verification for a host's logical destination audience. */
@ConfigurationProperties(prefix = "sharewise.service.inbound")
public record ServiceInboundSettings(
    boolean enabled,
    String audience,
    String trustAnchorFile,
    List<String> principals
) {
    public ServiceInboundSettings {
        principals = principals == null ? List.of() : List.copyOf(principals);
    }
}
