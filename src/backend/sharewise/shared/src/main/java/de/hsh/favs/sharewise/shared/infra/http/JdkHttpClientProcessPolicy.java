package de.hsh.favs.sharewise.shared.infra.http;

/**
 * Process-wide JDK {@code HttpClient} retry policy for inter-service calls.
 *
 * <p>JDK 25's {@code MultiExchange} captures {@code jdk.httpclient.disableRetryConnect}
 * and {@code jdk.httpclient.enableAllMethodRetry} into static fields when that
 * class first loads. Launchers set those properties at JVM start: image
 * {@code ENTRYPOINT} {@code -D} flags, {@code spring-boot.run.jvmArguments},
 * {@code java -jar -D} and Maven Surefire/Failsafe system properties. Hosts
 * and {@link InterServiceHttpClient} construction {@link #require()} the live
 * properties. This type does not mutate process properties or load
 * {@code MultiExchange}.
 *
 * <p>With the pinned flags, {@code ConnectException} is not retried for any
 * method. {@code ConnectionExpiredException} may still retry GET and HEAD once
 * (stale keep-alive). Uncertain GET/HEAD are rejected by {@link InterServiceCall}
 * so that residual cannot replay a non-replay-safe call. {@code enableAllMethodRetry}
 * must stay false or non-GET methods would also be retried on connection expiry.
 */
public final class JdkHttpClientProcessPolicy {
    public static final String DISABLE_RETRY_CONNECT = "jdk.httpclient.disableRetryConnect";
    public static final String ENABLE_ALL_METHOD_RETRY = "jdk.httpclient.enableAllMethodRetry";

    private JdkHttpClientProcessPolicy() {
    }

    /**
     * Confirms the live process properties match the required policy.
     * Captured {@code MultiExchange} statics are not readable without opening
     * the JDK internal package; launchers must set the properties before the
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
}
