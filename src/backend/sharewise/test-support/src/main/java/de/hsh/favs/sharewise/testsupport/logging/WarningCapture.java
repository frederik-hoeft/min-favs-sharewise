package de.hsh.favs.sharewise.testsupport.logging;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import de.hsh.favs.sharewise.testsupport.execution.Eventually;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.LoggerFactory;

/**
 * Records the formatted messages one class logs at {@code WARN} or above while open. Loggers are
 * global to the JVM and tests run concurrently, so a capture keeps only messages that contain a
 * marker unique to its test, such as a random group ID.
 */
public final class WarningCapture extends AppenderBase<ILoggingEvent> implements AutoCloseable {

    private final Logger logger;
    private final String marker;
    private final List<String> messages = new CopyOnWriteArrayList<>();

    private WarningCapture(Logger logger, String marker) {
        this.logger = logger;
        this.marker = marker;
    }

    public static WarningCapture of(Class<?> source, String marker) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(marker, "marker");
        // While another thread still initializes SLF4J, it hands out substitutes instead of Logback loggers.
        Eventually.await("Logback initialization", () -> LoggerFactory.getILoggerFactory() instanceof LoggerContext);
        Logger logger = assertInstanceOf(Logger.class, LoggerFactory.getLogger(source));
        WarningCapture capture = new WarningCapture(logger, marker);
        capture.setContext(logger.getLoggerContext());
        capture.start();
        logger.addAppender(capture);
        return capture;
    }

    /** The matching messages logged so far, oldest first. */
    public List<String> messages() {
        return List.copyOf(messages);
    }

    @Override
    protected void append(ILoggingEvent event) {
        String message = event.getFormattedMessage();
        if (event.getLevel().isGreaterOrEqual(Level.WARN) && message.contains(marker)) {
            messages.add(message);
        }
    }

    @Override
    public void close() {
        logger.detachAppender(this);
        stop();
    }
}
