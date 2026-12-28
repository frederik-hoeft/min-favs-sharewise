package de.hsh.favs.sharewise.identity.protocol;

import de.hsh.favs.sharewise.shared.infra.http.DestinationId;

/** Names, route and destination binding for current IAM identity verification. */
public final class IamIdentityVerificationProtocol {
    public static final DestinationId DESTINATION = new DestinationId("iam");
    public static final String PATH = "/api/iam/v1/domain-principal/verify";
    public static final String AUDIENCE = "urn:sharewise:api:iam";
    public static final String KIND = "identity";
    public static final String DELEGATED_PRINCIPAL = "groups";
    public static final String INELIGIBLE_CODE = "iam_identity_ineligible";
    public static final String UNAVAILABLE_CODE = "iam_identity_unavailable";

    private IamIdentityVerificationProtocol() {
    }
}
