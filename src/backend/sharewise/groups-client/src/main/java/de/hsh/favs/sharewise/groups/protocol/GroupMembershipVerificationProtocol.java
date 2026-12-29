package de.hsh.favs.sharewise.groups.protocol;

import de.hsh.favs.sharewise.shared.infra.http.DestinationId;

/** Names, route and destination binding for current Group membership verification. */
public final class GroupMembershipVerificationProtocol {
    public static final DestinationId DESTINATION = new DestinationId("groups");
    public static final String PATH = "/api/groups/v1/domain-principal/verify";
    public static final String AUDIENCE = "urn:sharewise:api:groups";
    public static final String KIND = "membership";
    public static final String DELEGATED_PRINCIPAL = "finance";
    public static final String INELIGIBLE_CODE = "group_not_found";
    public static final String UNAVAILABLE_CODE = "group_membership_unavailable";

    private GroupMembershipVerificationProtocol() {
    }
}
