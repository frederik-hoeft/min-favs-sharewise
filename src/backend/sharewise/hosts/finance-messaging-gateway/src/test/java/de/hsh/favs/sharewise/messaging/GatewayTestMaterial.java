package de.hsh.favs.sharewise.messaging;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Real TLS and Service JWT signing material for one gateway and its Finance target. */
public record GatewayTestMaterial(HttpsTestMaterial https, CredentialCertificates.Authority credentialCa,
        MessagingGatewayProperties.Credential credential) {

    public static GatewayTestMaterial provision(Path directory) throws Exception {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued signer = CredentialCertificates.issue(ca, JwtSignerName.service(
                "finance-messaging-gateway", "finance-messaging-gateway-main"), notBefore, notAfter);
        return new GatewayTestMaterial(HttpsTestMaterial.provision(directory, "localhost"), ca,
                new MessagingGatewayProperties.Credential(null,
                        CredentialCertificates.writePem(directory, "credential-ca.pem", ca.pem()),
                        CredentialCertificates.writePem(directory, "signer.pem", signer.certificatePem()),
                        CredentialCertificates.writePem(directory, "signer-key.pem", signer.privateKeyPem())));
    }

    InterServiceHttpClient transport(URI baseUrl, Duration requestTimeout) {
        return MessagingGatewayConfiguration.transport(
                baseUrl, https.transportAnchor(), credential, Duration.ofSeconds(2), requestTimeout, 4);
    }

    /** Verifies a Service JWT exactly as the Finance API does. */
    ServiceCredentialVerifier verifier() {
        JwtCredentialProfile profile = new JwtCredentialProfile("service",
                ServiceIdentity.ISSUER_PREFIX + "finance-messaging-gateway", ServiceCredentialVerifier.TOKEN_TYPE,
                Set.of("urn:sharewise:api:finance"), JwtCredentialProfile.Kind.SERVICE, Set.of(),
                Duration.ofSeconds(60), Duration.ofSeconds(5), ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        PkixJwtSignatureService signatures = new PkixJwtSignatureService(
                credentialCa.trust(JwtSignerPolicy.service("finance-messaging-gateway")), Clock.systemUTC());
        return new ServiceCredentialVerifier(
                List.of(new JwtCredentialCodec(profile, signatures, Clock.systemUTC())));
    }

    public String[] simulatorArguments(URI targetUrl, String... further) {
        List<String> arguments = new ArrayList<>(List.of(
                "--target-url", targetUrl.toString(),
                "--transport-trust-anchor", https.transportAnchor().toString(),
                "--credential-trust-anchor", credential.trustAnchorFile().toString(),
                "--signing-certificate", credential.signingCertificateFile().toString(),
                "--signing-key", credential.signingKeyFile().toString()));
        arguments.addAll(Arrays.asList(further));
        return arguments.toArray(String[]::new);
    }
}
