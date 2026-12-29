package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Optional;
import org.springframework.http.MediaType;

/**
 * Bounded status, parsed media type and body of a completed HTTP attempt.
 *
 * <p>Caller-owned {@link ResponseContract} implementations use this to enforce
 * the exact success contract before mapping a body.
 */
public record CompletedHttpResponse(int status, Optional<MediaType> contentType, byte[] body) {
    public CompletedHttpResponse {
        contentType = contentType == null ? Optional.empty() : contentType;
        body = body == null ? new byte[0] : body;
    }
}
