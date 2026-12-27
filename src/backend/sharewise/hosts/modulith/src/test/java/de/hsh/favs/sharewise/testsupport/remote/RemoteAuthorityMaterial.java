package de.hsh.favs.sharewise.testsupport.remote;

import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** IAM/Groups signing trust, service leaves and HTTPS server material for remote-authority E2Es. */
public final class RemoteAuthorityMaterial {
    public static final String IAM_ISSUER = "https://iam.sharewise.test";
    public static final String GROUPS_ISSUER = "https://groups.sharewise.test";
    public static final ServiceIdentity GROUPS = new ServiceIdentity(
            IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL, "groups-main");
    public static final ServiceIdentity FINANCE = new ServiceIdentity(
            GroupMembershipVerificationProtocol.DELEGATED_PRINCIPAL, "finance-shard-0");

    private final TrustMaterial iam;
    private final TrustMaterial groups;
    private final HttpsTestMaterial https;
    private final Path credentialAnchor;
    private final CredentialCertificates.Issued groupsLeaf;
    private final CredentialCertificates.Issued financeLeaf;

    private RemoteAuthorityMaterial(TrustMaterial iam, TrustMaterial groups, HttpsTestMaterial https,
            Path credentialAnchor, CredentialCertificates.Issued groupsLeaf,
            CredentialCertificates.Issued financeLeaf) {
        this.iam = Objects.requireNonNull(iam, "iam");
        this.groups = groups;
        this.https = Objects.requireNonNull(https, "https");
        this.credentialAnchor = Objects.requireNonNull(credentialAnchor, "credentialAnchor");
        this.groupsLeaf = groupsLeaf;
        this.financeLeaf = financeLeaf;
    }

    public static RemoteAuthorityMaterial iamProvider(Path directory) throws Exception {
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth", IAM_ISSUER, true);
        HttpsTestMaterial https = HttpsTestMaterial.provision(directory, "localhost");
        Path credentialAnchor = CredentialCertificates.writePem(directory, "credential-ca.pem", iam.ca().pem());
        CredentialCertificates.Issued groupsLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(GROUPS.principal(), GROUPS.deployment()), https.notBefore(), https.notAfter());
        return new RemoteAuthorityMaterial(iam, null, https, credentialAnchor, groupsLeaf, null);
    }

    public static RemoteAuthorityMaterial groupsProvider(Path directory) throws Exception {
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth", IAM_ISSUER, true);
        TrustMaterial groups = RestrictedCompositionFixture.provision(directory, "sharewise.groups.attestation",
                GROUPS_ISSUER, true);
        HttpsTestMaterial https = HttpsTestMaterial.provision(directory, "localhost");
        Path credentialAnchor = CredentialCertificates.writePem(directory, "credential-ca.pem", iam.ca().pem());
        CredentialCertificates.Issued financeLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), https.notBefore(), https.notAfter());
        return new RemoteAuthorityMaterial(iam, groups, https, credentialAnchor, null, financeLeaf);
    }

    public static RemoteAuthorityMaterial both(Path directory) throws Exception {
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth", IAM_ISSUER, true);
        TrustMaterial groups = RestrictedCompositionFixture.provision(directory, "sharewise.groups.attestation",
                GROUPS_ISSUER, true);
        HttpsTestMaterial https = HttpsTestMaterial.provision(directory, "localhost");
        Path credentialAnchor = CredentialCertificates.writePem(directory, "credential-ca.pem", iam.ca().pem());
        CredentialCertificates.Issued groupsLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(GROUPS.principal(), GROUPS.deployment()), https.notBefore(), https.notAfter());
        CredentialCertificates.Issued financeLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), https.notBefore(), https.notAfter());
        return new RemoteAuthorityMaterial(iam, groups, https, credentialAnchor, groupsLeaf, financeLeaf);
    }

    public TrustMaterial iam() {
        return iam;
    }

    public TrustMaterial groups() {
        return groups;
    }

    public HttpsTestMaterial https() {
        return https;
    }

    public Path credentialAnchor() {
        return credentialAnchor;
    }

    public CredentialCertificates.Issued groupsLeaf() {
        return groupsLeaf;
    }

    public CredentialCertificates.Issued financeLeaf() {
        return financeLeaf;
    }

    public Map<String, Object> iamServletSettings() {
        Map<String, Object> settings = new HashMap<>(RestrictedCompositionFixture.propertyMap(iam));
        settings.putAll(https.serverProperties());
        settings.putAll(inboundService(IamIdentityVerificationProtocol.AUDIENCE,
                IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL));
        return settings;
    }

    public Map<String, Object> groupsServletSettings() {
        Map<String, Object> settings = new HashMap<>(RestrictedCompositionFixture.propertyMap(iam));
        settings.putAll(RestrictedCompositionFixture.propertyMap(groups));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", IAM_ISSUER);
        settings.putAll(https.serverProperties());
        settings.putAll(inboundService(GroupMembershipVerificationProtocol.AUDIENCE,
                GroupMembershipVerificationProtocol.DELEGATED_PRINCIPAL));
        return settings;
    }

    public Map<String, Object> inboundService(String audience, String principal) {
        return Map.of(
                "sharewise.service.inbound.enabled", "true",
                "sharewise.service.inbound.audience", audience,
                "sharewise.service.inbound.principals", principal,
                "sharewise.service.inbound.trust-anchor-file", credentialAnchor.toString());
    }
}
