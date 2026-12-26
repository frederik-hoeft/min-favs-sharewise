package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Builds an SSLContext that trusts only the configured Transport CA bundle. */
public final class TlsContexts {
    private TlsContexts() {
    }

    public static SSLContext fromTrustAnchorPem(Path trustAnchorFile) {
        Objects.requireNonNull(trustAnchorFile, "trustAnchorFile");
        try {
            List<X509Certificate> anchors = PkixCertificates.readPem(trustAnchorFile);
            if (anchors.isEmpty()) {
                throw new IllegalStateException("Transport trust-anchor file contains no certificates");
            }
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null);
            int index = 0;
            for (X509Certificate certificate : anchors) {
                store.setCertificateEntry("transport-ca-" + index, certificate);
                index++;
            }
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(store);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, factory.getTrustManagers(), null);
            return context;
        } catch (IllegalStateException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot initialize destination TLS trust", failure);
        }
    }
}
