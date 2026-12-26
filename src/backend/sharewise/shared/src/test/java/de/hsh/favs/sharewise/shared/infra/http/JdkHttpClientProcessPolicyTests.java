package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class JdkHttpClientProcessPolicyTests {
    @Test
    void applyLoadsMultiExchangeWithConnectRetryDisabled() throws Exception {
        JdkHttpClientProcessPolicy.apply();
        JdkHttpClientProcessPolicy.require();
        assertEquals("true", System.getProperty(JdkHttpClientProcessPolicy.DISABLE_RETRY_CONNECT));
        assertEquals("false", System.getProperty(JdkHttpClientProcessPolicy.ENABLE_ALL_METHOD_RETRY));
        Class<?> multiExchange = Class.forName("jdk.internal.net.http.MultiExchange");
        Field retryConnect = multiExchange.getDeclaredField("RETRY_CONNECT");
        Field retryAlways = multiExchange.getDeclaredField("RETRY_ALWAYS");
        retryConnect.setAccessible(true);
        retryAlways.setAccessible(true);
        assertFalse(retryConnect.getBoolean(null), "MultiExchange captured ConnectException retry");
        assertFalse(retryAlways.getBoolean(null), "MultiExchange captured all-method retry");
    }

    @Test
    void uncertainGetAndHeadAreRejected() {
        IllegalArgumentException get = assertThrows(IllegalArgumentException.class,
            () -> DestinationCall.uncertain(HttpMethod.GET, "/v1/verify"));
        assertTrue(get.getMessage().contains("GET"));
        IllegalArgumentException head = assertThrows(IllegalArgumentException.class,
            () -> DestinationCall.uncertain(HttpMethod.HEAD, "/v1/verify"));
        assertTrue(head.getMessage().contains("HEAD"));
    }
}
