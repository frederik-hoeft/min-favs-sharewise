package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;

/** Groups-owned JWT signer category and membership-attestation purpose. */
public final class GroupSignerNames {
    public static final String CATEGORY = "groups";
    public static final String PURPOSE = "membership";

    private GroupSignerNames() {
    }

    public static JwtSignerPolicy policy() {
        return new JwtSignerPolicy(CATEGORY, PURPOSE);
    }

    public static JwtSignerName signer(String deployment) {
        return new JwtSignerName(CATEGORY, PURPOSE, deployment);
    }
}
