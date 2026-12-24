package de.hsh.favs.sharewise.identity.internal;

import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;

/** IAM-owned JWT signer category and access-token purpose. */
public final class IamSignerNames {
    public static final String CATEGORY = "iam";
    public static final String PURPOSE = "access";

    private IamSignerNames() {
    }

    public static JwtSignerPolicy policy() {
        return new JwtSignerPolicy(CATEGORY, PURPOSE);
    }

    public static JwtSignerName signer(String deployment) {
        return new JwtSignerName(CATEGORY, PURPOSE, deployment);
    }
}
