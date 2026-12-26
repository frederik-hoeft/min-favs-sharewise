package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Mints a destination-audience Service JWT from this deployment's signing material. */
public final class ServiceAudienceSigner {
    private final ServiceIdentity identity;
    private final JwtSignatureService signatures;
    private final Clock clock;
    private final Map<String, JwtCredentialCodec> codecs = new ConcurrentHashMap<>();

    public ServiceAudienceSigner(ServiceIdentity identity, JwtSignatureService signatures, Clock clock) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.signatures = Objects.requireNonNull(signatures, "signatures");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public String sign(String audience) {
        Objects.requireNonNull(audience, "audience");
        JwtCredentialCodec codec = codecs.computeIfAbsent(audience, this::codec);
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        return codec.sign(JwtIssueRequest.service(identity, UUID.randomUUID().toString(), now, now,
            now.plusSeconds(30)));
    }

    private JwtCredentialCodec codec(String audience) {
        JwtCredentialProfile profile = new JwtCredentialProfile(
            "service", identity.issuer(), ServiceCredentialVerifier.TOKEN_TYPE, Set.of(audience),
            JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
            ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        return new JwtCredentialCodec(profile, signatures, clock);
    }
}
