package de.hsh.favs.sharewise.groups.internal.authorization;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Authority-only optional active signing configuration. */
@ConfigurationProperties(prefix = "sharewise.groups.attestation")
record GroupAttestationSettings(String signingCertificateFile, String signingKeyFile) {
}
