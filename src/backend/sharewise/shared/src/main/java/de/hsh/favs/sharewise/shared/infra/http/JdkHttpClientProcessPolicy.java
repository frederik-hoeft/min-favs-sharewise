package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Process-wide JDK {@code HttpClient} retry policy for inter-service calls.
 *
 * <p>JDK 25's {@code MultiExchange} captures {@code jdk.httpclient.disableRetryConnect}
 * and {@code jdk.httpclient.enableAllMethodRetry} into static fields when that
 * class first loads. Hosts therefore set the properties at JVM start (or from
 * {@code main} before any HTTP client is created). This type then loads
 * {@code MultiExchange} under those properties so later {@code HttpClient}
 * construction cannot recapture a different policy.
 *
 * <p>With the pinned flags, {@code ConnectException} is not retried for any
 * method. {@code ConnectionExpiredException} may still retry GET and HEAD once
 * (stale keep-alive). Uncertain GET/HEAD are rejected by {@link DestinationCall}
 * so that residual cannot replay a non-replay-safe call. {@code enableAllMethodRetry}
 * must stay false or non-GET methods would also be retried on connection expiry.
 */
public final class JdkHttpClientProcessPolicy {
    public static final String DISABLE_RETRY_CONNECT = "jdk.httpclient.disableRetryConnect";
    public static final String ENABLE_ALL_METHOD_RETRY = "jdk.httpclient.enableAllMethodRetry";
    private static final String MULTI_EXCHANGE = "jdk.internal.net.http.MultiExchange";

    private JdkHttpClientProcessPolicy() {
    }

    /**
     * Installs the required net properties and loads {@code MultiExchange} so
     * the captured statics match. Hosts call this from {@code main} before
     * Spring starts. Throws if the process already opted into JDK replay.
     */
    public static void apply() {
        if (enabled(ENABLE_ALL_METHOD_RETRY)) {
            throw new IllegalStateException(
                ENABLE_ALL_METHOD_RETRY + " must not be enabled; the JDK would replay non-GET requests on connection expiry");
        }
        if (explicitlyDisabled(DISABLE_RETRY_CONNECT)) {
            throw new IllegalStateException(
                DISABLE_RETRY_CONNECT + " is false; ConnectException would retry inside one application attempt");
        }
        System.setProperty(DISABLE_RETRY_CONNECT, "true");
        if (System.getProperty(ENABLE_ALL_METHOD_RETRY) == null) {
            System.setProperty(ENABLE_ALL_METHOD_RETRY, "false");
        }
        try {
            Class.forName(MULTI_EXCHANGE);
        } catch (ClassNotFoundException ignored) {
            // Older or stripped JREs still run require() against the properties.
        }
    }

    /**
     * Confirms the live process properties still match the required policy.
     * Captured {@code MultiExchange} statics are not readable without opening
     * the JDK internal package; hosts must call {@link #apply()} before the
     * first HTTP client is created.
     */
    public static void require() {
        if (!enabled(DISABLE_RETRY_CONNECT)) {
            throw new IllegalStateException(
                DISABLE_RETRY_CONNECT + " must be true before the JDK HTTP client loads");
        }
        if (enabled(ENABLE_ALL_METHOD_RETRY)) {
            throw new IllegalStateException(
                ENABLE_ALL_METHOD_RETRY + " must not be enabled; the JDK would replay non-GET requests on connection expiry");
        }
    }

    private static boolean enabled(String property) {
        String value = System.getProperty(property);
        if (value == null) {
            return false;
        }
        if (value.isEmpty()) {
            return true;
        }
        return Boolean.parseBoolean(value);
    }

    private static boolean explicitlyDisabled(String property) {
        String value = System.getProperty(property);
        return value != null && !value.isEmpty() && !Boolean.parseBoolean(value);
    }
}
