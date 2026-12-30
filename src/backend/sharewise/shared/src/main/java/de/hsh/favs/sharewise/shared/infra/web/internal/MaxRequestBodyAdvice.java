package de.hsh.favs.sharewise.shared.infra.web.internal;

import de.hsh.favs.sharewise.shared.infra.web.MaxRequestBody;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ContentTooLargeException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Enforces {@link MaxRequestBody} by reading the body, up to the limit, before its converter runs.
 * Transport failures therefore surface here as {@link IOException}, separate from the converter's
 * decoding failures.
 */
@ControllerAdvice
class MaxRequestBodyAdvice extends RequestBodyAdviceAdapter {

    @Override
    public boolean supports(MethodParameter parameter, Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) {
        return parameter.hasParameterAnnotation(MaxRequestBody.class);
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage message, MethodParameter parameter, Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        int limit = parameter.getParameterAnnotation(MaxRequestBody.class).value();
        HttpHeaders headers = message.getHeaders();
        if (headers.getContentLength() > limit) {
            throw new ContentTooLargeException(null);
        }
        byte[] body = message.getBody().readNBytes(limit + 1);
        if (body.length > limit) {
            throw new ContentTooLargeException(null);
        }
        return new BufferedMessage(headers, new ByteArrayInputStream(body));
    }

    private static final class BufferedMessage implements HttpInputMessage {
        private final HttpHeaders headers;
        private final InputStream body;

        private BufferedMessage(HttpHeaders headers, InputStream body) {
            this.headers = headers;
            this.body = body;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public InputStream getBody() {
            return body;
        }
    }
}
