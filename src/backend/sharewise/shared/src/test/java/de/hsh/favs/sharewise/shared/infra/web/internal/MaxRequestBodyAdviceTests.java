package de.hsh.favs.sharewise.shared.infra.web.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.web.MaxRequestBody;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.web.server.ContentTooLargeException;

class MaxRequestBodyAdviceTests {

    private static final int LIMIT = 8;

    private final MaxRequestBodyAdvice advice = new MaxRequestBodyAdvice();

    @Test
    void onlyAnnotatedParametersAreLimited() throws Exception {
        assertTrue(advice.supports(parameter(0), String.class, StringHttpMessageConverter.class));
        assertFalse(advice.supports(parameter(1), String.class, StringHttpMessageConverter.class));
    }

    @Test
    void aBodyAtTheLimitReachesTheConverterUnchangedWithOrWithoutADeclaredLength() throws Exception {
        for (OptionalLong length : new OptionalLong[] {OptionalLong.of(LIMIT), OptionalLong.empty()}) {
            HttpInputMessage bounded = read(message(new ByteArrayInputStream(new byte[LIMIT]), length));

            assertArrayEquals(new byte[LIMIT], bounded.getBody().readAllBytes());
            assertEquals("kept", bounded.getHeaders().getFirst("X-Test"));
        }
    }

    @Test
    void anOversizedDeclaredLengthIsRejectedWithoutReading() {
        InputStream unread = new InputStream() {
            @Override
            public int read() {
                throw new AssertionError("The body must not be read");
            }
        };

        assertThrows(ContentTooLargeException.class, () -> read(message(unread, OptionalLong.of(LIMIT + 1))));
    }

    @Test
    void anUndeclaredOversizedBodyIsReadAtMostOneBytePastTheLimit() {
        ByteArrayInputStream body = new ByteArrayInputStream(new byte[100]);

        assertThrows(ContentTooLargeException.class, () -> read(message(body, OptionalLong.empty())));
        assertEquals(100 - (LIMIT + 1), body.available());
    }

    @Test
    void aTransportFailurePropagatesUnchanged() {
        IOException reset = new IOException("connection reset");
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw reset;
            }
        };

        assertSame(reset, assertThrows(IOException.class, () -> read(message(failing, OptionalLong.empty()))));
    }

    private HttpInputMessage read(HttpInputMessage message) throws Exception {
        return advice.beforeBodyRead(message, parameter(0), String.class, StringHttpMessageConverter.class);
    }

    private static HttpInputMessage message(InputStream body, OptionalLong length) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Test", "kept");
        length.ifPresent(headers::setContentLength);
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return body;
            }

            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };
    }

    private static MethodParameter parameter(int index) throws NoSuchMethodException {
        return new MethodParameter(
            MaxRequestBodyAdviceTests.class.getDeclaredMethod("handler", String.class, String.class), index);
    }

    @SuppressWarnings("unused")
    private static void handler(@MaxRequestBody(LIMIT) String limited, String unlimited) {
    }
}
