package de.hsh.favs.sharewise.shared.infra.security;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Bounded X.509 parsing for credential-signing certificates.
 *
 * <p>This is not a general certificate library. TLS leaves and arbitrary
 * embedded keys are rejected by later PKIX and purpose checks.
 */
public final class PkixCertificates {
    private static final String BEGIN = "-----BEGIN CERTIFICATE-----";
    private static final String END = "-----END CERTIFICATE-----";

    private PkixCertificates() {
    }

    /** Parses a PEM file containing one or more certificates. */
    public static List<X509Certificate> readPem(Path file) {
        Objects.requireNonNull(file, "file");
        try {
            // File cap is independent of per-certificate DER: a PEM may include a root
            // that signing snapshots later strip. 64 KiB is enough for leaf+intermediates+CA.
            if (Files.size(file) > 65_536L) {
                throw new IllegalArgumentException("Certificate file exceeds size limit");
            }
            return parsePem(Files.readString(file, StandardCharsets.US_ASCII));
        } catch (IOException | IllegalArgumentException failure) {
            throw new IllegalStateException("Invalid certificate file");
        }
    }

    /** Parses PEM certificate blocks in document order. */
    public static List<X509Certificate> parsePem(String pem) {
        Objects.requireNonNull(pem, "pem");
        List<X509Certificate> certificates = new ArrayList<>();
        String remaining = pem;
        while (true) {
            int begin = remaining.indexOf(BEGIN);
            if (begin < 0) {
                break;
            }
            int end = remaining.indexOf(END, begin);
            if (end < 0) {
                throw new IllegalArgumentException("Truncated PEM certificate");
            }
            String body = remaining.substring(begin + BEGIN.length(), end).replaceAll("\\s", "");
            certificates.add(parseDer(Base64.getDecoder().decode(body)));
            remaining = remaining.substring(end + END.length());
        }
        if (certificates.isEmpty()) {
            throw new IllegalArgumentException("PEM contains no certificates");
        }
        // PEM may include the trust root; token x5c may not (parseX5c uses MAX_CHAIN_CERTIFICATES).
        if (certificates.size() > PkixTrust.MAX_CHAIN_CERTIFICATES + 1) {
            throw new IllegalArgumentException("PEM contains too many certificates");
        }
        return List.copyOf(certificates);
    }

    /** Parses a single DER certificate with a size bound. */
    public static X509Certificate parseDer(byte[] der) {
        Objects.requireNonNull(der, "der");
        if (der.length == 0 || der.length > PkixTrust.MAX_CERTIFICATE_DER_BYTES) {
            throw new JwtCredentialException();
        }
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            if (!(factory.generateCertificate(new ByteArrayInputStream(der)) instanceof X509Certificate certificate)) {
                throw new JwtCredentialException();
            }
            return certificate;
        } catch (CertificateException failure) {
            throw new JwtCredentialException();
        }
    }

    /** Parses a leaf-first JWS {@code x5c} chain, omitting a redundant root. */
    public static List<X509Certificate> parseX5c(List<String> encoded) {
        Objects.requireNonNull(encoded, "encoded");
        if (encoded.isEmpty() || encoded.size() > PkixTrust.MAX_CHAIN_CERTIFICATES) {
            throw new JwtCredentialException();
        }
        List<X509Certificate> certificates = new ArrayList<>(encoded.size());
        for (String value : encoded) {
            if (value == null) {
                throw new JwtCredentialException();
            }
            try {
                certificates.add(parseDer(Base64.getDecoder().decode(value)));
            } catch (IllegalArgumentException failure) {
                throw new JwtCredentialException();
            }
        }
        return List.copyOf(certificates);
    }

    /** Returns the unique URI SAN as a signer name. */
    public static JwtSignerName signerName(X509Certificate certificate) {
        Objects.requireNonNull(certificate, "certificate");
        try {
            Collection<List<?>> sans = certificate.getSubjectAlternativeNames();
            if (sans == null) {
                throw new JwtCredentialException();
            }
            JwtSignerName found = null;
            for (List<?> san : sans) {
                if (san.size() < 2 || !Integer.valueOf(6).equals(san.getFirst())) {
                    continue;
                }
                if (!(san.get(1) instanceof String uri)) {
                    throw new JwtCredentialException();
                }
                JwtSignerName name = JwtSignerName.parse(URI.create(uri));
                if (found != null) {
                    throw new JwtCredentialException();
                }
                found = name;
            }
            if (found == null) {
                throw new JwtCredentialException();
            }
            return found;
        } catch (RuntimeException | CertificateParsingException failure) {
            throw new JwtCredentialException();
        }
    }

    /** Encodes certificates as compact PEM. */
    public static String toPem(List<X509Certificate> certificates) {
        Objects.requireNonNull(certificates, "certificates");
        StringBuilder pem = new StringBuilder();
        for (X509Certificate certificate : certificates) {
            try {
                pem.append(BEGIN).append('\n')
                    .append(Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(certificate.getEncoded()))
                    .append('\n').append(END).append('\n');
            } catch (CertificateEncodingException failure) {
                throw new IllegalStateException("Certificate encoding failed");
            }
        }
        return pem.toString();
    }
}
